# Agent Note: 「阅读」转发与系统 TTS 长时间停声的分段排查

Status: implemented
Archived: 2026-12-25

## Problem

「阅读」先用 HTTP 转发，卡顿后切到系统 TTS，仍发生长时间停声。前者有一对相隔 64 ms 的请求，后者已交付第一段。两次都有 Edge 尝试在未产出 PCM 时超时。仅凭阅读器显示播放中、服务进程还在或事后看到进程冻结，无法确定音频在哪一步中断。这里记录已执行的排查和回归策略，现场故障仍开放。

## Decision

以入口、请求、片段和尝试为单位对齐。把客户端发起、服务接收与规划、合成线程出队、后端返回、音频交付、播放器消耗分别取证。现场时间用于对齐跨进程事件，耗时按各自的单调时钟读数报告。请求总时长、单次后端尝试和用户实际无声时长分别记录。

| 现场现象 | 可确定的边界 | 仍需区分 |
| --- | --- | --- |
| HTTP 首个请求复用连接后 82.13 秒超时，输出 0 字节。后一个已取消，之后才报排队 82.10 秒 | 同一 [HTTP 后端](../../../../app/src/main/java/app/noveltts/forward/ForwardServer.kt)有串行计划线程。[合成器](../../../../app/src/main/java/app/noveltts/engine/MultiSegmentSynthesizer.kt)在 `enqueue` 打印开始，随后 `spoolAt` 才检查取消 | 后一条出队日志不能证明又发出一次网络合成。前一条为何迟迟没有音频还需核对线程是否运行 |
| 后续 HTTP 已完成，约 33 分钟没有新的合成开始或结束记录，之后切到系统 TTS | HTTP 开始日志在规划后，结束日志在 `finally`。阅读器媒体状态与服务存活都不能证明有在途请求 | 同时核对阅读器下一次发送、服务接入、响应状态与播放头。空窗不计入单次合成耗时 |
| 系统 TTS 首次交付 543 ms，第一段结束，第二段 Edge 已连接但单次尝试 301.746 秒后仍为 0 字节 | 第一段能交付。第二段等待超过短文本单次预算。后续请求 481 ms 交付首音 | 取同一主进程在停声期间的冻结状态和超时线程进度。事后空闲时冻结不能解释此前两段故障 |

### 计时与取消边界

- HTTP 和系统 TTS 分别创建 [EntryDependencies](../../../../app/src/main/java/app/noveltts/runtime/EntryDependencies.kt)。同一入口的前序请求可以拖慢后续计划，切换入口后没有继承同一条计划队列。
- [Edge](../../../../app/src/main/java/app/noveltts/engine/edge/EdgeTtsEngine.kt) 的 5 秒检查仅在复用连接发送 SSML 后、尚未开始解码首帧且事件循环能够继续时生效。`connected` 不能证明已经发送 SSML。新连接、后续解码和整个请求没有这项 5 秒保证。
- 进入单次尝试时用 [synthesisTimeoutMillis](../../../../app/src/main/java/app/noveltts/engine/api/EngineApi.kt) 取配置下限和 `20000 + 150 × 字数` 毫秒中的较大值，上限 300 秒。配置为 10–180 秒，默认 60 秒，所以 14 字的单次预算为 22.1–180 秒。重试另计。现场的 `spool-deadline` 记录单次尝试，不能把 301.746 秒解释成多次重试之和。实际配置值、定时回调何时获得执行机会未知。
- 现场版本的流式 `awaitReady` 等待首块或终态，依赖 `finish` 唤醒。`startSpool` 在调用引擎前启动独立定时任务。[系统回调](../../../../app/src/main/java/app/noveltts/service/SynthesisCallbackPump.kt)另有 600 秒空闲保护，首音预缓冲仅在收到音频后计时。进程若整体暂停，进程内定时器也无法运行。

### 这次停声发生在哪一步

系统 TTS 第二段只排队 1 ms，第一段还在交付时就启动了预取。语音轨停下后又过 1.836 秒，第二段才记录 `connected`。同一次尝试的超时快照只有 `queue-finished` 和 `connected`，没有 `connected-reused`、`first-compressed-frame`、`decode-start` 或 `first-pcm`。按当前 Edge 实现，该次走新连接路径，已有证据把中断定位在收到首个有效压缩音频帧之前。握手回调在发送语音配置前就记录连接成功，日志无法进一步区分尚未发送、远端未返回或本地未处理。

从 `connected` 到 `spool-deadline`，设备墙钟走过 295.761 秒，应用单调时钟走过 295.760 秒。[Android 系统时钟实现](https://android.googlesource.com/platform/libcore/+/refs/heads/android15-release/ojluni/src/main/native/System.c)使用 `CLOCK_MONOTONIC`。两者近乎一致，整机深眠几分钟无法解释这段差值。单个进程被暂停时，系统单调时钟仍可前进。

请求尚未结束时，主线程和稍后抓到的 32 条线程记录均显示 `S get_signal`，其中包括计划、预取、超时、Edge 和网络线程。同一进程在另一次有直接冻结标志的空闲样本中，64 个线程也都停在 `get_signal`。[一加 Ace 3 Pro 公开内核](https://github.com/OnePlusOSS/android_kernel_oneplus_sm8650/blob/954db9a778f839f44d05ee280da82cb3adf0e2dc/kernel/signal.c)的 `get_signal` 可经 `do_freezer_trap` 进入 `cgroup_enter_frozen` 并让出执行。结合取消和超时同毫秒出现，进程整体暂停最能解释等待为何被拉长。该等待点还有其他路径，缺少在途冻结标志，不能断定具体触发策略或冻结起止时间。

HTTP 两次取消、Edge 响应超时及暂存超时集中在 28 ms 内。Edge 循环先检查单次总预算，随后才检查复用首帧。若线程恢复时已经过期，会先报响应超时。该阶段没有同步的线程或冻结样本，无法把它和系统 TTS 归为同一原因。

### 再现场取证

1. 先保留原配置和当前请求。按设备时间记录入口、屏幕、进程 PID、超时设置、保持唤醒选项和实际持锁。系统 TTS 通过 `PlaybackSession` 申请播放会话，持锁取决于设置。单凭转发前台服务常驻不能推断播放锁已持有。
2. 在发声、停声、恢复三个时点从进程外读取同一 PID 的 `cgroup.events`、`cgroup.freeze`、线程等待点、音频焦点和语音轨。核对 PID 是否重建、设备是否休眠。仅当请求在途与冻结区间重合，且解冻后线程与定时器恢复，才把冻结列为该次长等待的促成因素。若持续可运行，优先核对计划线程、定时线程和连接事件循环各自最后进度。
3. 分入口用短测试文本对照 Edge 与本机离线音色，先亮屏再熄屏。标记缓存命中，复用与新连接分开。若 HTTP 没有新请求，核对阅读器发送与服务接入。若已有 PCM，继续核对 HTTP 响应或系统回调及实际语音轨。每次核验取消、迟到音频和下一句恢复，记录听感。

## Existing decisions

[锁屏防挂起与 Edge 连接池收敛](../bug-fix/2026-12-19-lockscreen-suspend-wakelock-and-edge-pool.md)承接 2026-12-19 一加锁屏深睡与连接池陈旧复用根因修复。

[流式等待与转发队列](../bug-fix/2026-12-16-streaming-timeouts-and-forward-queue.md)承接本次排查发现的应用内等待缺陷。

[真机分层验证](2026-12-01-device-pressure-and-playback-boundaries.md)约束设备与模拟结论，[在线预取](../architecture/2026-12-04-online-speech-latency.md)、[Edge 复用](../architecture/2026-12-09-edge-streaming-and-rules-ipc-cache.md)及[流式管线](../architecture/2026-12-09-unified-online-streaming-pipeline.md)分别约束交付顺序、首帧检查和诊断。四篇部分相关，保留原决定并互链。检索提案、实施和否决记录后，导入票据、通知图标、后台续读写入及页面状态归属均不涉及此次超时判断，无需替代或归档。

## Alternatives considered

- 直接缩短所有在线请求的超时能加快普通网络故障的反馈。但短段已经超过单次预算，若定时任务也没有运行机会，缩短数值无法解决这次异常，还会误伤慢速正常连接。
- 先放宽电池限制可快速试用绕行方案，但会改变停声现场。保留原条件，先对齐播放中的冻结与恢复，再决定是否有必要做电源策略对照。

## Verification

对照 `1.3.1-beta.4` 与 `beta.7`，包含合成器与单段预算函数的两份 DEX 分别同摘要。另核对了两个包的 Edge 复用首帧检查、HTTP 配置范围与系统回调空闲常量。未据此推断两包整体一致。

[合成器回归](../../../../app/src/test/java/app/noveltts/engine/MultiSegmentSynthesizerTest.kt)使用模拟引擎和真实计划、预取及暂存逻辑。前序无音频时取消排队项，再停止前序，只有前序和新请求进入引擎，迟到回调没有交付。另一用例让第二段保持无输出，注入 200 ms 预算，验证第一段完整交付、第二段失败并取消上游、后续请求可完成。连同 HTTP、系统回调、预取和 Edge 帧解析，共 6 套件 56 项通过。

另做两次隔离实验，使用真实的 `SpoolAttempt` 定时和首块等待。先让上一个请求的上游取消阻塞单线程 `noveltts-spool-deadline`，第二个请求预算设为 200 ms。后端完全沉默时，等待 1000 ms 仍无终态，解除阻塞后约 1004 ms 以 `-4` 结束。模拟后端自行检查相同截止时间时，定时线程仍被阻塞，约 205 ms 就收到 `-8`。这说明定时线程受阻加上后端无回调可以拖长等待。独立检查仍在工作的情况下，单独阻塞定时线程不足以复现。两个用例都没有使用真实 Edge 连接，也没有在设备上复现冻结。

## Consequences

受控用例证明线程正常运行时的取消与恢复路径。它们未模拟厂商进程冻结、真实网络和扬声器。关闭故障还需在原触发设备上分别核验两入口，确认等待可结束、停止后没有迟到播放、下一句可听。未复现时保留样本范围与缺失证据。
