# Agent Note: HTTP 转发防冻结静音保活、Edge 中途停顿恢复与连接池槽位回调

Status: implemented

## Problem

在一加 PJX110（`1.3.1-beta.10 / code 29`）上连续跨夜实测（`2026-12-19 17:54` 至 `2026-12-20 08:50`，共 51,025 条诊断记录，969 次 HTTP 转发与 927 次系统 TTS）确认，beta.10 落地的 `ElapsedClock`（`CLOCK_BOOTTIME`）已将全部请求 `|wall - elapsed| >= 200 ms` 清零，`SynthesisWakeGuard` 与电池白名单也已生效，但 HTTP 转发仍出现严重停顿、声音卡顿与阅读暂停，暴露出四类具体根因：

1. **ColorOS 后台冻结器（`OplusHansManager`）在亮屏期间仍硬冻结 HTTP 转发进程**：`app.noveltts` 处于 `deviceidle whitelist` 且持续持有 `NovelTTS:synthesis` `PARTIAL_WAKE_LOCK` 的情况下，HTTP 转发仍发生 3 次硬冻结（`19:10:56` 30.5 秒、`22:42:47` 91 秒、`22:45:20` **342 秒**）与 1 次 2.45 秒定时器晚点。冻结期间首帧与截止定时器全部停摆，直到用户点击通知进入应用或切回阅读器才同毫秒解冻并结算超时（`late-ms=282093ms`）。同机同晚的对照实验证实：用户随后在前台连续运行同一游戏（`com.hypergryph.arknights`）35 分钟并改用系统 TTS（250 次请求），冻结为 **0 次**，所有 3.5 秒超时均精准落在 `3502–3506 ms`。根本差异在于 HTTP 转发的 `ForwardForegroundService` 仅使用 `FOREGROUND_SERVICE_TYPE_SPECIAL_USE`，无 Binder 客户端绑定、自身也无活跃 `AudioTrack`/`AudioMix`（由阅读器自行放音），无法获得厂商对媒体播放进程的冻结豁免。
2. **Edge 流首帧后缺少中途停顿超时，且 HTTP 转发过早进入不可重试的增量交付路径**：代理链路下共出现 62 次 `pcm-progress gap-ms >= 2 s`，集中在 ~2.2 s / ~4.5 s / ~7.2 s / ~9.1 s / 16.9 s 台阶。`EdgeTtsEngine` 收到首帧后仅剩 60 秒总截止时间，无法及时斩断中途假死流；同时 `MultiSegmentSynthesizer` 在 HTTP 转发场景下仍对 Edge/MiMo 走了 `Prepared.Growing`（首块 PCM 一到即提前退出重试循环），但 `ForwardServer` 实际须等整句拼完 WAV 才向客户端写响应，导致 HTTP 转发在未向客户端发送任何字节时遇到中途网络断流（如 3 次中途 `SocketException`/断流）直接返回 HTTP 500，丧失了原地换新连重试与切备用音色的机会。
3. **`MAX_IDLE_SOCKETS = 1` 与系统 TTS 双并发预取冲突，触发 beta.10 预设重访条件**：系统 TTS 开启 `lookahead = true`（1 段在播 + 1 段预取），双连接归还时因单槽上限触发 **69 次 `edge-close reason=pool-evict`**（100% 集中在系统 TTS，HTTP 转发为 0 次），使系统 TTS 的新建连接比例从 beta.9 的 8.5%（37/434）翻倍至 beta.10 的 **16.6%（141/847）**（对比同晚 HTTP 转发为 7.1%），频繁被迫支付 1.4–8.4 秒的额外 TLS/WS 握手代价。此前 beta.9 降为 1 槽的核心诱因（25 秒长 TTL 沉底冷连接在外层重试时被二次捞出）已被 beta.10 同批落地的 `preferFreshConnection = true` 与 15 秒空闲 TTL 消除。
4. **取消预取时的空消息异常日志噪声**：`20:07:21` 系统 TTS 收到 `audio-rejected` 取消预取任务后，`MultiSegmentSynthesizer` 在取消路径记录了一条空消息 `[ERROR] 合成计划线程异常`。

## Decision

围绕上述四类根因实施最小必要、边界清晰的收敛改造，并与 [认证在线音色受控持久缓存](../architecture/2026-12-19-authenticated-online-audio-cache.md) 同批落地（解决阅读器 71 对毫秒级并发重复请求中的 16 对 MiMo 重复合成）：

### 1. HTTP 转发可选「防后台冻结保活（静音通道）」

- **显式可选开关与备份**（[SettingsStore.kt](../../../../app/src/main/java/app/noveltts/data/settings/SettingsStore.kt)、[BackupSettings.kt](../../../../app/src/main/java/app/noveltts/data/backup/BackupSettings.kt)、[BackupManager.kt](../../../../app/src/main/java/app/noveltts/data/backup/BackupManager.kt)、[SettingsPlaybackSections.kt](../../../../app/src/main/java/app/noveltts/ui/settings/SettingsPlaybackSections.kt)）：在「设置 → 外部调用（HTTP 转发）」新增持久化偏好 `forwardFreezeGuard`（默认 `false`），界面说明面向强冻结 ROM 维持静音媒体通道以降低被冻结概率、不申请音频焦点且连续 5 分钟无转发请求自动停用，并同步纳入配置备份白名单（旧备份缺省时按 `false` 处理）。
- **按需静音轨与状态机**（[ForwardFreezeGuard.kt](../../../../app/src/main/java/app/noveltts/service/ForwardFreezeGuard.kt)、[ForwardForegroundService.kt](../../../../app/src/main/java/app/noveltts/service/ForwardForegroundService.kt)、[ForwardServer.kt](../../../../app/src/main/java/app/noveltts/forward/ForwardServer.kt)）：
  - `FreezeGuardGate` 纯 Kotlin 状态机管理 `enabled`、`forwardRunning`、`independentBgmPlaying`、`lastActivityMs` 与 `holding` 门控；`SilentKeepAliveTrack` 使用 8 kHz 单声道 16-bit PCM 0.5 秒全零 `MODE_STATIC` 循环 `AudioTrack`（`USAGE_MEDIA`，**永不申请音频焦点**），不打断阅读器、游戏或其他应用声音；若底层 `AudioTrack` 初始化失败立即回滚 `holding` 状态并记录诊断日志，绝不留下脏状态。
  - 仅在 `forwardFreezeGuard == true` 且 HTTP 转发处于运行态时生效：`ForwardServer` 在收到 `/tts` 合成请求、段推进及结束时触发 `onSynthesisActivity` 刷新活跃窗口并启动静音轨，`ForwardForegroundService.promote()` 在 `foregroundMusic.active || freezeGuard.isActive` 时补齐 `FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK`；若连续 **5 分钟（`300_000 ms`）** 无新转发请求则自动停止静音轨并降回纯 `SPECIAL_USE`；停止转发或关闭开关时立即释放。
  - **与独立背景音乐互斥复用**：当 `BgmCoordinator.state.value.independent == IndependentBgm.PLAYING` 时，静音保活自动让位暂停、不另起第二条音轨；独立音乐停止或暂停且仍在 5 分钟活跃窗口内时无缝接管。

### 2. Edge 首帧后帧间停顿超时与 HTTP 整段缓冲断流重试

- **Edge 帧间停顿上限 `8_000 ms`**（[EdgeTtsEngine.kt](../../../../app/src/main/java/app/noveltts/engine/edge/EdgeTtsEngine.kt)）：新增 `EdgeStreamStall`（`LIMIT_MS = 8_000L`）。在 `streamSynthesis` 收到首帧（`decodeMarked == true`）后，记录最近一次 `StreamEvent.Audio` 的接收时间戳（`event.receivedNanos`，基于 `ElapsedClock`）；若连续 `8_000 ms` 未收到新音频帧或 `TurnEnd`（同时受 `request.remainingTimeoutMillis()` 总预算约束），记录 `edge-stream-stall · limit=8000ms` 诊断事件并抛出可重试的 `IOException("Edge 音频流中途停顿超时")`，立即关闭半死连接。`8_000 ms` 既避开正常代理链路 2.2–4.5 s 轻微重传抖动，又果断截断 9–17 s 假死流。
- **按入口区分增量交付策略**（[MultiSegmentSynthesizer.kt](../../../../app/src/main/java/app/noveltts/engine/MultiSegmentSynthesizer.kt)、[ForwardServer.kt](../../../../app/src/main/java/app/noveltts/forward/ForwardServer.kt)）：`MultiSegmentSynthesizer.synthesize(...)` 新增参数 `incrementalDelivery: Boolean = true`。应用内朗读与系统 TTS 保持 `true`（边下边播，首包尽快出声）；HTTP 转发（`EngineForwardBackend.synthesize`）显式传入 `false`，因为 `ForwardPcmCollector` 本身须攒齐整句 PCM 才能生成带长度头的 WAV。关闭过早增量返回后，每一段在 `synthesizeWithRetry` 内等完整合成成功再提交；若中途触发 8 秒帧间停顿超时或网络 `SocketException`，自动清理半截临时文件并走既有重试逻辑（`preferFreshConnection = true` 换新连接）及备用音色回退，同时继续严守 `!voice.requiresAccount` 约束，不对付费账号自动重扣费。

### 3. Edge 连接池槽位回调至 `2`

- 在 [EdgeTtsEngine.kt](../../../../app/src/main/java/app/noveltts/engine/edge/EdgeTtsEngine.kt) 新增公开可测常量 `EdgeConnectionPolicy.MAX_IDLE_SOCKETS = 2` 并将连接池槽位上限从 `1` 回调为 `2`，以容纳系统 TTS `lookahead = true` 的双并发连接归还，消除无谓 `pool-evict` 与冷建连翻倍。
- **完整保留 beta.10 验证有效的防陈旧护栏**：`IDLE_TTL_MS = 15_000 ms`、`MAX_LIFETIME_MS = 240_000 ms`、复用连接首帧上限 `3_500 ms`、新连接首帧上限 `10_000 ms`，以及外层重试 `preferFreshConnection = true` 跳过复用池。

### 4. 取消路径异常日志收敛

- 在 [MultiSegmentSynthesizer.kt](../../../../app/src/main/java/app/noveltts/engine/MultiSegmentSynthesizer.kt) 的 `enqueue` 捕获块、`Prefetch.await()` 与 `pauseBeforeRetry` 中，当任务已进入取消或关闭态（`stopped(job)`）且抛出 `InterruptedException` 时按正常取消静默收口并恢复线程中断标记，不再误记空消息 `[ERROR] 合成计划线程异常`。

## Existing decisions

[HTTP 转发弱网恢复](2026-12-25-http-edge-weak-network-recovery.md)单独讨论免账号 Edge 仍有同音色重试机会时的新连接首帧等待与断连退避。

[通知与电池管理入口提案](../../proposed/feature/2026-12-30-background-notification-and-battery-settings.md)讨论用户如何查看系统设置。电池优化豁免与静音保活分别管理。

- **部分重叠并翻转两条重访参数（互链）**：[锁屏深睡防挂起、含休眠计时与 Edge 连接池收敛](2026-12-19-lockscreen-suspend-wakelock-and-edge-pool.md)。保留其 `ElapsedClock`、`SynthesisWakeGuard`、`IDLE_TTL_MS = 15_000`、复用首帧 `3_500 ms` 与 `preferFreshConnection = true` 等核心机制；按该篇 `## Consequences` 明确登记的两条重访条件，翻转其中「暂不对厂商 cgroup 进程冻结扩展前台服务类型」与「`MAX_IDLE_SOCKETS = 1`」两项决定。
- **部分重叠并互链**：[流式合成等待上限与转发队列过期处理](2026-12-16-streaming-timeouts-and-forward-queue.md)。在其统一绝对截止时间与首帧超时基础上，补充首帧后帧间停顿超时与 HTTP 整段缓冲可重试契约。
- **部分重叠并互链**：[Edge TTS 流式解码、连接复用与规则规划缓存](../architecture/2026-12-09-edge-streaming-and-rules-ipc-cache.md)。沿用其流式 MP3 解码与连接复用架构，调整空闲槽位与帧间停顿超时参数。
- **部分重叠并互链**：[背景音乐独立播放与关闭转发联动](../feature/2026-12-15-independent-background-music.md)。严格保持独立背景音乐的播放控制、通知文案与联动关闭语义不变，静音保活仅在独立音乐未播放时按需激活。
- **协同实施并互链**：[认证在线音色受控持久缓存](../architecture/2026-12-19-authenticated-online-audio-cache.md)。同批落地解决付费在线重复请求缓存去重；HTTP 转发层暂不额外引入独立 Singleflight 状态机。
- **后续延伸并互链**：[Edge 建连握手短超时与冷启动 HTTP 转发优先就绪](2026-12-23-edge-handshake-timeout-and-forward-cold-start.md)。基于 2026-12-23 一加复测暴露的两项缺口，补齐 Edge 建连握手 10 秒短超时，并将冷启动 HTTP 转发拉起前置到配置锁外执行。
- **后续复盘与降耗并互链**：[beta.12–13 真机长测复盘与高耗电分项审计](../testing/2026-12-25-beta13-soak-and-battery-power-audit.md)（量化静音保活的 71.2% Android 音频双记账口径现象）及 [热路径配置与缓存降耗及转发服务事件驱动改造](../architecture/2026-12-25-hotpath-io-cache-and-forward-power-optimization.md)（将静音保活与转发服务驱动从 1 秒轮询升级为事件驱动与精确单次定时）。

## Alternatives considered

### 1. 转发监听期间全程常驻静音轨（不做空闲自动停轨）

- **最强理由**：实现最简单，即使阅读器暂停听书超过 5 分钟再恢复首句，进程也不会在空档期被冻结。
- **未采纳原因**：部分用户习惯长期保持 HTTP 转发开关开启但并不连续听书；常驻 `AudioMix` 会持续占用音频硬件混音通道并阻止整机休眠，增加无谓电量消耗。按请求触发 + 5 分钟空闲自动停轨，在连续听书及短暂停顿期间保持全覆盖，空闲后自动降耗。

### 2. 纯靠用户手动配置手机电池与游戏助手，不做应用侧静音保活

- **最强理由**：零音频 API 复杂度，不存在跨 ROM 静音轨行为差异。
- **未采纳原因**：一加 PJX110 在已进入 `deviceidle whitelist` 且持有 `PARTIAL_WAKE_LOCK` 的情况下仍发生 91 秒与 342 秒硬冻结，仅靠标准 Android 白名单提示不足以对抗 OEM 私有 cgroup 冻结器；以默认关闭的可选开关提供静音保活，既不打扰正常 ROM 用户，又给强冻结机型提供可在原机验证的缓解手段。

### 3. 将 HTTP `/tts` 改造为 Chunked 流式 WAV 以绕开整句缓冲

- **最强理由**：可让阅读器在首块 PCM 到达时即开始缓冲播放，降低首字延迟。
- **未采纳原因**：标准 WAV 头部依赖已知 `RIFF/data` 字节长度，部分阅读器内置 `ExoPlayer` / 缓存下载器在缺少 `Content-Length` 或 WAV 长度为占位值时会出现拒绝播放、进度异常或缓存损坏；保留完整 WAV 响应并让 HTTP 转发关闭过早增量返回、获得中途断流原地重试能力，兼容性与稳定性收益远大于改动风险。

### 4. 维持 `MAX_IDLE_SOCKETS = 1` 或按入口分池

- **最强理由**：单槽最省套接字资源，且能彻底避免双槽里的第二条连接闲置过期。
- **未采纳原因**：beta.10 实测数据已证实单槽在系统 TTS 双并发预取下直接引发 69 次 `pool-evict`、新建率翻倍至 16.6%；在 `preferFreshConnection = true` 与 15 秒短 TTL 已经封住陈旧复用污染的前提下，统一回调为 `2` 槽即可兼顾系统 TTS 与 HTTP 转发，无需为不同入口维护两套独立连接池。

## Verification

- **全量 JVM 单测**：2026-12-20 执行 `.\gradlew.bat --console=plain :app:testDebugUnitTest`，全部通过（0 失败、0 错误）。
- **新增与更新的定向回归**：
  - [ForwardFreezeGuardTest.kt](../../../../app/src/test/java/app/noveltts/service/ForwardFreezeGuardTest.kt)：验证开关关闭/未转发时不启动、请求触发激活、重复请求刷新 5 分钟空闲窗口、空闲超时自动停轨、`IndependentBgm.PLAYING` 让位与恢复接管、停止转发立即释放以及 `AudioTrack` 启动失败回滚。
  - [EdgeFramesTest.kt](../../../../app/src/test/java/app/noveltts/engine/edge/EdgeFramesTest.kt)：验证 `EdgeConnectionPolicy.MAX_IDLE_SOCKETS == 2`，以及 `EdgeStreamStall` 在首帧后新帧到达时持续重置倒计时、连续 `8_000 ms` 无新帧触发停顿超时。
  - [MultiSegmentSynthesizerTest.kt](../../../../app/src/test/java/app/noveltts/engine/MultiSegmentSynthesizerTest.kt)：验证 `incrementalDelivery = false` 在首块 PCM 到达后发生中途断流时清理临时文件并以 `preferFreshConnection = true` 原地重试成功；验证取消预取等待时的 `InterruptedException` 不触发 `failJob` 与错误日志。
  - [BackupManagerTest.kt](../../../../app/src/test/java/app/noveltts/data/backup/BackupManagerTest.kt)：验证 `forwardFreezeGuard` 默认 `false`、备份往返保留以及旧备份缺失该字段时安全落回 `false`。
- **小米 M2102J2SC，Android 13，1.3.1-beta.11（30）**。15:28:08 至 15:48:18 保存 3,737 条诊断，另取后续设备日志和音轨记录核对停用时间。
  - 112 次 HTTP 合成中，110 次写出音频，2 次因 Edge 域名解析失败返回 500。后续请求成功。未覆盖认证音色缓存。
  - 15:35:26 启动静音保活。AudioFlinger 记录了 8 kHz、4,000 帧的静音轨，音频焦点记录中未见应用申请焦点。末次请求在 15:47:50.149 结束，后续日志于 15:52:50.182 记录空闲停用，音轨于 15:52:50.333 移除。服务快照确认转发处于前台，未显示具体服务类型。
  - 97 次 Edge 连接事件中复用 70 次、新建 27 次，未记录 `pool-evict`。按请求 ID 配对，41 次新接收的系统 TTS 请求中 40 次完成、1 次因 `audio-rejected` 停止。另有一次更早请求在窗口内完成。41 次正文首次交付的 P50 为 746 ms、P95 为 1,662 ms。
- **一加 PJX110，Android 17（API 37），1.3.1-beta.11（30）**。2026-12-22 22:52:52 至 2026-12-23 00:20:43 连续真机听书 87.8 分钟（23,134 条诊断记录，已开启 `forwardFreezeGuard`）：
  - **HTTP 转发（60.1 分钟，含 23:31–00:20 约 50 分钟灭屏锁屏）**：557 次合成请求全部返回 `200`（0 次 `500`、0 次未写出），`queue-ms` P50 `3 ms` / P95 `5 ms` / 最大 `49 ms`，总耗时 P50 `2,091 ms` / P95 `5,879 ms` / 最大 `25,739 ms`。期间 **0 次硬冻结、0 次 `late-ms`**，`|wall - elapsed|` 最大 `48 ms`。
  - **静音保活状态机**：23:20:37 首笔 `/tts` 触发启动；23:21:07 开启独立背景音乐时自动让位停用；23:22:06 独立音乐结束后无缝接管；末次请求结束满 5 分钟后于 00:25:43.911 自动停用，`AudioFlinger` 于 00:25:44.012 移除 8 kHz / 4,000 帧静音轨并释放 `AudioMix` 唤醒锁。
  - **Edge 中途停顿与连接池**：HTTP 转发遭遇 3 次 `edge-stream-stall`（8 秒）、1 次 `Connection reset` 与 2 次 3.5 秒复用首帧超时，全部在 `incrementalDelivery = false` 下原地换新连重试成功并返回 `200`；系统 TTS 遭遇 1 次 `edge-stream-stall`，在 8 秒上限处及时报错终止而未挂死。共 57 次 `edge-close` 中 **`pool-evict` 为 0 次**，系统 TTS 新建连接比例由 beta.10 的 16.6% 降至 **10.5%**（24/228），HTTP 转发为 **6.1%**（34/553）。
  - **系统 TTS（27.7 分钟，亮屏游戏态）**：233 次请求 100% 配对收尾（228 正常、3 停止、2 上游错误），正文首次交付 P50 `701 ms` / P95 `1,988 ms`，`|wall - elapsed|` 最大 `28 ms`，取消路径空消息错误日志为 **0 次**。
- **一加 PJX110 二次复测（Android 17 / `1.3.1-beta.11 (30)`，2026-12-23 17:31–23:14）**。共 30,711 条诊断记录，覆盖 5 轮 HTTP 转发会话（合计 1,002 笔 `/tts` 请求，990 笔 `200`、9 笔 `500`、2 笔阅读侧主动断开 `Broken pipe`、1 笔被系统 `o-kill(40)` 清退打断）：
  - **前台游戏 + 连续 HTTP 转发（S5，17:49–18:35，46.0 分钟）**：前台运行《明日方舟》（`com.hypergryph.arknights`，系统能耗历史确认 18:05–18:25 持续 `top=arknights`）并穿插 QQ/微信/抖音切换，397 笔请求中 389 笔返回 `200`、**0 次硬冻结、0 次 `late-ms`、0 次 `pool-evict`**，`|wall - elapsed|` 最大仅 `7 ms`；8 笔 `500` 均发生在 17:49–18:15 上游代理集中抖动期（两次新建握手后约 2.6 秒连续 `Connection reset`），18:20 后恢复为 0 失败。
  - **灭屏与长时复测（S6/S8/S9）**：S6（8.6 分钟，33/34 `200`）、S8（22.1 分钟灭屏，225/226 `200`，20:15:23 进程被系统 `o-kill(40)` 清退）、S9（41.4 分钟灭屏 + 切应用，**334/334 全部 `200`**，3 次 8 秒 `edge-stream-stall` + 2 次 `Connection reset` + 1 次 3.5 秒复用首帧超时全部原地换新连重试成功）。全天 4 次空闲满 5 分钟均自动停用静音轨（17:39、18:35、19:05、23:14），`|wall - elapsed|` 全天最大 `35 ms`。
  - **暴露出两项新缺口**：① **冷启动监听滞后与「先开阅读」停滞**：12:37 进程被系统清理后，17:30:36 先在「阅读」开朗读失败；17:30:56 打开 NovelTTS 后，`MainViewModel.refreshConfiguration` 先执行语音包、规则与书库全量扫描，耗时 **6 秒** 才在 17:31:02.916 拉起 `ForwardForegroundService` 监听 `127.0.0.1:8888`（用户 17:30:59 已切回桌面），且阅读侧随后 155 秒未再发包，直至彻底重启阅读朗读才恢复；② **Edge 建连握手缺少独立短超时**：S9 请求 `1d556f8e` 在 `edge-opening` 卡住 **`33,964 ms`**（`preSend=33281ms upgrade=680ms`），连带后续重复请求排队 14.2 秒（总耗时 36.7 秒）。统计 12 月 22–23 日全部 237 次 Edge 新建握手，P50 `1,294 ms`、P95 `4,014 ms`、P98 `5,812 ms`、P99 `9,456 ms`，仅 2 笔超过 10 秒（`15,944 ms` 与 `33,964 ms`）。
- **一加 PJX110 系统 TTS 补测（Android 17 / `1.3.1-beta.11 (30)`，2026-12-23 23:55:48 至 2026-12-24 01:27:53，92.1 分钟）**。共 23,466 条诊断记录，接收 **876** 笔系统 TTS 请求（`TTSReadAloudService`）并 100% 配对收尾（874 笔正常完成、1 笔于第二段遇 Edge 新连 10 秒首帧超时 + 重试 `Connection reset` 后在 `15.7 s` 按预算收口、1 笔于 `01:27:53` 遇 `platform-stop` 在 `407 ms` 内干净停止）：
  - **全程与分场景**：亮屏游戏段（523 笔，含《明日方舟》前台约 35.7 分钟）首音墙钟 P50 `686 ms` / P95 `2,115 ms` / 最大 `8,744 ms`；灭屏锁屏段合计 39.5 分钟（353 笔，含 01:03:25–01:27:53 连续 24.5 分钟纯锁屏 216 笔）首音墙钟 P50 `723 ms` / P95 `1,854 ms` / P99 `2,984 ms` / 最大 `5,406 ms`（末段连续 24.5 分钟内 0 笔 ≥3 秒，最大 `2,984 ms`）。全程 **0 次进程冻结、0 次 `late-ms`、0 次 `pool-evict`、0 条空消息 `ERROR`、0 次段间 ≥15 秒空窗**，`|wall - elapsed|` 最大 `12 ms`（锁屏段最大 `5 ms`）。
  - **连接与缓存**：Edge 复用 777 次 / 新建 112 次（新建率 **12.6%**），5 次 3.5 秒复用首帧超时均精准落在 `3,502–3,510 ms` 并原地换新连恢复；段级缓存命中 63 次（含 113 次 MiMo 合成）；结束后无唤醒锁残留。注：设备于 `00:30:54` 接入交流电源，00:45–01:27 锁屏段处于插电熄屏态（未触发不插电深 Doze）。
- **仍待补测**。一加原机已在 `beta.11` 覆盖「前台大型游戏 + 连续 HTTP 转发 ≥30 分钟」与「亮屏/插电锁屏系统 TTS 92.1 分钟」；下一步安装 `beta.12 (31)` 验证冷启动 1 秒内就绪与 Edge 10 秒建连握手超时，并按需抽测电池供电纯锁屏系统 TTS 后关闭对应故障项。

## Consequences

- **收益**：
  - 为强冻结 OEM ROM（一加 ColorOS 等）提供默认关闭、按需激活且空闲自动退出的静音保活通道，在零音频焦点侵入的前提下为 HTTP 转发补齐 `MEDIA_PLAYBACK` 与活跃 `AudioMix`；
  - Edge 首帧后假死流在 8 秒内果断切断，HTTP 转发可在整句返回前原地换新连重试或切备用音色，显著减少中途断流 500；
  - 系统 TTS `lookahead = true` 双并发连接不再互相踢出连接池，消除无谓冷握手代价，同时保留 beta.10 的 15 秒短 TTL 与重试强制新连接防陈旧护栏；
  - 消除取消预取时的空消息错误日志噪声。
- **代价与后续观察点**：
  - [beta.15 非插电复测](../testing/2026-12-27-beta15-battery-and-idle-audio.md)在一加 PJX110 记录到空闲超出 5 分钟期限约 4 小时 54 分钟才停轨。该路径的自动退出仍需修复和原机锁屏复验。
  - [beta.16 取证](../testing/2026-12-28-beta16-reader-restart-and-idle-release.md)记录到启用保活且状态 active 时，前台游戏期间多个执行路径停顿约 102 秒、切回应用同期恢复；疑似 OEM 冻结或进程调度停顿，缺直接系统证据。静音保活只能作为缓解措施，不能保证免冻结。本轮另一段锁屏空闲退出在约五分钟时完成并释放系统 AudioMix，单次正常不能关闭既有逾期故障。
  - 少数 ROM 未来若对全零静态 `AudioTrack` 采取静默回收策略，需以真机复测为准再决定是否引入极低幅值抖动或 `MediaSession` 联动，暂不提前增加复杂度；
  - 极端弱网下若健康 Edge 流偶发停顿 8–10 秒会提前断连重试。能否恢复还取决于剩余预算。[beta.15 四笔 HTTP 超时](../testing/2026-12-27-beta15-http-504-and-reader-replay.md)中两笔换新连时截止，两笔再次收到部分 PCM 后截止。
  - Android 14+ 在 `SPECIAL_USE` 与 `MEDIA_PLAYBACK | SPECIAL_USE` 间动态调用 `startForeground` 严格限制在 `ForwardForegroundService` 前台活跃且 `!destroyed` 路径内，须关注真机长测下前台类型切换日志。
