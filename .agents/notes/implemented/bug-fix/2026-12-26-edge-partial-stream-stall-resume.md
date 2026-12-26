# Agent Note: Edge 首批 PCM 后流停顿的同音色续传恢复

Status: implemented

## Problem

Edge 增量合成在首批 PCM 已交付后如果发生 `edge-stream-stall`，[MultiSegmentSynthesizer](../../../../app/src/main/java/app/noveltts/engine/MultiSegmentSynthesizer.kt) 的 growing-spool 路径会把该段直接失败，因为已经播放的音频不能回放，外层重试也无法从头重放。2026-12-26 跨夜复盘中，这类失败发生 5 次（请求 `fc221de5`、`7107a80e`、`5022f7ca`、`9a4c4614`、`b7101ee1`），均停顿约 7.77–8.01 秒后以 `合成失败 [-8]` 结束。修复前，Edge 的首帧短超时和 10 秒握手超时只能保护“尚未交付首批 PCM”的路径，无法覆盖这条真实失败路径。

## Decision

[MultiSegmentSynthesizer](../../../../app/src/main/java/app/noveltts/engine/MultiSegmentSynthesizer.kt) 在增量交付层增加**同音色、同段、从已交付 PCM 字节偏移继续**的有限续传恢复，仅用于 Edge 兼容音色：

- `streamGrowing` 记录已经通过 `listener.onAudio` 交付给消费者的 PCM 字节数；流在首批 PCM 之后以可重试网络错误结束时，在剩余请求预算和 `RetryPolicy` 允许范围内重新发起同音色请求。
- 续传尝试使用新连接（`preferFreshConnection = true`），读取新合成文件时精确跳过已交付字节数，只把剩余字节继续交给同一个 listener；不再次触发 `onStart`、`onVoiceSelected` 或 `onPlaybackStart`，不切换到备用音色，也不重放已交付前缀。
- 续传仅允许无账号的 Edge 兼容增量音色，并受 `RetryPolicy` 上限约束；新尝试在到达已交付偏移前结束、超时、被取消或返回 401/403 时，沿用统一 `failJob` 路径，保证 listener 只收到一次终止回调。
- 续传过的段不把不完整或拼接后的临时文件直接写入音频缓存；未发生续传的普通 Edge 增量流式仍按原路径缓存。
- 保持现有 `edge-stream-stall` 8 秒判定、现有 `ElapsedClock`/截止时间和取消语义不变，不把等待时间改成无限。续传请求沿用原请求的截止时间，且不使用 HTTP 短首帧限制。

## Alternatives considered

### 延长 Edge 流停顿超时，等待服务端自行恢复

最强理由是不改变 PCM 拼接逻辑，最接近现有实现，也能覆盖偶发的 8 秒网络抖动。未采纳原因是这会把用户可听的 8 秒停顿进一步拉长到 10–15 秒，且服务端已经停止发送时仍会失败；8 秒上限本来就是防止长时间静音的保护，不应为少数恢复场景放宽。

### 让 Edge 始终先缓冲完整段再交付

最强理由是整段完成后可以统一走现有外层重试，不需要处理已交付前缀。未采纳原因是这会取消系统 TTS 的增量首音优势：本次实测系统 TTS 首语音 P50 为 692 ms，依赖首批 PCM 尽早进入回调；为了 0.3% 量级的流中断把正常路径整体改为整段缓冲，代价过大。

### 从失败处重新合成并从头重放整段

最强理由是实现简单，直接复用现有重试路径。未采纳原因是前 7.77–8.01 秒的音频已经交给系统 TTS 或播放器，重放会重复用户已经听到的内容；在系统 TTS 回调模型中还会造成回调边界和播放状态错乱。

## Verification

- [MultiSegmentSynthesizerTest](../../../../app/src/test/java/app/noveltts/engine/MultiSegmentSynthesizerTest.kt) 新增续传回归，覆盖 5,000 字节前缀跨 4 KiB 读取块、`edgetts`/`mstrans`/`clipchamp`、同音色 fresh connection、恰好一次完成与首块/音色/播放回调、失败前偏移、较短音频、401/403、取消、截止时间、重试上限、非 Edge 不续传、续传跳过缓存和 spool 临时文件清理。
- 定向 JVM 测试通过；全量 `.\gradlew.bat --console=plain :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` 通过（70 套件 / 551 项，550 通过、1 项显式跳过、0 失败、0 错误）。
- 独立审查确认偏移计算、终态回调、取消/超时/重试、临时文件清理和缓存隔离未发现功能缺陷。

## Consequences

- **收益**：Edge 首批 PCM 后遇到可恢复流停顿且第二次同音色合成成功时，用户不再收到整段失败；正常 Edge 流式首音延迟和现有缓存路径保持不变。
- **代价与边界**：续传依赖两次 Edge 合成前缀逐字节一致；若服务端输出变化，拼接点可能出现轻微音频不连续。续传过的段保守跳过缓存，下一次相同请求会再次访问上游；续传失败或耗尽预算时仍只失败一次。
- **维护边界**：续传逻辑只扩大在可重试流错误、同音色、无账号 Edge 兼容音色的范围；其他流式引擎和需要账号的音色继续沿用既有失败语义。
