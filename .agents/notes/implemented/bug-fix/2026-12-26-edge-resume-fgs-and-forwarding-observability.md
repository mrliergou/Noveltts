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

- 「接入连接」在应用取出套接字并读取内存中的超时值后、入队前记录。按同机时间、`listen-port` 和本机源端口 `loopback-port` 对照[系统队列](../testing/2026-12-28-beta16-reader-restart-and-idle-release.md#现场采集顺序与验证边界)。非回环只标 `remote`，不写对端地址、远端端口、请求头或正文。接入不代表已通过授权，端口号可能复用。「开始处理」的 `queue-ms` 从应用接入算到工作线程开始处理，包含登记连接与排队的耗时。接入线程不等配置锁，内核排队和后续读取合成配置的等待均不计入该字段。
- [ForwardServer.kt](../../../../app/src/main/java/app/noveltts/forward/ForwardServer.kt) 把监听开始升级为 `key`，并记录 `HTTP 转发停止监听`（host/port/reason），覆盖配置关闭、重新配置、服务停止、接收连接失败、监听线程中断和请求调度停止；正常停止不会重复记录。
- [ForwardRequestContext.kt](../../../../app/src/main/java/app/noveltts/forward/ForwardRequestContext.kt) 以 `@Volatile currentStage` 保存阶段；`cancel()` 的终止日志带当前阶段。`TtsHttpHandler` 同步更新 context 阶段，继续保留请求 ID、状态码、错误类型与 `client_disconnected` 语义。
- `write-audio-response` 按 `write → flush → record` 统计字节，只有 flush 成功才累计 `response-bytes-written`，并记录 `response-bytes-total`；`BufferedOutputStream` 下短响应最终 flush 失败不会再虚报为已写出 total。[I-025](2026-12-29-i025-staged-playback-recovery.md) 将最终分类与错误响应刷新结果分开。首写开始后不追加 JSON，异常只记录类型。
- [LogPage.kt](../../../../app/src/main/java/app/noveltts/ui/log/LogPage.kt) 为 4 个 `edge-resume-*` 和 7 个 `playback-*` 事件补中文显示名，导出保留原始事件名。

### 4. HTTP 静音保活排入、执行与停轨观测

[FreezeGuardDiagnostics.kt](../../../../app/src/main/java/app/noveltts/service/FreezeGuardDiagnostics.kt) 关联 [ForwardForegroundService.kt](../../../../app/src/main/java/app/noveltts/service/ForwardForegroundService.kt) 与 [ForwardFreezeGuard.kt](../../../../app/src/main/java/app/noveltts/service/ForwardFreezeGuard.kt)，补足 [beta.15 静音轨逾期](../testing/2026-12-27-beta15-audit-open-risks.md)无法区分回调迟到与停轨调用阻塞的缺口。

- `forward-guard-service-create`、`destroy-start/finish`、`dispatch`、`scheduled`、`timeout`、`cancelled`、`screen-on` 记录服务创建/销毁、工作线程投递主线程结果、定时排入结果、回调到达、取消与亮屏快照。所有事件使用 `forward-guard-` 前缀，带同实例 `service` 标识、线程名末 24 字符和 `e/u` 两个时钟采样；定时器带递增 `seq`，可把同一次排入与执行配对。
- `scheduled` 包含 `accepted`、`delay` 与计划 `dueE/dueU`；`timeout` 包含相对该计划的 `lateE/lateU` 与 `sleepDelta`（两时钟期间增量之差）。`deadline` 是按最近请求活动计算的业务截止，持续听书续期后可以晚于当前定时任务的 `dueE`；这些值仅用于观测，不决定排入或停轨。
- `renewed` 最多每分钟记录一次；准确的最后活动时刻同时进入定时执行、亮屏和停轨快照。新增事件只走 `VERBOSE` 下的 `key` 通道，绕过普通日志每秒限流，不新增定时任务、轮询、唤醒锁或磁盘配额。
- `start-call/return` 与 `stop-call/return` 包围现有音轨驱动调用，停轨原因区分 idle、music、disabled、server-stopped、destroy。`stop-return` 仅证明驱动调用已经返回，不能替代系统 AudioMix/WakeLock 释放证据；底层已有异常处理和五分钟窗口保持原语义。
- 诊断快照无锁读取 `active` 和 `lastActivityMs` 可见字段，允许并发边界的两字段来自相邻状态；它不能用于运行时判定。这样主线程回调到达日志不会等待被 AudioTrack 调用占住的保活锁。`destroyed` 与服务销毁顺序保持待定位状态。

## Alternatives considered

### 只增加一个统一“诊断开关”而不增加事件

最强理由是实现最少、不会增加日志格式复杂度。未采纳原因是统一开关无法补出当前缺失的续传、保温和监听生命周期字段；即使全量开启，现有日志也没有这些状态。

### 记录每次 lease、每句和每次通知

最强理由是可逐条还原 1,525 次 FGS 周期。未采纳原因是日志量和 I/O 会反过来影响待测生命周期；状态迁移加请求 ID 足以验证保温是否复用、是否到期停止。

### 先不实现 HTTP 监听启停，只靠现有请求日志

最强理由是请求日志已经能证明服务端是否收到请求。未采纳原因是“没有请求”有两种完全不同的原因：阅读器没发起，或 NovelTTS 还没绑定端口；没有监听开始/停止关键事件就无法区分。

### 现在加入 OkHttp DNS/TCP/TLS EventListener

最强理由是能进一步回答“哪一跳重置连接”。未采纳原因是当前 5 次 Edge 流停顿和 FGS 生命周期问题并不依赖 DNS/TCP/TLS 细分；先补低风险、直接覆盖当前问题的关键事件，弱网细分留待后续真实样本仍无法归因时再引入。

### 在补观测时直接换定时器或加周期兜底

最强理由是可能立即缓解静音轨逾期，但会改变原触发路径且无法证明是哪种机制导致迟到。当前批次只增加观测，保留同条件对照；取得原机证据后再选择修复。

### 每次请求都记录续期，或在保活锁内读取完整状态

最强理由分别是完整事件链和一致快照。前者增加持续听书的日志写入，后者会把等待音轨锁误看作回调尚未执行。因此续期只采样，关键事件携带最新截止；诊断字段独立可见并明确快照边界。

## Verification

- [MultiSegmentSynthesizerTest](../../../../app/src/test/java/app/noveltts/engine/MultiSegmentSynthesizerTest.kt) 覆盖续传成功/失败/取消/超时、连续两次续传累计偏移、缓存跳过、正常路径零续传事件与正文不入日志。
- [PlaybackSessionLifecycleTest](../../../../app/src/test/java/app/noveltts/service/PlaybackSessionLifecycleTest.kt) 覆盖启动去重、保温调度/复用/到期、停止请求与实际释放区分、取消停止不误记释放、锁 provider owner 交接与旧实例清理隔离。
- [ForwardProtocolTest](../../../../app/src/test/java/app/noveltts/forward/ForwardProtocolTest.kt) 覆盖生产同构 `BufferedOutputStream` 的 flush 失败字节计数、分段写回失败、正常 200 与客户端断开带 stage。
- [LogMessageTest](../../../../app/src/test/java/app/noveltts/ui/log/LogMessageTest.kt) 覆盖新增事件显示名与原始事件名保留。
- [FreezeGuardDiagnosticsTest](../../../../app/src/test/java/app/noveltts/service/FreezeGuardDiagnosticsTest.kt) 覆盖深睡与运行态迟到分离、续期后业务截止、拒绝排入、取消与实例隔离、BGM 让位/续期/空闲/销毁停轨顺序、普通限流下关键事件留存、BASIC/OFF 过滤，以及音轨停止阻塞时回调观测仍可完成。
- 原有 Edge/FGS/HTTP 观测批次的定向测试与全量 `.\gradlew.bat --console=plain :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` 通过（70 套件 / 561 项，560 通过、1 项显式跳过、0 失败、0 错误）；该批次独立审查发现的 Medium/Low 问题均已修复并复核通过。
- 保活观测与日志隐私批次通过全量 `:app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleBeta`（71 套件 / 570 项，569 通过、1 项既有本机替换评估跳过、0 失败、0 错误），产物为 `1.3.1-beta.16 / code 35`；笔记校验通过。APK 签名有效且证书与 beta.15 相同。已获授权安装至一加 PJX110：升级前保留 34 份诊断与 20 份配置/偏好，54 份本地副本均与设备哈希一致；安装后 APK 哈希匹配，安装前后及启动后配置/偏好 0 差异，启动检查通过。非插电保活复测尚未执行。

## Consequences

- **收益**：下一版日志可直接验证 Edge 续传是否发生、跳过/追加多少字节；可直接统计 FGS 启动、保温调度/复用/到期和实际释放锁；可区分监听未就绪、客户端断开与写回阶段失败。
- **代价与边界**：新增 `key` 事件仍只在 `VERBOSE` 详细模式采集，下一轮真机复测必须使用 `VERBOSE + 32 MiB`。每次 HTTP 音频响应增加分段 flush 以保证写回计数准确；底层单次 `write()` 内部部分写出后抛异常时，Java API 无法返回精确部分字节数，日志只能给出不会高估的下界。
- **保活观测边界**：每分钟续期采样及状态迁移增加少量日志；I-026 自动停轨缺陷尚未修复。双时钟能区分休眠时差与运行态迟到，但不能单独区分 OEM 进程冻结与主线程阻塞，仍需同时采集系统音频/进程证据。日志队列拥堵或进程被杀仍可能丢失关键事件。
- [beta.15 非插电复测](../testing/2026-12-27-beta15-battery-and-idle-audio.md)已核对播放服务启停、保温复用、显式停止与音频锁退出时序。自然到期、Edge 续传效果与弱网归因仍需分别验证。
- [beta.15 HTTP 逐笔复盘](../testing/2026-12-27-beta15-http-504-and-reader-replay.md)通过阶段和写回计数区分了 4 笔合成超时与 1 笔只确认刷新 HTTP 头的断连。错误响应写出结果和阅读器播放位置仍不可见。
- [beta.15 日志审计](../testing/2026-12-27-beta15-audit-open-risks.md)确认：`playback-service-start`/`playback-stop-release-locks` 是状态机事件而非系统实际时刻，`system-first-delivery` 的 segment 为 null，预缓冲日志缺少请求 ID，且本轮未触发 30 秒自然到期；这些字段只能按现有语义解读，下一轮需补测或补字段。
