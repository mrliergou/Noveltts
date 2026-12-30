# Agent Note: 听书停声排查保留请求关键事件并区分正文交付

Status: implemented

## Problem

系统 TTS 记录中，30 个合成完成事件缺少接收记录，23 个缺少首次交付。切章音效在 144 ms 即交付的样本，首块正文 PCM 在请求接收后约 11 秒才生成。首次音频、正文交付和真实出声分别需要不同证据。长阶段列表还会挤掉超时迟到量，带上限的首帧异常无法匹配中文说明。

## Existing decisions

[锁屏防挂起与 Edge 连接池收敛](2026-12-19-lockscreen-suspend-wakelock-and-edge-pool.md)基于本篇落地的正文交付与连接序号/关闭原因证据，改用 `CLOCK_BOOTTIME` 计时、补齐请求级唤醒锁并收敛 Edge 空闲池为 1 条 / 15 秒。

检索日志限流、系统回调、流式超时和连接池。[容量与历史](../feature/2026-12-17-diagnostics-byte-budget-and-history.md)负责磁盘总量和筛选，[流式超时](2026-12-16-streaming-timeouts-and-forward-queue.md)负责等待预算，[Edge 连接池](../architecture/2026-12-09-edge-streaming-and-rules-ipc-cache.md)负责连接复用。保留这些约定及[实机判据](../../archived/testing/2026-12-16-http-and-system-tts-stall-investigation.md)，本文补足分阶段诊断和记录优先级。

## Decision

- [DiagnosticsLog.kt](../../../../app/src/main/java/app/noveltts/engine/DiagnosticsLog.kt) 的 `key` 使用 INFO 且只在详细模式采集。关键事件跳过普通日志每秒 20 条的写入限额。队列拥堵时为重要事件留出空间，普通限流按批汇总。写入仍使用有界队列，不让播放线程等待磁盘。
- [SynthesisCallbackPump.kt](../../../../app/src/main/java/app/noveltts/service/SynthesisCallbackPump.kt) 按预缓冲字节位置区分音效、段间静音和正文。平台接受包含首个正文字节的数据块后记录 `system-first-speech`。保留首次任意音频 `system-first-delivery`。平台先停止后拒收只记首次停止。在线引擎取消按信息记录，超时和合成故障仍保留告警。
- [NovelTtsService.kt](../../../../app/src/main/java/app/noveltts/service/NovelTtsService.kt) 在「回调结束」汇总已返回的 `audioAvailable` 次数 `callbacks`、最长调用耗时 `max-callback-ms`、序号 `max-callback-no`（从 1 起，同耗时取首次）及其返回值 `max-result`，另列 `last-callback-ms` 与 `last-result`。没有返回时只写次数与最大耗时为零。这样能区分慢成功后另一次拒收与最慢调用被拒收，无需逐块写盘。停止优先级见 [I-025 尾块处理](2026-12-29-i025-staged-playback-recovery.md#系统-tts-停止与尾块)。
- [MultiSegmentSynthesizer.kt](../../../../app/src/main/java/app/noveltts/engine/MultiSegmentSynthesizer.kt) 对成功写入暂存的 PCM 统计累计字节、相邻写入最大间隔及末块到终态的时间。等待首块超时可见零字节。超时的预算、迟到量、锁等待与结束耗时优先于阶段列表，避免详情截断。日志页兼容带 `limit` 的超时事件，导出保留原始字段。
- [EdgeTtsEngine.kt](../../../../app/src/main/java/app/noveltts/engine/edge/EdgeTtsEngine.kt) 只写进程内序号、连接状态和时间，避免记录端点或认证信息。`open` 为单调时钟建连耗时，`preSend` 为 HTTP 升级请求发出前的总时间，`upgrade` 计到收到响应头。墙钟异常时略去后两项。连接年龄和关闭原因可与下一次新连接配对。保留 25 秒空闲、240 秒寿命和归还时的 5 秒余量。
- [TtsHttpHandler.kt](../../../../app/src/main/java/app/noveltts/forward/TtsHttpHandler.kt) 将通过鉴权的合成请求、首块 PCM、完整响应写出和错误分开记录。只有写出音频并刷新成功才记录成功事件。HTTP 连接关闭本身无法证明调用方收到音频。普通异常日志带请求 ID 与阶段（读取、解析、合成、音频响应写回），从而可把 Broken pipe 等断连和同请求的首块合成事件关联。

## Alternatives considered

取消所有限流会增加高频调试写盘。仅提高容量无法恢复被限流的事件。直接延长连接寿命、提前建连或在音效期间并行预取会改变网络负载和待测时序，先在原寿命下对照音轨耗尽和连接淘汰时间。

## Verification

修复前定向复现超时详情字段丢失和首帧超时中文说明失配。修复后两项通过。JVM 用例还覆盖普通写入额度为零、混合预缓冲分块、平台拒收、迟到回调、断流与零字节差异、轮换阈值、异常墙钟和 HTTP 成功与失败。全量 JVM 497 项中 496 项通过，1 项可选评估跳过。仪器测试编译和 Debug 构建通过。

## Consequences

详细模式的关键事件增加，同容量可回看时长随工作负载变化。设备进程暂停、异常退出或队列完全饱和仍可能导致缺失。平台接收时间不代表扬声器出声时间，握手计时也无法单独区分 DNS、TCP 与 TLS。实机长时间锁屏和 HTTP 转发仍需独立验证。
