# Agent Note: beta.15 日志审计发现与未关闭风险

Status: implemented

## Problem

2026-12-27 对一加 PJX110 `1.3.1-beta.15 (34)` 的非插电取证进行四路只读审计：静音保活、HTTP/Edge、系统 TTS 与日志隐私、性能缓存与付费调用。既有[非插电复测](2026-12-27-beta15-battery-and-idle-audio.md)与 [HTTP 504 研究](2026-12-27-beta15-http-504-and-reader-replay.md)分别覆盖专项现象，但代码级风险、未证假设和跨主题优先级需要集中记录，避免后续把推测当成结论。

## Decision

本轮只记录审计结果与后续验证顺序，不修改运行时代码，也不改变已实施的行为决定。`I-026` 保持 P0，`I-025` 保持 P1，`I-027` 保持 P2；修复前先补齐能区分根因的证据。

### 审计口径

- 以 `verification.json` 清单校验 34 份诊断日志与 26 份系统文件，再按设备时间 `2026-12-26 22:50:13.977` 至 `2026-12-27 08:34:35.071`（UTC+8）筛选非插电窗口。
- 以请求 ID、连接 ID、阶段、耗时、字节数、锁状态和系统事件交叉核对；不把前缀摘要、聚合耗电或跨小时匹配当作全文/播放位置证明。
- 日志可能含正文片段，审计结果只保留时间戳、请求 ID/哈希、计数、代码符号和路径。

## Evidence

### 取证完整性

- 34/34 份诊断文件与清单 SHA-256 一致，26/26 份系统文件哈希一致；非插电窗口 40,704 行，JSON/时间解析异常 0。
- HTTP 计数：772 个连接、768 笔 TTS、763 笔写出 200、4 笔 504、1 笔写回断开；其余 4 个连接为 2 笔读取阶段 404 和 2 笔无 TTS 终态记录。
- 系统 TTS：749 个请求 ID 全部配对接收、首交付、正文首音与回调结束；748 笔完成，末笔 `cb5f11e7` 为 `audio-rejected`。

### I-026：静音保活逾期

- `ForwardFreezeGuard` 于 `22:56:06.955` 启动；最后一笔 HTTP 合成 `fe1d552c` 结束于 `00:21:02.541`，预计 `00:26:02.541` 停轨，实际 `05:20:48.261` 才停用，`AudioMix` 于 `05:20:48.356` 释放，逾期 17,685.720 秒。
- 逾期窗口无 HTTP `/tts`、BGM、状态机转换、应用闹钟、应用 Wi-Fi AP 唤醒或整机 `-running`；可排除请求续期、音乐让位、服务被杀、整机挂起等解释。直接机制仍不能区分 ColorOS 进程冻结、主线程阻塞或单次 Handler 消息异常。
- 代码级风险：`Handler.postDelayed` 的 uptime 时基与 `elapsedRealtime` 截止计算不一致；事件驱动后只有一个主线程回调，无独立兜底；`destroyed` 非 `@Volatile`，`onDestroy` 先关闭 `freezeGuard` 后关闭 `server` 存在在途请求竞态。复核确认 `freezeGuardTimeoutScheduled` 已标注 `@Volatile`，排除该项误报。
- 代码路径：[ForwardForegroundService.kt](../../../../app/src/main/java/app/noveltts/service/ForwardForegroundService.kt)、[ForwardFreezeGuard.kt](../../../../app/src/main/java/app/noveltts/service/ForwardFreezeGuard.kt)。

### I-027：详细日志中的正文与导出标记

- 非插电窗口 256 条归属明细中，128 条带非空 `evidence`，覆盖 149 个段；`evidence` 来自 `Attribution` 保存的最多 20 个 UTF-16 单元旁白原文。
- beta.15 的 [NovelTtsService.kt](../../../../app/src/main/java/app/noveltts/service/NovelTtsService.kt) 使用 `attribution?.toString()` 分组并写入 DEBUG；当时的 [LogPage.kt](../../../../app/src/main/java/app/noveltts/ui/log/LogPage.kt) 导出原样写入 `message/detail`，却固定标注“已脱敏”。
- 当时 [DiagnosticsLog.kt](../../../../app/src/main/java/app/noveltts/engine/DiagnosticsLog.kt) 的脱敏只处理凭据、URL、路径等，不移除任意正文；切回 BASIC/OFF 只裁剪内存，不删除已有详细文件。
- `attributionCounts` 按含 `evidence` 的完整字符串分组，不是按 `kind/confidence` 汇总；`256` 是记录行数，不能当作归属事件数。

### I-025：HTTP 504、队列长尾与写回边界

- 4 笔 504 均在复用 Edge 连接首帧后出现 `edge-stream-stall`，换新连接后耗尽剩余总预算，未写出 WAV；下一笔输入均不同，未见同摘要 HTTP 重发。`fc668623` 与约 5 小时后的系统请求 `d2dd31eb` 的跨入口长度/批次匹配只能支持“可能稍后重读同一段”，不能证明阅读器跳句。
- 10 笔超过 10 秒的成功请求中，`e478bed1` 的 `planQueueMs=12,887`，等待前序请求后即使命中缓存仍耗时 13,039 ms；`planq` P99 6,107 ms、最大 12,887 ms，来源是 [MultiSegmentSynthesizer.kt](../../../../app/src/main/java/app/noveltts/engine/MultiSegmentSynthesizer.kt) 的单线程计划执行器。
- [TtsHttpHandler.kt](../../../../app/src/main/java/app/noveltts/forward/TtsHttpHandler.kt) 仅在进入写回前检查一次取消，截止任务可能在写回期间关闭 socket，形成部分 WAV 或 200/504 竞争；`writeJsonError` 吞掉写错误，服务端 504 记录不能证明客户端收到。`streamSpool`/`streamCached` 在交付回调前缺少再次停止检查。
- 本窗口 `edge-resume-*` 为 0，HTTP 路径明确 `incrementalDelivery=false`；增量续传未被本轮验证。`requestDeadlineNanos` 目前仅 HTTP 入口传入，非 HTTP 入口按每次尝试重算预算，三入口预算语义差异待确认。

### 系统 TTS、观测与付费调用

- 系统 TTS 正文首音 P50/P95/P99/最大为 637/1,079/1,999/2,691 ms；回调结束到下一笔接收 P95 6 ms、最大 853 ms。30 秒保温自然到期未触发：`playback-warm-expire=0`、`playback-restart-pending=0`，本轮只有显式停止。
- 211 条限流提示累计未写入 1,429 条普通 INFO/DEBUG；JSONL 缺少结构化 `requestId/event/thread/sessionId`，749 条系统首音记录的 segment 均为 null。`playback-service-start` 与 `playback-stop-release-locks` 是状态机事件，不等同于系统实际启停/释放时刻。
- 46 笔疑似重复 HTTP 请求中，43 笔缓存命中、3 笔实际重复 Edge 发包、1 笔混合请求含 1 个 Edge 重复批次；未发现 MiMo/HuoShan 付费重复调用。跨入口同时首次请求同一未缓存文本仍可能各自调用付费引擎，需并发测试。
- HTTP `prepare` P50/P95/P99/最大为 67/140/236/357 ms；重叠请求 P95 257 ms、非重叠 112 ms，`CONFIGURATION_LOCK` 竞争是线索但缺少锁等待埋点。停播后 `06:55:37–06:58:46` 仍有 6 次归因 `u0a422` 的 Wi-Fi AP 唤醒，缺少 netstats/socket/alarm 证据，不能归因于应用。
- 现有整机 `45.1%` 原始 charge 速率差跨不同屏幕、网络和后台活动，不能当作 NovelTTS 独立耗电收益。

## Alternatives considered

- **只留在聊天或临时脚本里**：便于快速交付，但下一次接手无法区分已证实结论与初筛假设。未采纳。
- **本轮直接修代码**：可以缩短问题存续时间，但 I-026 的直接机制尚未由日志区分，且本轮目标是审计记录；先补埋点再修复更可靠。未采纳。
- **每个问题新建一篇独立笔记**：边界清晰，但会重复审计口径和跨主题证据。未采纳；保留两篇专项笔记，另建本汇总并互链既有决定。

## Verification

- 四个只读子代理分别核对静音保活、HTTP/Edge、系统 TTS/日志隐私、性能缓存/付费调用；主线程复核关键代码、`@Volatile` 标注、导出路径和证据哈希。
- 审计过程未修改文件；取证目录 34/34 诊断哈希与 26/26 系统文件哈希一致，非插电窗口 40,704 行。

## Consequences

- 交接文档现在可以明确区分：I-026 已证实行为缺陷但直接机制待定位；I-027 隐私风险已证实；I-025 未证实跳句但确认队列长尾和写回边界风险；付费重复调用在本窗口未发现。
- 审计本身未改变运行时行为。后续 beta.16 已加入 [I-026 排入/执行/停轨观测](../bug-fix/2026-12-26-edge-resume-fgs-and-forwarding-observability.md)与 [I-027 归属统计、历史读取和导出隔离](../feature/2026-12-12-diagnostics-log-verbosity-tiers.md)，并覆盖安装至原机；I-026 行为修复仍待同条件取证，I-027 原机导出验收仍待执行，旧 JSONL 原件仍可能包含正文。I-025 先补阅读器侧句序证据，再评估计划队列并发与写回取消检查。
- [beta.16 取证](2026-12-28-beta16-reader-restart-and-idle-release.md)补充了启用保活时多个执行路径同期停顿、切回应用恢复，以及锁屏五分钟正常停轨的新样本；I-025 直接机制仍待证，I-026 与 I-027 均未关闭。
- 代价是下一轮真机复测仍需保留完整非插电窗口、系统历史和日志原件；不能仅凭聚合耗电或下一笔 200 关闭任何一项。

### 既有决定

- [beta.15 非插电复测](2026-12-27-beta15-battery-and-idle-audio.md)与 [beta.15 HTTP 504 研究](2026-12-27-beta15-http-504-and-reader-replay.md)保留专项原始证据。
- [热路径降耗与事件驱动](../architecture/2026-12-25-hotpath-io-cache-and-forward-power-optimization.md)、[转发防冻结](../bug-fix/2026-12-20-forward-freeze-protection-and-edge-stall-recovery.md)和[流式等待上限](../bug-fix/2026-12-16-streaming-timeouts-and-forward-queue.md)约束当前转发、超时与调度行为。
- [关键观测点](../bug-fix/2026-12-26-edge-resume-fgs-and-forwarding-observability.md)、[诊断分级](../feature/2026-12-12-diagnostics-log-verbosity-tiers.md)、[容量保留](../feature/2026-12-17-diagnostics-byte-budget-and-history.md)与[认证在线缓存](../architecture/2026-12-19-authenticated-online-audio-cache.md)分别保留日志、隐私和付费缓存的既有决定；本审计补充其未关闭缺口，不取代原决定。
