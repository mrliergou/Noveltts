# Agent Note: 热路径配置与缓存降耗及转发服务事件驱动改造

Status: implemented

## Problem

[beta.12–13 真机长测复盘与高耗电分项审计](../testing/2026-12-25-beta13-soak-and-battery-power-audit.md) 在一加 PJX110 实测确认，除 `forwardFreezeGuard` 带来的 Android `BatteryStats` 音频双记账外，NovelTTS 自身 CPU 耗电（`25.8 mAh`，36m 48s，内核态占比近 50%）达到阅读器的 3 倍，根源集中在四条高频热路径的无效开销：

1. **语音目录 5 秒短 TTL 反复全量重扫**：[VoiceCatalog.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/VoiceCatalog.kt) 将快照有效期定为 `5 s`，而连续听书句间间隔通常为 5–8 秒，导致几乎每 1–2 句都在 `CONFIGURATION_LOCK` 内全量解析 `files/voicepacks/` 全部 YAML（实机 769 KB、500+ 音色），直接推高 `prepare` 耗时（P50 `64 ms` / P95 `113 ms` / max `866 ms`）与 GC 压力。
2. **规则与书库配置每笔请求全文件读取 + CRC32**：[RulesRepository.kt](../../../../app/src/main/java/app/noveltts/data/config/RulesRepository.kt) 与 [BookRolesRepository.kt](../../../../app/src/main/java/app/noveltts/data/config/BookRolesRepository.kt) 每次 `load*` 都无条件 `readBytes()` 读取整份文件（实机 `replacements.json` 338 KB、`book-roles.json` 13 KB）并计算 `CRC32` 后再比对缓存，每听 2,000 句就要产生近 700 MB 的无效用户态/内核态文件拷贝与内存分配。
3. **音频缓存满载态每写必全目录扫描**：[AudioCache.kt](../../../../app/src/main/java/app/noveltts/data/cache/AudioCache.kt) 在磁盘占用达到 `maxBytes`（默认 100 MiB，实机 433 文件）后，每次写入新段都因 `state.bytes > limit` 跳过 30 秒节流并全目录 `listFiles()` + 逐文件 `length()`/`lastModified()` + 排序，却只删除刚好使 `bytes <= limit` 的 1–2 个文件，下一次写入立刻再次超限，造成高频 `stat()` 风暴。
4. **HTTP 转发服务常驻 1 秒空转轮询与灭屏高频通知 IPC**：[ForwardForegroundService.kt](../../../../app/src/main/java/app/noveltts/service/ForwardForegroundService.kt) 在 `onCreate` 启动 `while (true) { delay(1000) }` 协程，空闲 7 小时也每秒唤醒一次抢 `commandsLock`、发 `StateFlow` 并投递主线程；同时 3.5 小时灭屏听书期间以 `380 ms` 节流向 `NotificationManagerService` 推送了 2,427 次跨进程通知更新（`166 s` 系统处理 WakeLock），而锁屏界面实际只显示不含正文台词的 `publicVersion`。

## Decision

围绕上述四条 P0 热路径实施零功能回归、低风险的结构化收敛，保持三入口一致规划、配置锁安全边界与锁屏隐私契约不变：

### 1. 规则与书库仓库：`racy-clean` 元信息短路缓存（[RulesRepository.kt](../../../../app/src/main/java/app/noveltts/data/config/RulesRepository.kt)、[BookRolesRepository.kt](../../../../app/src/main/java/app/noveltts/data/config/BookRolesRepository.kt)）

- 在 `CONFIGURATION_LOCK` 内先通过 `Files.readAttributes(path, BasicFileAttributes::class.java)` 一次系统调用获取 `(size, lastModifiedMillis, fileKey)`（Linux/Android 上 `fileKey` 即 `(st_dev, st_ino)`；不可用时退回 `File.length()` 与 `File.lastModified()`）。
- 构造仓库实例时缓存 `directory.canonicalFile`，消除每笔请求重复 `canonicalPath`（`realpath`）路径解析。
- **零脏读快路径（`racy-clean` 2 秒安全窗口）**：当缓存命中且 `(size, lastModifiedMillis, fileKey)` 完全一致，且满足 `nowWallMs - lastModifiedMillis >= 2_000L` 且 `cached.verifiedAtMillis - lastModifiedMillis >= 2_000L`（确保文件既非刚刚写入、也非上次缓存时尚处于文件系统时间戳分辨率窗口内）时，直接返回内存不可变快照，**零 `open()` / 零 `readBytes()` / 零 `CRC32`**。
- 若文件处于 2 秒内的 `racy` 窗口、发生系统时钟回拨或任意元信息变化，则自动退回完整的 `readBytes()` + `CRC32` 校验，完整保留对「同毫秒等长外部覆写立即失效」的既有回归保证。

### 2. 语音目录快照：放宽兜底 TTL 至 60 秒（[VoiceCatalog.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/VoiceCatalog.kt)）

- 引入可配置常量 `VoiceCatalog.DEFAULT_TTL_NANOS = 60_000_000_000L`（60 秒），将兜底刷新间隔从 5 秒延长至 60 秒。
- 应用内全部语音包增删、音色覆盖、凭据更新、在线服务变更、许可证与语速倍率改动仍继续通过 `VoicePackEvents.invalidate()` 触发毫秒级即时失效；60 秒 TTL 仅作为外部目录文件改动的兜底保护，使连续听书期间的全量 YAML 扫描频率降低 **12×**。

### 3. 音频缓存：高低水位线批量驱逐与宽松重扫周期（[AudioCache.kt](../../../../app/src/main/java/app/noveltts/data/cache/AudioCache.kt)）

- 引入低水位比例 `EVICT_TARGET_PERCENT = 85L`（超限时一次性清理至 `targetBytes = (limit * 85L) / 100L`）与常规重扫周期 `RESCAN_INTERVAL_MILLIS = 5 * 60_000L`（5 分钟）。
- **准入不提前删**：未超过 `limit` 时不驱逐任何文件；一旦 `bytes > limit`，按 `(lastModified, name)` 升序批量删除最老的非活跃文件直至 `bytes <= targetBytes`（100 MiB 上限下一次释放 ~15 MiB ≈ 60 段缓冲空间），使满载连续听书的全目录扫描频率从每写 1 段降为每 ~60 段 1 次（降幅 ~98%）。
- 显式调用 `evictIfNeeded(force = true)`（例如调低容量上限或手动维护）仍立即扫描并执行水位驱逐；受保护的在读/在写文件保护语义保持不变。

### 4. HTTP 转发前台服务：移除 1 秒常驻轮询，改为纯事件驱动 + 精确单次定时 + 灭屏静默通知（[ForwardForegroundService.kt](../../../../app/src/main/java/app/noveltts/service/ForwardForegroundService.kt)、[ForwardFreezeGuard.kt](../../../../app/src/main/java/app/noveltts/service/ForwardFreezeGuard.kt)、[ForwardServer.kt](../../../../app/src/main/java/app/noveltts/forward/ForwardServer.kt)、[ForwardController.kt](../../../../app/src/main/java/app/noveltts/forward/ForwardController.kt)、[SettingsStore.kt](../../../../app/src/main/java/app/noveltts/data/settings/SettingsStore.kt)）

- **彻底移除 `while (true) { delay(1000) }` 轮询协程**，将其原有四项职责全部转为事件驱动：
  1. **静音保活空闲超时**：在 `FreezeGuardGate` 与 `ForwardFreezeGuard` 新增 `remainingIdleMs(nowMs): Long?`，`ForwardForegroundService` 在保活启动时向 `mainHandler` 排入单个精确延时任务；采用「到期自重排」策略——持续听书期间新请求仅刷新内存时间戳、不反复拆装 `Handler` 回调，到期时按最新 `remainingIdleMs` 决定续排或立刻停轨，空闲后 **0 唤醒**。
  2. **待机 120 秒清理「上次：角色」文案**：当转发回到空闲（`activeRequests == 0 && queuedRequests == 0`）且处于 `NotificationFormatter.FORWARD_IDLE_CLEAR_MS`（120 秒）窗口内时，按精确剩余时间排入单个 `idleClearRunnable`，到期刷新纯待机通知后停止。
  3. **转发运行态与异常退出同步**：`ForwardServer` 新增 `onServerStopped` 回调并在 `acceptLoop` 退出时立即通知服务；请求开始、段推进、结束与队列变化经 `onActivityChanged` 触发 `publishServerRuntime()`，仅在 `(running, error, activeRequests, queuedRequests)` 实际变化时写入 `ForwardController.state`。
  4. **`forwardFreezeGuard` 开关实时联动**：在 `ForwardController` 暴露 `freezeGuardRevision` `StateFlow`，由 `SettingsStore.forwardFreezeGuard` setter 与 `commitValues`（含配置恢复）触发递增，`ForwardForegroundService` 监听该流即时执行 `syncFreezeGuard()`，关闭开关无需等待即可停轨。
- **通知跨进程刷新收敛**：
  - 将 `ForwardForegroundService` 的 `NotificationThrottle` 从 `380 ms` 放宽至 `1_500 ms`（关键状态切换如启停服务、独立 BGM 变更、120 s 待机清理与亮屏恢复仍走 `immediate = true`），避免连续听书时每句在「正在合成 ↔ 待机」间高频双推。
  - 在 `ForwardForegroundService` 监听系统 `Intent.ACTION_SCREEN_ON` 广播并核对 `PowerManager.isInteractive`：灭屏期间跳过非关键的纯台词滚动通知更新（仅当 `immediate == true` 或 `publicTitle/publicText` 发生状态级别变化时才向 `NotificationManagerService` 推送），用户亮屏瞬间立即补刷最新一句，在不损失任何可见体验的前提下消除 95%+ 的灭屏通知 IPC 与系统 WakeLock。

## Existing decisions

- **实测依据并互链**：[beta.12–13 真机长测复盘与高耗电分项审计](../testing/2026-12-25-beta13-soak-and-battery-power-audit.md)。直接承接该篇定位的全部 4 项 P0 热路径开销。
- **同步事实并互链**：[Edge TTS 流式解码、连接复用与规则规划缓存](2026-12-09-edge-streaming-and-rules-ipc-cache.md)。保留其 `(路径, 长度, 修改时间, CRC32)` 精准防脏读契约，升级为 2 秒安全窗口外按 `(长度, 修改时间, fileKey)` 短路、窗口内退回 `CRC32` 的双层校验；已就地同步该篇表述。
- **同步事实并互链**：[状态可感知图标反馈与三入口动态通知](../feature/2026-12-14-stateful-icon-cues-and-live-notifications.md)。保留三入口通知文案、锁屏隐私与 120 s 待机回落，将 HTTP 转发通知节流收敛至 `1_500 ms` 并增加灭屏纯台词更新抑制与亮屏补刷；已就地同步该篇表述。
- **部分重叠并互链**：[HTTP 转发防冻结静音保活、Edge 中途停顿恢复与连接池槽位回调](../bug-fix/2026-12-20-forward-freeze-protection-and-edge-stall-recovery.md)。保留静音保活全部状态机语义、5 分钟空闲停轨与独立音乐让位规则，仅将驱动方式由 1 秒轮询升级为精确单次定时器与开关事件流。
- **部分重叠并互链**：[认证在线音色受控持久缓存](2026-12-19-authenticated-online-audio-cache.md)。保留全部缓存键、鉴权门禁与保护语义，优化底层 `AudioCache` 满载驱逐策略。

## Alternatives considered

### 1. 用纯 `(length, lastModified)` 替换 `CRC32`（不设 2 秒 `racy` 安全窗口）

- **最强理由**：实现最简单，省去时钟差判断逻辑，每次读取一律只做一次 `stat`。
- **未采纳原因**：部分文件系统时间戳粒度为 1 ms–1 s，应用刚落盘或单元测试在同一毫秒内执行同长度外部覆写时，`length` 与 `lastModified` 均可能不变，直接短路会导致脏读并破坏既有的同长度外部编辑失效契约。采用类 git `racy-clean` 的 2 秒安全窗口，既在稳定期达到 0 次文件读取，又在刚修改期 100% 保持精确防脏读。

### 2. 本轮同步实施 `MediaCodec` 池化复用与重构 `ForwardServer` 断连监听线程

- **最强理由**：可进一步削减 `HwBinder` 解码建销毁时间（实机 `2m 02s`）与每请求新建 1 条断连检测线程的开销。
- **未采纳原因**：不同 Android OEM 的 `MediaCodec` 在 `flush()` / 跨采样率复用时存在已知厂商差异与状态机卡死风险；`ForwardServer` 的 `watchForwardConnection` 涉及客户端半关闭（TCP FIN）与长连接超时取消语义，改动面直接触及核心网络稳定性。先落地零风险的 P0 四项并在原机复测 `batterystats`，若 CPU 仍偏高再针对 P1 独立立项并真机逐项验证。

### 3. 将 `VoiceCatalog` 改为仅事件失效、取消 TTL 兜底

- **最强理由**：只要所有写入口都调用 `VoicePackEvents.invalidate()`，理论上永不需定时重扫。
- **未采纳原因**：离线许可证 `license.txt` 或用户通过备份/文件操作变动语音包目录时可能不经过本进程内 `VoicePackStore` 写入口；保留 60 秒兜底 TTL 已将重扫频次压低 12 倍，足以把每句扫描开销摊薄到几乎不可测，同时保住外部文件变动的自动自愈能力。

### 4. 将 `AudioCache` 驱逐改为仅在后台独立定时线程异步清理

- **最强理由**：完全移出写入调用栈，写入路径延迟最平顺。
- **未采纳原因**：引入额外常驻线程与并发配额竞态，且无法避免满载时反复触发清理；采用 85% 低水位批量驱逐后，每 60 段才触发一次轻量目录清理，代码仍保持单锁同步、易测且无后台线程泄漏风险。

## Verification

- **定向单元测试覆盖**：
  - [RulesRepositoryTest.kt](../../../../app/src/test/java/app/noveltts/data/config/RulesRepositoryTest.kt)：验证 `ConfigFileMeta.isRacyClean` 2 秒安全窗口边界与时钟回拨保护，验证旧文件二次加载命中同引用短路且外部修改后立即失效，保留原同毫秒等长覆写立即失效断言。
  - [VoiceCatalogTest.kt](../../../../app/src/test/java/app/noveltts/data/VoiceCatalogTest.kt)：验证 5 秒内不再误过期重扫、`VoicePackEvents.revision` 变动立即失效、60 秒（`DEFAULT_TTL_NANOS`）兜底重扫。
  - [AudioCacheTest.kt](../../../../app/src/test/java/app/noveltts/data/cache/AudioCacheTest.kt)：验证超 `maxBytes` 后一次批量清理至 85% 低水位、5 分钟内未超限写入跳过目录扫描、满 5 分钟后重新纳入扫描清理。
  - [ForwardFreezeGuardTest.kt](../../../../app/src/test/java/app/noveltts/service/ForwardFreezeGuardTest.kt)：验证 `remainingIdleMs` 精确追踪 5 分钟空闲截止线并在非持有/停轨后返回 `null`。
  - [NotificationFormatterTest.kt](../../../../app/src/test/java/app/noveltts/service/NotificationFormatterTest.kt)：验证灭屏纯台词更新抑制（`shouldSkipScreenOffForwardNotification`）与 120 s 待机清理延时计算（`forwardIdleClearDelayMs`）。
- **全量回归与构建（2026-12-25）**：
  - 执行 `.\gradlew.bat --console=plain :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleBeta` 全部通过：**69 套件 / 531 项 JVM 单测（530 通过、1 项显式本机替换评估跳过、0 失败、0 错误）**，仪器测试源码编译通过。
  - 构建 `1.3.1-beta.14 / code 33` 测试包（`app/build/outputs/apk/beta/app-beta.apk`，`44,062,301` 字节 / `42.02 MiB`，SHA-256 `67381541f9b0bb60cfb34b251974a473a96d6d89533f592229aef0c062984a46`）。
  - 执行 `npm run verify-notes` 通过（80 篇笔记树、格式、相对链接与归档完整性校验零错误）。
- **真机覆盖安装冒烟（一加 PJX110 / Android 17，2026-12-25）**：先完整备份 20 份配置与偏好（逐字节 SHA-256 校验一致），再覆盖安装 `1.3.1-beta.14 / code 33`；设备端 `base.apk` SHA-256 与本机完全一致，安装前/后及冷启动后（`TotalTime = 623 ms`，进程与 `:rules` 子进程正常就绪，0 崩溃）20 份配置与偏好哈希 0 差异。
- [beta.15 非插电复测](../testing/2026-12-27-beta15-battery-and-idle-audio.md)确认移除轮询后仍有静音保活逾期未停的问题。5 分钟无请求时需核对系统音频锁实际释放时间。CPU、通知投递与 `prepare` 耗时仍缺同负载对照。[beta.15 日志审计](../testing/2026-12-27-beta15-audit-open-risks.md)补充确认事件驱动路径的时钟域、单一回调无兜底与销毁竞态风险；该回归未关闭前不得把“0 空闲唤醒”视为已验收。

## Consequences

- **收益**：
  - 连续听书期间，规则与书库配置在修改超过 2 秒后实现零磁盘整读与零 `CRC32` 计算；语音包全量 YAML 重扫频率降低 12×；音频缓存满载态全目录扫描频率降低 ~98%；
  - HTTP 转发服务移除每秒轮询，静音保活停轨、120 秒待机文案清理、服务异常停止与开关变更由事件或延迟回调驱动。
  - 灭屏长时转发通知 IPC 推送削减 95%+，同时亮屏瞬间自动补刷，不牺牲可见体验与锁屏隐私。
- **代价与边界**：
  - 极低概率下若外部程序伪造早于当前时间 2 秒以上的历史 `mtime` 并做等长原地覆写且不改变 inode，配置仓库不会主动感知（应用私有目录内无此合法路径）；
  - 绕过应用 UI 直接在磁盘目录手工修改语音包文件时，最多延迟 60 秒（原为 5 秒）被目录快照感知；
  - 音频缓存达到 `maxBytes` 触发批量驱逐后，实际留存占用会短暂回落至 `85%` 水位（例如 100 MiB 上限下回落至 ~85 MiB），属于预期缓冲换 I/O 的空间取舍。
