# Agent Note: beta.12–13 真机长测复盘与高耗电分项审计

Status: implemented

## Problem

在一加 PJX110（Android 17）升级 `1.3.1-beta.12 (31)` 与 `1.3.1-beta.13 (32)` 并接入火山翻译在线引擎（`huoshan`）后，需要确认三类工程问题：

1. 新近落地的 [Edge 10 秒建连握手短超时与冷启动转发优先就绪](../bug-fix/2026-12-23-edge-handshake-timeout-and-forward-cold-start.md)、[configurationLazy 死锁修复](../bug-fix/2026-12-24-configuration-lazy-deadlock-fix.md) 与 [huoshan 在线引擎](../feature/2026-12-24-huoshan-online-engine-port.md) 在长时间真实听书下是否仍有未暴露的停声、冻结或崩溃。
2. 用户反馈 NovelTTS 长期位列系统耗电排行前列，需要结合设备 `batterystats`、`dumpsys audio/power/activity` 与线程 CPU 分布，拆解耗电究竟来自 Android 系统统计机制还是应用自身的真实高耗热路径。
3. 将真实可优化的 CPU 与 I/O 热点从系统记账误差和低收益项中分离，形成可量化的优化基线。

## Decision

将「真机长测稳定性复盘」与「电量分项归因审计」纳入固定测试方法：先以原始诊断日志对齐全部会话与异常，再以系统电量计费分项（`audio / cpu / wifi / screen / wakelock`）叠加进程线程 CPU、应用目录文件体量与非敏感运行开关，区分 **统计口径归因** 与 **应用真实热路径消耗**。

### 1. beta.12–13 真机连续长测结论（一加 PJX110，Android 17）

2026-12-24 12:25 至 2026-12-25 09:22 共采集 84,731 条诊断日志（`beta.12` 26,688 条、`beta.13` 58,043 条），覆盖三轮连续 HTTP 转发听书与 `huoshan` 实测：

| 会话 | 版本与时长 | HTTP 请求 | 稳定性与冻结 | 关键指标 |
| --- | --- | --- | --- | --- |
| 12-24 12:25–14:15 | `beta.12` · 110.3 min | `200` 1,041 / `500` 10 / `404` 1 | 0 冻结、0 `late-ms`、0 `pool-evict` | Edge 新建 158 次最大 `7,056 ms`（0 次 ≥10 s）；10 次 500 均发生在代理集中 `Connection reset`（38 次）及 1 次思必驰 429 窗口 |
| 12-24 22:56–00:49 | `beta.13` · 113.7 min | `200` 1,067 / `500` 2（305.6 MiB WAV） | 0 冻结、0 `late-ms`、0 `pool-evict` | 3 次 8 s `edge-stream-stall` 全原地重试成功；2 次 500 为 Edge 连续 reset（12.4 s 收口）与思必驰 429（2.4 s 收口）；00:49:44 空闲 5 分钟自动停轨 |
| 12-25 06:30–08:11 | `beta.13` · 100.4 min | `200` 982 / **`500` 0**（274.5 MiB WAV） | 0 冻结、0 `late-ms`、0 `pool-evict` | Edge 新建 99 次 P50 `1,326 ms` / P95 `3,455 ms` / 最大 `5,486 ms`；08:10:57 空闲 5 分钟自动停轨；09:22 空闲态 CPU `0.0%`、无残余 WakeLock / AudioTrack |

- **`huoshan` 实测**：共 26 笔唯一请求（8 笔试听 + 18 笔真实转发 `女中年-芙蕾雅`），0 报错、0 警告，25/25 正常完成（1 笔试听切音色取消），耗时 P50 `3,189 ms`（最小 `646 ms` / 最大 `9,031 ms`）。
- **冷启动与死锁**：未复现 `configurationLazy` AB-BA 死锁；冷启动监听优先就绪生效。
- **次要异常记录**：思必驰（季老师）在两轮长测中共出现 14 次 `online-exception-IOException`（8–36 ms 瞬间断连），14/14 经自动重试成功返回 200，疑似 OkHttp 复用服务端已静默关闭的 Keep-Alive 连接；空闲时段出现少量本机非 `/tts` 404 探活（约 10 ms 放行），属外部客户端正常探测。

### 2. 系统耗电排行拆解（`batterystats` 窗口 12-24 18:05 至 12-25 09:22）

整机累计估算耗电 `4,132 / 6,100 mAh`。NovelTTS（`u0a422`）排第 #7，估算 **`128 mAh`**（占整机 3.1%、占电池 2.1%，前台服务运行 `10h 22m`），紧邻阅读器 Legado（`u0a386`）#8 `124 mAh`。分项明细如下：

| 分项 | NovelTTS (`u0a422`) | 阅读 Legado (`u0a386`) | 归因判定 |
| --- | --- | --- | --- |
| `audio` | **`91.1 mAh`（71.2%，1h 40m 52s）** | `100 mAh`（1h 51m） | **Android 音频双记账（统计放大）**：开启 `forwardFreezeGuard` 时，NovelTTS 维持 8 kHz `MODE_STATIC` 静音保活轨（实测持续 `1h 40m 24s` 与 `audio` 时长误差仅 28 s），系统按「活跃 AudioTrack 时长 × 机型基准音频电流 ~54 mA」给两款 App 各记一份完整音频功耗，而硬件只播放一次 |
| `cpu` | **`25.8 mAh`（20.2%，36m 48s = 用户态 19m + 内核态 17m 48s）** | `8.76 mAh` | **真实偏高（核心优化面）**：CPU 耗电达阅读器的 3 倍，且内核态占比接近 50%，指向高频磁盘 I/O 与系统调用 |
| `wifi` | `4.27 mAh`（317 MB） | — | 在线 TTS 正常网络流量 |
| `screen` | `4.12 mAh` | — | 前台短暂配置与试听 |
| `wakelock` | `2.87 mAh`（30m 08s） | — | 仅按请求持有 `NovelTTS:synthesis`，空闲 0 残留 |

### 3. 真实高 CPU / 内核态热路径定位

结合进程线程累计 CPU（总 `31m 28s`：`noveltts-http` 3 线程 `2m 20s`、`HwBinder` 媒体解码 `2m 02s`、主线程 `1m 26s`、`DefaultDispatcher/Executor` `1m 17s`、`noveltts-plan` `59.9s`、`HeapTaskDaemon` `58s`、`noveltts-diagnostic` `22s`）及应用文件体量（`replacements.json` 338 KB、`voicepacks/` 769 KB、`cache/audiocache/` 101 MiB / 433 文件、`diagnostics/` 30 MiB），定位出 6 个真实消耗点并分层：

1. **P0（直接显著降 CPU、I/O 与 IPC 唤醒，零体验损失）**：
   - [VoiceCatalog.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/VoiceCatalog.kt) 仅 5 秒 TTL，而连续听书句间间隔约 5–8 秒，导致几乎每 1–2 句都在 `CONFIGURATION_LOCK` 内全量重扫 769 KB 语音包 YAML（实机 HTTP `prepare` P50 `64 ms` / P95 `113 ms` / max `866 ms`，2,057 笔累计耗时 `145.7 s`）。
   - [RulesRepository.kt](../../../../app/src/main/java/app/noveltts/data/config/RulesRepository.kt) 与 [BookRolesRepository.kt](../../../../app/src/main/java/app/noveltts/data/config/BookRolesRepository.kt) 每笔请求无条件 `readBytes()` + `CRC32` 全读 338 KB `replacements.json` 等文件，未在安全时间窗外通过元信息短路。
   - [AudioCache.kt](../../../../app/src/main/java/app/noveltts/data/cache/AudioCache.kt) 达到 100 MiB 上限后（实机 433 文件 / 101 MiB），每次写入都因 `state.bytes > limit` 绕过 30 秒节流并全目录 `listFiles()` + 逐文件 `stat()` + 排序，且仅删至刚好 `<= limit`，形成每写必全扫风暴。
   - [ForwardForegroundService.kt](../../../../app/src/main/java/app/noveltts/service/ForwardForegroundService.kt) 运行常驻 `while (true) { delay(1000) }` 轮询协程，空闲 7 小时也每秒唤醒一次抢锁、发 `StateFlow` 并投递主线程任务；同时 3.5 小时灭屏听书期间向 `NotificationManagerService` 推送了 **2,427 次**跨进程通知更新（`actual=166 s` WakeLock 处理开销）。
2. **用户侧配置项（无需改默认代码，建议日常调整）**：
   - `logVerbosity = VERBOSE`（32 MiB 档）在 3.5 小时写入 58,043 条（~6 MiB）JSONL；排障结束后切回 `KEY` 可立减 90%+ 日志写入；非强冻结 ROM 或无需防冻结时关闭 `forwardFreezeGuard` 可消除 71.2% 的系统音频双记账。
3. **P1/P2（留待后续独立评估）**：
   - `Mp3PcmDecoder` 每段（1,882 次）创建/释放平台 `MediaCodec`（`HwBinder` 累计 `2m 02s`）；
   - `ForwardServer` 每笔请求新建 `noveltts-http-disconnect` 线程并以 250 ms `SocketTimeoutException` 轮询断连；
   - 思必驰 Keep-Alive 复用瞬断（14 次全重试恢复）。

## Existing decisions

- **实测闭环并互链**：[Edge 建连握手短超时与冷启动 HTTP 转发优先就绪](../bug-fix/2026-12-23-edge-handshake-timeout-and-forward-cold-start.md)。本轮 `beta.12` 与 `beta.13` 长测确认 10 秒握手上限下 0 次 ≥10 s 长尾、0 次冷启动监听滞后。
- **实测闭环并互链**：[HTTP 转发防冻结静音保活、Edge 中途停顿恢复与连接池槽位回调](../bug-fix/2026-12-20-forward-freeze-protection-and-edge-stall-recovery.md)。本轮确认静音保活 0 冻结且空闲 5 分钟精准停轨，同时首次量化该特性在 Android `BatteryStats` 中造成的 71.2% 音频双记账口径现象。
- **实测补充并互链**：[接入火山翻译在线语音引擎（huoshan）](../feature/2026-12-24-huoshan-online-engine-port.md)。补充 26 笔真实试听与转发（0 错、P50 3.19 s）实机证据。
- **后续实施承接并互链**：[热路径配置与缓存降耗及转发服务事件驱动改造](../architecture/2026-12-25-hotpath-io-cache-and-forward-power-optimization.md)。直接承接本篇定位的全部 4 项 P0 耗电优化。
- **延续测试方法论**：[「阅读」转发与系统 TTS 长时间停声的分段排查](../../archived/testing/2026-12-16-http-and-system-tts-stall-investigation.md)（已归档）与 [真机分层验证](2026-12-01-device-pressure-and-playback-boundaries.md)。保留只读取证与单调时钟对齐边界。

## Alternatives considered

- **直接默认关闭 `forwardFreezeGuard` 或移除静音保活以拉低耗电榜排名**：最强理由是能让系统耗电榜上的估算电量瞬间下降约 70%。未采纳原因在于 `forwardFreezeGuard` 默认本就为 `false`（由强冻结机型用户主动开启），且 91.1 mAh 主体是 Android `BatteryStats` 对共存音轨的双重计费，并非真实 91 mAh 电池损耗；直接移除会让一加 ColorOS 等机型退回 91–342 秒硬冻结故障。
- **仅凭猜测先重构 `MediaCodec` 池化而不先采集线程与 `batterystats` 证据**：最强理由是平台硬件解码器看似最耗电。未采纳原因在于实机采样显示主线程、HTTP 线程、规划线程与 GC 累计的磁盘/YAML/缓存扫盘与 2,427 次通知 IPC 才是占大头的确定性开销，且零平台兼容性风险，而 `MediaCodec` 跨段复用存在不同机型/采样率 `flush()` 挂死风险，应排在 P0 之后按复测数据决定。

## Verification

- 只读采集一加 PJX110（Android 17，进程 PID 1025）完整诊断日志（12 MB，84,731 条）、`dumpsys batterystats`、`dumpsys power`、`dumpsys audio`、`dumpsys activity services`、`ps/top` 线程 CPU 与应用目录文件统计（未导出任何凭据或 API Key，未改动设备运行态）。
- 所有会话耗时、错误码、Edge 建连分布、火山请求耗时、`prepare` 耗时分布及 `batterystats` 排名均经离线脚本逐条核对验证。

## Consequences

- **收益**：确认 `beta.12–13` 核心听书稳定性与 `huoshan` 适配达标；厘清 NovelTTS 在耗电榜长期靠前的双重原因（71.2% 为静音保活导致的 Android 音频双记账，20.2% 为可实打实削减的真实高 CPU/I/O），为下一轮降耗提供精确的 P0/P1 优先级与复测对比基线。
- **代价与待补测项**：本轮长测未覆盖 `huoshan` 19 个 MP3 音色在真机上的连续播放，也未在优化前单独测算关闭 `forwardFreezeGuard` 的对照 `batterystats`；[beta.15 非插电复测](2026-12-27-beta15-battery-and-idle-audio.md)已定位静音轨空闲超时，`prepare` P50、CPU 与通知投递的优化幅度仍需同负载复测。

[历史快照：「阅读」转发与系统 TTS 长时间停声的分段排查](../../archived/testing/2026-12-16-http-and-system-tts-stall-investigation.md)
