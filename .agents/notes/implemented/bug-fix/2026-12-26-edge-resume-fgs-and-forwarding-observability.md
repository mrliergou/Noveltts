# Agent Note: 为 Edge 续传、FGS 保温与 HTTP 转发补齐关键观测点

Status: implemented

## Problem

[beta.14 问题诊断日志覆盖审计](../../implemented/testing/2026-12-26-beta14-diagnostics-coverage-audit.md)确认：现有诊断日志能定位 HTTP 请求阶段、Edge 超时和系统首音，但无法直接验证刚落地的 Edge 首批 PCM 后续传、系统 TTS 前台服务保温生命周期和 HTTP 监听启停；HTTP 阶段变量还停留在 `TtsHttpHandler` 局部，watcher 线程取消时不能稳定带出阶段，写回失败也没有可靠的已写字节数。

## Decision

### 1. Edge 续传关键事件

[MultiSegmentSynthesizer.kt](../../../../app/src/main/java/app/noveltts/engine/MultiSegmentSynthesizer.kt) 在真实续传路径写低频 `key` 事件，仅在发生续传时记录：

- `edge-resume-start`：`attempt`、`resume-from-bytes`、`delivered-bytes`、`code`、`reason`。
- `edge-resume-success`：`attempt`、`skipped-bytes`、`appended-bytes`。
- `edge-resume-fail`：`attempt`、`delivered-bytes`、`code`、`reason`。
- `edge-resume-cache-skip`：`attempt`、`delivered-bytes`、`reason=resumed`。
- 正常 Edge 流式成功、普通缓存命中和未续传请求不产生 `edge-resume-*`；不记录正文、端点或凭据。用户主动取消沿用既有取消事件，不伪造 `edge-resume-fail`；引擎终态失败、超时和短音频产生一次失败事件。

### 2. 系统 TTS 前台服务生命周期事件

[PlaybackSession.kt](../../../../app/src/main/java/app/noveltts/service/PlaybackSession.kt) 与 [PlaybackForegroundService.kt](../../../../app/src/main/java/app/noveltts/service/PlaybackForegroundService.kt) 只记录状态迁移，不按每句 lease 或每次通知刷新记录：

- `playback-service-start`：source、activeCount、restartPending；保温窗口内复用不重复记录。
- `playback-warm-schedule`：每个服务代次首次进入保温窗口记录，含 deadline/remainingMs。
- `playback-warm-reuse`：已连接服务在保温窗口内首次被新 lease 复用时记录。
- `playback-warm-expire`：保温 deadline 真正到期时记录一次。
- `playback-restart-pending`：旧服务销毁且保留待重启状态时记录。
- `playback-stop-requested`：状态机进入停止迁移时记录 reason、activeCount、restartPending 和当时锁快照。
- `playback-stop-release-locks`：只有 `PlaybackForegroundService.stopAndRelease()` 最终确认执行时才记录，表示即将实际释放 WakeLock/WiFiLock；停止被新 lease 取消时不会误记释放。
- 锁状态 provider 由原子 `PlaybackLockStateRegistry` 管理，旧服务清理不会覆盖新服务；`wakeLock`/`wifiLock` 以 `@Volatile` 暴露跨线程快照。

### 3. HTTP 转发监听、阶段与写回观测

- [ForwardServer.kt](../../../../app/src/main/java/app/noveltts/forward/ForwardServer.kt) 把监听开始升级为 `key`，并记录 `HTTP 转发停止监听`（host/port/reason），覆盖配置关闭、重新配置、服务停止、接收连接失败、监听线程中断和请求调度停止；正常停止不会重复记录。
- [ForwardRequestContext.kt](../../../../app/src/main/java/app/noveltts/forward/ForwardRequestContext.kt) 以 `@Volatile currentStage` 保存阶段；`cancel()` 的终止日志带当前阶段。`TtsHttpHandler` 同步更新 context 阶段，继续保留请求 ID、状态码、错误类型与 `client_disconnected` 语义。
- `write-audio-response` 按 `write → flush → record` 统计字节，只有 flush 成功才累计 `response-bytes-written`，并记录 `response-bytes-total`；`BufferedOutputStream` 下短响应最终 flush 失败不会再虚报为已写出 total。
- [LogPage.kt](../../../../app/src/main/java/app/noveltts/ui/log/LogPage.kt) 为 4 个 `edge-resume-*` 和 7 个 `playback-*` 事件补中文显示名，导出保留原始事件名。

## Alternatives considered

### 只增加一个统一“诊断开关”而不增加事件

最强理由是实现最少、不会增加日志格式复杂度。未采纳原因是统一开关无法补出当前缺失的续传、保温和监听生命周期字段；即使全量开启，现有日志也没有这些状态。

### 记录每次 lease、每句和每次通知

最强理由是可逐条还原 1,525 次 FGS 周期。未采纳原因是日志量和 I/O 会反过来影响待测生命周期；状态迁移加请求 ID 足以验证保温是否复用、是否到期停止。

### 先不实现 HTTP 监听启停，只靠现有请求日志

最强理由是请求日志已经能证明服务端是否收到请求。未采纳原因是“没有请求”有两种完全不同的原因：阅读器没发起，或 NovelTTS 还没绑定端口；没有监听开始/停止关键事件就无法区分。

### 现在加入 OkHttp DNS/TCP/TLS EventListener

最强理由是能进一步回答“哪一跳重置连接”。未采纳原因是当前 5 次 Edge 流停顿和 FGS 生命周期问题并不依赖 DNS/TCP/TLS 细分；先补低风险、直接覆盖当前问题的关键事件，弱网细分留待后续真实样本仍无法归因时再引入。

## Verification

- [MultiSegmentSynthesizerTest](../../../../app/src/test/java/app/noveltts/engine/MultiSegmentSynthesizerTest.kt) 覆盖续传成功/失败/取消/超时、连续两次续传累计偏移、缓存跳过、正常路径零续传事件与正文不入日志。
- [PlaybackSessionLifecycleTest](../../../../app/src/test/java/app/noveltts/service/PlaybackSessionLifecycleTest.kt) 覆盖启动去重、保温调度/复用/到期、停止请求与实际释放区分、取消停止不误记释放、锁 provider owner 交接与旧实例清理隔离。
- [ForwardProtocolTest](../../../../app/src/test/java/app/noveltts/forward/ForwardProtocolTest.kt) 覆盖生产同构 `BufferedOutputStream` 的 flush 失败字节计数、分段写回失败、正常 200 与客户端断开带 stage。
- [LogMessageTest](../../../../app/src/test/java/app/noveltts/ui/log/LogMessageTest.kt) 覆盖新增事件显示名与原始事件名保留。
- 定向测试与全量 `.\gradlew.bat --console=plain :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` 通过（70 套件 / 561 项，560 通过、1 项显式跳过、0 失败、0 错误）；独立审查发现的 Medium/Low 问题均已修复并复核通过。

## Consequences

- **收益**：下一版日志可直接验证 Edge 续传是否发生、跳过/追加多少字节；可直接统计 FGS 启动、保温调度/复用/到期和实际释放锁；可区分监听未就绪、客户端断开与写回阶段失败。
- **代价与边界**：新增 `key` 事件仍只在 `VERBOSE` 详细模式采集，下一轮真机复测必须使用 `VERBOSE + 32 MiB`。每次 HTTP 音频响应增加分段 flush 以保证写回计数准确；底层单次 `write()` 内部部分写出后抛异常时，Java API 无法返回精确部分字节数，日志只能给出不会高估的下界。
- **待验证项**：真实 Android 服务上的锁释放时序、通知表现和 `usagestats` FGS 次数仍需下一测试包真机复核；弱网 DNS/TCP/TLS 细分暂不纳入本轮。
