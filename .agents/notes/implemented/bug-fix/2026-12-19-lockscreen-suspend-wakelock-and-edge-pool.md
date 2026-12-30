# Agent Note: 锁屏深睡防挂起、含休眠计时与 Edge 连接池收敛

Status: implemented

## Problem

在一加 PJX110（`1.3.1-beta.9 / code 28`）上连续 107 分钟系统 TTS 听书（19,938 条诊断记录，832 次系统 TTS 请求，其中后 52 分钟处于锁屏 Doze/AOD）复核中，亮屏段无超过 3 秒的停顿，但锁屏段出现 6 次 ≥5 秒的长卡顿（最长真实墙钟首音 `18,112 ms`、`16,349 ms`）。将每笔请求的墙钟时间差与单调时钟耗时对齐后，暴露出两类相互放大的根因：

1. **静音间隙触发整机 CPU 深睡，且 `System.nanoTime()` 随挂起停表**：应用未在系统电池优化白名单中，默认 `keepAwake = false` 且 `ForwardForegroundService` 不持有唤醒锁，播放期间仅靠系统 AudioFlinger 的 `AudioMix` 维持 CPU 唤醒。一旦网络抖动或连接失败导致音频轨排空，`AudioMix` 释放、CPU 立即进入深度挂起。在 831 次有首音交付的请求中，恰好 4 次出现墙钟比单调时钟多走 ≥200 ms（分别为 `+8,186 ms`、`+5,006 ms`、`+756 ms`、`+686 ms`），且它们正是全部请求中最慢的 Top 4；同时 3 条对应新连接（`conn=7/10/36`）均因墙钟与单调时钟严重背离触发了握手阶段回退。更糟的是，全链路截止时间与首帧检查依赖 `System.nanoTime()`（`CLOCK_MONOTONIC`），CPU 挂起期间不推进，醒来后超时控制被额外拉长。
2. **Edge 复用连接中断叠加 2 槽连接池陈旧复用污染，而非 240 秒寿命轮换**：全轮 37 条 Edge 连接（复用 397 次）中，关闭原因以 `failure`（17 次）与 `idle-expired`（15 次）为主，`return-age`（240 秒轮换）仅 3 次且下笔首音仅 `2.11–3.03 s`；全部 6 次严重停顿均源于年轻复用连接在发送后静默卡住或中断。`MAX_IDLE_SOCKETS = 2` 与预取叠放留下第二条冷连接，既产生 15 次 25 秒空闲过期与 8 次池内空闲失效，又在外层重试时（如 `b8547752`）把已在池内闲置 21.6 秒的失效连接再次取出，额外白等 `2.81 s`；复用首帧 5 秒上限在代理或网络波动时（如 `3a1197be`）进一步拉长单次无效等待。

若不修复，锁屏听书一旦遇到短暂网络故障导致音轨排空，仍会陷入「复用旧连接慢失败 → 音轨耗尽 → CPU 深睡与单调时钟停表 → 醒后再取池内陈旧连接」的级联停顿。

## Decision

针对锁屏挂起、计时失真与 Edge 复用慢失败三处成因，同时实施三项收敛措施：

1. **统一合成与诊断计时至含休眠单调时钟（`CLOCK_BOOTTIME`）**：新增 [ElapsedClock.kt](../../../../app/src/main/java/app/noveltts/engine/ElapsedClock.kt)，在 Android 运行时使用 `SystemClock.elapsedRealtimeNanos()`（含深睡时间，JVM 单测环境安全回落 `System.nanoTime()`）。[EngineApi.kt](../../../../app/src/main/java/app/noveltts/engine/api/EngineApi.kt)、[RequestTiming.kt](../../../../app/src/main/java/app/noveltts/engine/RequestTiming.kt)、[MultiSegmentSynthesizer.kt](../../../../app/src/main/java/app/noveltts/engine/MultiSegmentSynthesizer.kt)、[BackendScheduler.kt](../../../../app/src/main/java/app/noveltts/engine/BackendScheduler.kt)、[EdgeTtsEngine.kt](../../../../app/src/main/java/app/noveltts/engine/edge/EdgeTtsEngine.kt)、[Mp3PcmDecoder.kt](../../../../app/src/main/java/app/noveltts/engine/edge/Mp3PcmDecoder.kt)、[NovelTtsService.kt](../../../../app/src/main/java/app/noveltts/service/NovelTtsService.kt)、[SynthesisCallbackPump.kt](../../../../app/src/main/java/app/noveltts/service/SynthesisCallbackPump.kt)、[ForwardRequestContext.kt](../../../../app/src/main/java/app/noveltts/forward/ForwardRequestContext.kt)、[ForwardServer.kt](../../../../app/src/main/java/app/noveltts/forward/ForwardServer.kt)、[ChapterSfx.kt](../../../../app/src/main/java/app/noveltts/audio/ChapterSfx.kt)、[MainViewModel.kt](../../../../app/src/main/java/app/noveltts/ui/MainViewModel.kt) 与 [AppPlaybackController.kt](../../../../app/src/main/java/app/noveltts/ui/AppPlaybackController.kt) 的合成截止时间、首帧等待与阶段耗时统一改用 `ElapsedClock`，避免整机挂起造成超时停表或墙钟/单调时钟错位。相比仅在日志层改用墙钟，`CLOCK_BOOTTIME` 既单调防校时跳变，又能让全部内部超时在唤醒后按真实流失时间立即结算。
2. **三入口共享请求级有界 `PARTIAL_WAKE_LOCK` 防睡守卫**：新增 [SynthesisWakeGuard.kt](../../../../app/src/main/java/app/noveltts/service/SynthesisWakeGuard.kt)，内置纯 Kotlin 可测引用计数门控 `WakeLockGate`（单次租期上限 6 分钟，新请求进入即刷新有界租期，活动计数归零立即释放，`AutoCloseable` 幂等防重复释放）。在 [NovelTtsService.kt](../../../../app/src/main/java/app/noveltts/service/NovelTtsService.kt) `onSynthesizeText`、[ForwardServer.kt](../../../../app/src/main/java/app/noveltts/forward/ForwardServer.kt) `serve` 与 [EntryDependencies.kt](../../../../app/src/main/java/app/noveltts/runtime/EntryDependencies.kt) 注入 [MultiSegmentSynthesizer.kt](../../../../app/src/main/java/app/noveltts/engine/MultiSegmentSynthesizer.kt) 的 `wakeLease` 中获取并在 `finally` 中释放，覆盖应用内朗读、系统 TTS 与 HTTP 转发三入口的整个在途请求（含网络重试与静音衔接期）。相比默认打开 `keepAwake` 的 20 分钟会话锁，请求级租约在无在途请求时零持锁，且完整保留 `PlaybackForegroundService` 原有 `keepAwake` 用户选项语义。
3. **收敛 Edge 连接池与重试建连策略**：在 [EdgeTtsEngine.kt](../../../../app/src/main/java/app/noveltts/engine/edge/EdgeTtsEngine.kt) 中将单端点空闲连接上限从 `2` 收敛至 `1`（`MAX_IDLE_SOCKETS = 1`），空闲 TTL 从 `25_000 ms` 缩短至 `15_000 ms`（240 秒总寿命与 235 秒归还淘汰阈值保持不变，严守 300 秒 `Sec-MS-GEC` 窗口），复用连接首帧等待上限从 `5_000 ms` 收紧至 `3_500 ms`（新连接保持 `10_000 ms`）。同时在 [EngineApi.kt](../../../../app/src/main/java/app/noveltts/engine/api/EngineApi.kt) 的 `SynthesisRequest` 上新增 `preferFreshConnection: Boolean = false`：[MultiSegmentSynthesizer.kt](../../../../app/src/main/java/app/noveltts/engine/MultiSegmentSynthesizer.kt) 外层重试（`attempt > 1`）固定置为 `true`，`EdgeTtsEngine.streamSynthesis` 在该标记为真时跳过复用池直接建立新连接，彻底避免失败重试再次命中池内半开/陈旧连接。

## Existing decisions

[HTTP 转发弱网恢复](2026-12-25-http-edge-weak-network-recovery.md)单独讨论免账号 Edge 仍有同音色重试机会时的新连接首帧等待与断连退避。

按 `WakeLock`、`keepAwake`、`EdgeFirstFrame`、`IDLE_TTL`、`MAX_IDLE`、`nanoTime`、锁屏与连接池检索活跃笔记，当场审计结论如下：

- [流式合成等待上限与转发队列过期处理](2026-12-16-streaming-timeouts-and-forward-queue.md)：**部分重叠并翻转其中两项保守选择**（此前决定暂不引入请求级默认唤醒锁并沿用复用首帧 5 秒；本文基于 2026-12-19 真机锁屏深睡证据改用有界请求级 `SynthesisWakeGuard` 与 3.5 秒复用首帧，两篇保留并互链）。
- [Edge TTS 流式解码、连接复用与规则规划缓存](../architecture/2026-12-09-edge-streaming-and-rules-ipc-cache.md)：**部分重叠并收敛连接池参数**（由 2 条空闲连接 / 25 秒空闲 TTL / 5 秒复用首帧调整为 1 条 / 15 秒 / 3.5 秒，并增加重试跳过复用池契约；保留其流式解码与规则缓存设计并互链）。
- [听书停声排查保留请求关键事件并区分正文交付](2026-12-17-playback-diagnostic-timeline.md)：**部分重叠并互链**（本轮真机根因定位直接依赖该篇落地的 `system-first-speech`、连接序号、关闭原因与握手墙钟回退证据；其诊断机制不变）。
- [「阅读」转发与系统 TTS 长时间停声的分段排查](../../archived/testing/2026-12-16-http-and-system-tts-stall-investigation.md)：**部分重叠并互链**（沿用其分阶段取证边界与真机验收原则；本次新增 CPU 深睡时钟差作为系统 TTS 锁屏短卡顿与十秒级停顿的实证补充）。
- [HTTP 转发防冻结静音保活、Edge 中途停顿恢复与连接池槽位回调](2026-12-20-forward-freeze-protection-and-edge-stall-recovery.md)：**后续部分重叠并翻转两条重访参数（互链）**。该篇保留本篇的 `ElapsedClock`、`SynthesisWakeGuard`、`IDLE_TTL_MS = 15_000`、复用首帧 `3_500 ms` 与 `preferFreshConnection = true` 核心决定；基于 beta.10 真机跨夜实测，按下方重访条件新增 HTTP 转发可选静音通道保活，并将 `MAX_IDLE_SOCKETS` 回调为 `2` 以消除系统 TTS 双并发预取的 69 次 `pool-evict`。
- 其余命中笔记（如 `2026-12-04-online-speech-latency.md`、`2026-12-09-unified-online-streaming-pipeline.md`、`2026-12-11-codebase-audit-reliability-and-hotpath-fixes.md`、`2026-12-15-independent-background-music.md` 与 `rejected/architecture/2026-12-01-state-ownership-and-duplication.md`）均不涉及锁屏唤醒锁、单调时钟域或 Edge 池参数取舍，判定无关，无需归档或修改。

## Alternatives considered

- **依赖用户开启 `keepAwake` 或引导手动加入系统电池优化白名单**：最强论据是无需新增运行时唤醒锁代码，且白名单能整体豁免厂商 Doze 与后台网络限制。但 `keepAwake` 默认关闭，开启后会以 20 分钟会话锁覆盖空闲期并增加耗电，无法保护默认配置用户；引导电池白名单在多厂商 ROM 上易被用户拒绝或系统重置，且一旦仍发生挂起，原有 `System.nanoTime()` 停表缺陷依旧存在。因此选择对默认用户无感、请求结束即归零释放的有界请求级守卫，并配合 `CLOCK_BOOTTIME` 兜底。
- **延长 Edge 连接总寿命（超过 240 秒）或保留 2 条空闲连接并周期性发送 Ping 保活**：最强论据是能减少 240 秒轮换并维持预取并发时的双连接热备。但 2026-12-19 样本证实 240 秒 `return-age` 仅出现 3 次（首音 `2.11–3.03 s`），真正拖慢听感的是 17 次连接中断与 15 次空闲过期；且服务端 `Sec-MS-GEC` 窗口限制在 300 秒内，强行延寿会触发 403 失败，而额外空闲连接加心跳保活只会增加锁屏期射频唤醒并在代理波动后残留陈旧套接字污染重试。
- **将 `PARTIAL_WAKE_LOCK` 绑定到服务生命周期常驻持有（直到服务销毁才释放）**：最强论据是实现最简单，连续段间零锁抖动。但在 HTTP 转发常驻空闲或播放异常终止场景下会造成持续耗电，违背最小持锁原则；采用按在途请求引用计数并在 `activeCount == 0` 立即释放、叠加 6 分钟有界租期的方案，既能在连续请求与重试期间无缝覆盖静音间隙，又把异常泄漏上限封死在单次租期内。

## Verification

- 2026-12-19 执行 `.\gradlew.bat --console=plain :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin`，全量 JVM 单测共 **500** 项：**499 通过、1 项可选本机替换评估按配置跳过、0 失败**，AndroidTest 源码编译通过。
- 新增与更新的定向回归：
  - [SynthesisWakeGuardTest.kt](../../../../app/src/test/java/app/noveltts/service/SynthesisWakeGuardTest.kt)：验证 `WakeLockGate` 的 `0→1` 持锁、嵌套请求刷新有界租期、重复 `close()` 幂等、`1→0` 立即释放与再次获取，以及 JVM 环境 `ElapsedClock` 单调递增。
  - [MultiSegmentSynthesizerTest.kt](../../../../app/src/test/java/app/noveltts/engine/MultiSegmentSynthesizerTest.kt)：新增 `retrySetsPreferFreshConnectionAndWakeLeaseReleasesAcrossOutcomes`，验证首轮请求 `preferFreshConnection = false`、重试轮置为 `true`，以及 `wakeLease` 在重试成功、终态报错与外部取消三种结果下均成对释放归零。
  - [EdgeFramesTest.kt](../../../../app/src/test/java/app/noveltts/engine/edge/EdgeFramesTest.kt)：更新 `EdgeConnectionPolicy` 15 秒空闲阈值与 `EdgeFirstFrame` 复用 3.5 秒 / 新连接 10 秒边界断言。
- **一加 PJX110 真机复测（`1.3.1-beta.11 / code 30`，2026-12-22–24）**：
  - 累计覆盖 3 轮长测（12-22–23 87.8 分钟混合听书、12-23 17:31–23:14 1,002 笔 HTTP 转发、12-23 23:55–12-24 01:27 92.1 分钟 876 笔系统 TTS，其中含 39.5 分钟插电熄屏锁屏段 353 笔）：全部请求 `|wall - elapsed|` 最大仅 `48 ms`（系统 TTS 92.1 分钟内最大 `12 ms`、锁屏段最大 `5 ms`），`late-ms` 为 0 次；5 次 3.5 秒复用首帧超时均精准落在 `3,502–3,510 ms` 并换新连恢复；结束后 `dumpsys power` 确认 `NovelTTS:synthesis` 唤醒锁零残留。
  - **尚留观察边界**：12-24 00:45–01:27 系统 TTS 锁屏段期间设备已接入交流电（`plug=ac`），未触发电池供电深 Doze，电池态纯锁屏深睡防挂起可于 `beta.12` 顺手抽测补证。

## Consequences

- **收益**：在途请求与重试静音间隙维持 CPU 唤醒，消除锁屏深睡导致的十秒级级联卡顿；即使在极端系统挂起后唤醒，全链路截止时间与诊断耗时也能基于 `CLOCK_BOOTTIME` 真实结算；Edge 单槽短 TTL 与重试强制新连接消除陈旧连接二次踩坑并缩短半开复用首帧盲等窗口。
- **代价与重访条件**：
  - `PARTIAL_WAKE_LOCK` 仅防止整机 CPU 深睡，无法保证绕过厂商私有 cgroup 进程冻结策略；若后续真机复测在持锁状态下仍观察到进程冻结停声，再针对前台服务类型或电池白名单引导单独评估。
  - [通知与电池管理入口提案](../../proposed/feature/2026-12-30-background-notification-and-battery-settings.md)单独评估系统电池优化引导，保留现有唤醒锁策略。
  - [beta.15 非插电复测](../testing/2026-12-27-beta15-battery-and-idle-audio.md)中 `NovelTTS:synthesis` 单次最长 25.681 秒，累计实际持有约 2 小时。需结合合成与网络等待分段复核。数小时空闲滞留对应另一个锁 `AudioMix`。
  - 单空闲槽（`MAX_IDLE_SOCKETS = 1`）在短时间内并发使用两条不同 Edge 端点或预取高度重叠时可能多支付一次冷建连；若后续日志显示非故障导致的 `mode=new` 比例明显上升，再按端点统计重访槽位数。
  - 复用首帧 3.5 秒上限在极慢移动网络下可能误伤本可于 3.5–5 秒返回首帧的健康复用连接；若后续实机出现较多重试后仍慢于 3.5 秒的误判超时，再回调该阈值。
