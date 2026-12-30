# Agent Note: I-025 分阶段修复朗读停声与请求超时

Status: implemented

## Problem

一加 PJX110 上，阅读器经 HTTP 转发听书时会停声，切到新章节或重开朗读后恢复。改用系统 TTS 后也有等待很久才读出下一段的情况。用户需要听到完整、按序的句子，停止后不能追播旧音频，下一次请求仍能正常朗读。

[beta.16 复算](../../implemented/testing/2026-12-29-i025-existing-logs-and-exit-audit.md) 发现两种不同的等待。系统 TTS 的 35 笔慢首音中，34 笔在首压缩帧到达前已经等待至少 5 秒。HTTP 的 38 笔长排队中，29 笔出队后已记录的输出段全部命中缓存。另有应用长时间无日志、阅读器未发来新请求及系统回收进程的样本。只调网络超时无法覆盖这些情况。

## Decision

[既有诊断复算](../testing/2026-12-29-i025-existing-logs-and-exit-audit.md)分别衡量 HTTP 计划排队和系统 TTS 正文首音。服务端的接入、首块 PCM、完整 WAV 写出，以及阅读器实际开始播放是不同的事件。没有新请求、进程退出、后台调度停顿仍分别取证。

### HTTP 截止、取消与写出

[ForwardRequestContext](../../../../app/src/main/java/app/noveltts/forward/ForwardRequestContext.kt) 在同一临界区检查从接入起算的绝对截止、选定唯一结果并取走句柄。取消在锁外执行。截止任务还没运行时，恢复执行的处理线程也检查时间。已确定的断连、停止或超时不被迟到的规则失败覆盖。成功刷新最后一块后再裁决成功，后续停止不能改写已成功的结果。

[TtsHttpHandler](../../../../app/src/main/java/app/noveltts/forward/TtsHttpHandler.kt) 在首次写响应前标记开始。响应头、WAV 头、PCM 分别刷新，只有刷新成功的部分计入 `response-bytes-written`。首次写入抛错也可能已发送部分响应头，因此一旦开始就不再写 JSON。中断时的 499 是服务端诊断分类，不能推断客户端收到 499。尚未开始响应且连接可用时，错误 JSON 的刷新结果单独记录。截止任务仍关闭套接字以解除阻塞。

[RulesProcessClient](../../../../app/src/main/java/app/noveltts/rules/RulesProcessClient.kt) 用 `RuleProcessException` 区分可在客户端识别的等锁、连接或执行超时（504）、不可用与取消（503）。输入和展开超限仍为 400。预览仍可捕获 `PipelineLimitException`。不按中文文案猜测类型，子进程已有字符串错误沿用原处理，`RuleReply` 和白名单编解码不变。规则执行超时仍先解绑再终止工作进程。对外错误码见 [HTTP 接口](../../../../docs/HTTP_API.md)。

### Edge 首帧和重试

系统 TTS 对尚未交付本段 PCM、免账号且还有同音色重试机会的 Edge 兼容音色试用 6 秒新连接首帧上限。HTTP 保持原短首帧条件。应用内、末次尝试和按偏移续传保留 10 秒，复用仍为 3.5 秒，帧间仍为 8 秒。首帧以压缩帧到达时刻判断，`TurnEnd` 仍排空解码器。持续有压缩帧却没有 PCM 的样本不足以支持另加短时限，沿用单次总截止。HTTP 剩余预算连下一次退避都无法完成时，立即以 `retry_budget_exhausted` 结束。未增加尝试次数、并发竞速或付费重发。

[EdgeTtsEngine](../../../../app/src/main/java/app/noveltts/engine/edge/EdgeTtsEngine.kt) 在详细日志中以 `attempt` 和 `conn` 区分复用失败后的内部换连与外层重试。`edge-turn` 的 `sent-budget-ms` 和 `remaining-ms` 分别记录发送 SSML 和本轮结束时的剩余时间。`frame-ms`、`pcm-ms` 从发送后起算，缺失为 −1。只记录计时、序号和复用状态。重置或握手失败若发生在首帧限时之前，缩短首帧上限没有收益。

### 仅在完整缓存可用时绕过 HTTP 排队

[合成器](../../../../app/src/main/java/app/noveltts/engine/MultiSegmentSynthesizer.kt) 在 HTTP 请求重叠时复用该入口的预取线程。它按提交顺序检查是否能从缓存完整交付，不在此线程调用上游。合成配置、书籍版本、角色摘要、替换规则与音色修订需一致。人物发现、章节标题和超过 8 个合成批次的请求走串行计划，以保持候选写入、切章音效和打开文件数量的边界。

1. 用原批次、全文、参数和修订构造缓存键。文件存在只供初筛。必须持有所有可读文件的租约才能开始输出，部分获取失败释放已持有的租约。重用原有账号检查、段间静音、PCM 上限和取消路径。
2. 关键事件 `http-cache-ready` 表示分流时已经完整可读。调试事件 `http-cache-queued` 记录第一个缺失批次。若后续在计划线程命中，不能将它计作提交时已命中。未命中的请求排在原计划线程复查，仍可复用前一请求刚写入的完整结果。
3. [ForwardDialogueOrder](../../../../app/src/main/java/app/noveltts/forward/ForwardServer.kt) 保持会话记忆的提交顺序。提前完成的请求把完整继承状态暂存到最近的未完成前序请求，连续完成只保留最后一份。失败本身不产生继承状态，也不丢掉后序已成功的状态。暂存量受在途请求数约束，不保留正文或 PCM。

### 与已有决策的关系

[总截止与转发队列](2026-12-16-streaming-timeouts-and-forward-queue.md)、[弱网首帧](2026-12-25-http-edge-weak-network-recovery.md)、[写回观测](2026-12-26-edge-resume-fgs-and-forwarding-observability.md)和[认证缓存](../architecture/2026-12-19-authenticated-online-audio-cache.md)与本决定部分重叠。既有[增量续传](2026-12-26-edge-partial-stream-stall-resume.md)与[防冻结保活](2026-12-20-forward-freeze-protection-and-edge-stall-recovery.md)保持原边界。日志设置、安装包、角色和声音池提案独立。没有完全取代的实施笔记或需要否决的旧提案。

## Alternatives considered

- **直接增加计划线程。** 能并行处理独立请求，但 38 笔长排队中有 34 笔与重叠任务的长度和摘要相同。先确认内容与缓存就绪时刻，避免给同一任务重复发包或打乱对话继承。
- **把复用首帧上限统一改为 2.5 秒。** 失败连接可更快退出，但已有 27 个可配对首帧在该时长之后才到达。先对照完整尝试序列，避免将慢成功变成重复连接。
- **在 HTTP 失败时发送静音或部分 WAV。** 阅读器可能继续向后播放，代价是丢句或把静音长久缓存成成功结果。保留明确失败和完整响应约束。
- **延长总预算或持续保活。** 能给慢连接更多时间，但会增加队列等待和空闲耗电。进程若被系统暂停，进程内计时器也无法准时执行。

## Verification

- `ForwardProtocolTest` 最初新增的 5 项在旧实现上全部失败。修复后覆盖截止与规则失败竞争、迟到挂接、停止与末次刷新竞争、首写部分成功、刷新抛错、取消及连接关闭。结合 `ForwardServerTest` 与 `RuleWireTest` 验证相同错误文字下的类型映射、进程回复及预览。
- `EdgeFramesTest` 对照 3.5、6、10 秒边界和已有慢成功样本。模拟首轮无帧且末轮在 9,999 ms 到帧时，含 250 ms 退避的两次等待从 20,249 ms 降至 16,249 ms。提前重置的两组时间相同。6,001 ms 才到的假设首帧会增加一次尝试。该对照不包含真实握手和用户听感。
- `MultiSegmentSynthesizerTest` 阻塞前序假后端，原实现的双段全缓存请求 1 秒内无法结束。现实现可在不释放前序请求时返回一致的 PCM 和段间静音。重叠的同句只调用一次上游，部分命中、相同前缀不同全文、不同语速分开处理。取消与账号撤销后不遗留租约，后续请求能恢复。
- `ForwardServerTest` 在 JVM 上将 HTTP 处理、PCM 收集、真实计划线程与磁盘缓存串联起来，替换外部语音服务。前序阻塞时可先收到一致的完整 WAV，取消后迟到回调不写出音频，下一句正常返回。
- `:app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleDebug` 通过。71 套件共 587 项，586 项通过，1 项可选本机样本评估跳过。未在设备执行 IPC、弱网或听感验收。

## Consequences

请求分类可逐笔核对，整句缓存可避开无关上游等待。代价是重叠请求额外检查文件，持有至多 8 个读租约，提前返回时角色继承在前序结束后才生效。若前序尚未产出音频，后续同句仍需等待。现有摘要只覆盖前缀，不足以证明应共享在途工作。6 至 10 秒区间的慢成功可能变为重发，需同时对比首音、后续段、重复发包和完成率。

I-025 保持开放。原机使用非敏感编号短句分别核对 HTTP 和系统 TTS 的过章、断网恢复、主动停止、下一句和重启。游戏前台停声时应先保留同期冻结事件、线程和阅读器状态，避免主动唤醒改变现场。仅凭服务端刷新成功或本机测试不能判定是否跳句，也无法排除系统冻结、进程退出或阅读器停发。
