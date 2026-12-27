# Agent Note: beta.14 问题诊断日志覆盖审计

Status: implemented

## Problem

2026-12-25 为排查“第一次点击开始阅读没反应、取消重试才正常”，在 HTTP 转发异常日志中补充了请求 ID、处理阶段和 `Broken pipe` 关联。该改动解决了“错误发生在哪一阶段”的一部分问题；随后新增的 Edge 首批 PCM 后流停顿续传和系统 TTS 前台服务保温生命周期还需要直接观测，以区分阅读器问题与 NovelTTS 问题。

## Decision

以 NovelTTS 诊断 JSONL 作为请求级主证据，以系统 `usagestats`/logcat 作为进程与通知行为交叉证据。按 [Edge 续传、FGS 保温与 HTTP 转发观测点](../bug-fix/2026-12-26-edge-resume-fgs-and-forwarding-observability.md) 补齐审计发现的关键事件缺口；只记录低频状态迁移，不按句或按通知刷日志。该批观测已在 `297108e` 提交，并随 beta.15 交付，以下矩阵保留补齐前的证据边界。

## Evidence

### 审计时的日志覆盖范围

- 2026-12-25 修改了 [TtsHttpHandler.kt](../../../../app/src/main/java/app/noveltts/forward/TtsHttpHandler.kt)、[ForwardProtocolTest.kt](../../../../app/src/test/java/app/noveltts/forward/ForwardProtocolTest.kt) 和[播放诊断时间线笔记](../bug-fix/2026-12-17-playback-diagnostic-timeline.md)：HTTP 异常改为带请求 ID 的关键事件，并记录 `read-request`、`parse-tts-request`、`synthesize`、`write-audio-response` 阶段；测试覆盖 `stage=write-audio-response error=IOException · Broken pipe`。
- `beta.14` 安装包早于这批改动，跨夜日志缺少 `stage=` 字段，无法用它核对请求在哪个阶段断开。后续 beta.15 已具备阶段与写回计数，实测范围见[逐笔复盘](2026-12-27-beta15-http-504-and-reader-replay.md)。
- 既有日志体系提交：`d6c77d0`（日志分级）、`37cc6c3`（按容量保留、分页、关键事件直通）、`3bcb909`（播放诊断时间线、Edge 连接序号、系统首音区分）。
- 相关既有决策：[三档日志分级](../feature/2026-12-12-diagnostics-log-verbosity-tiers.md)、[按容量保留与历史](../feature/2026-12-17-diagnostics-byte-budget-and-history.md)、[播放诊断时间线](../bug-fix/2026-12-17-playback-diagnostic-timeline.md)。

### 补齐关键事件前的覆盖情况

| 当前问题 | 已有证据 | 缺口 |
| --- | --- | --- |
| Edge 首批 PCM 后流停顿 | `first-pcm`、`pcm-progress gap-ms/tail-ms`、`edge-stream-stall`、连接序号、重试/失败日志 | 新续传路径没有 `edge-resume-*` 关键事件，无法确认跳过字节、续传成功或失败、缓存是否跳过 |
| 系统 TTS 1,525 次 FGS start/stop | 系统请求、首次交付、首次正文语音；系统侧 `usagestats` 可见 FGS 周期 | `PlaybackSession`/`PlaybackForegroundService` 没有 start/warm/reuse/expire/stop/lock 生命周期日志 |
| Broken pipe / 阅读器还是 NovelTTS | 请求 ID、HTTP 阶段、`client_disconnected` 终止记录、异常类型 | 阶段目前是 `TtsHttpHandler` 局部变量，watcher 线程取消时无法带阶段；写回失败没有已写字节数；阅读器点击、取消和播放状态不在本进程内 |
| 第一次点击没反应 | 服务端请求开始/合成/写出/失败记录 | 监听启动目前是 `INFO` 不是 `key`，没有停止监听日志；若阅读器根本没连接，无法仅凭请求日志判断是端口未就绪还是阅读器未发起 |
| 弱网连接重置 | Edge `open/preSend/upgrade`、连接关闭原因、首帧超时 | 仍无法区分 DNS、TCP、TLS、代理或上游哪一跳重置 |
| 通知与耗电复测 | 系统侧通知中断/`batterystats` 可见，系统 TTS 首音可见 | 缺少应用侧 FGS/通知生命周期计数，无法独立验证保温窗口的实际降幅 |

### 日志机制边界

- `DiagnosticsLog.key()` 使用 `INFO`，只在 `VERBOSE` 详细模式采集；`BASIC` 只保留 `WARN/ERROR`。下一轮复测必须使用 `VERBOSE + 32 MiB`，否则新增关键事件不会落盘。
- 本次跨夜取证 133,474 行日志中出现 648 条限流记录，约 4,135 条 INFO/DEBUG 未写入；关键事件可绕过普通每秒 20 条限额，但普通重试细节仍可能缺失。
- 日志必须继续遵守脱敏规则：不写朗读原文、完整路径、端点或凭据；只写长度、前缀哈希、请求 ID、阶段、计数和耗时。

## Alternatives considered

### 继续只依赖系统 `usagestats` 判断 FGS 问题

最强理由是系统侧确实记录了 1,525 次 start/stop 和通知中断，不需要改应用日志。未采纳原因是系统事件保留窗口有限，且没有应用侧 source、warm deadline、restartPending 和锁释放原因，无法验证新保温逻辑是否按设计生效。

### 为每个 lease、每句或每次通知都记录日志

最强理由是数据最完整，任何一次启动/通知都能逐条还原。未采纳原因是会把 1,525 次问题放大成 1,525 条日志噪音，增加热路径 I/O 和限流压力；只记录状态迁移和低频失败即可还原生命周期。

### 把 `key` 事件也纳入默认 BASIC 模式

最强理由是普通用户无需切详细模式也能保留关键现场。未采纳原因是默认 BASIC 的产品约束是低开销、仅告警；新增大量状态事件会改变默认磁盘占用。测试时显式使用 `VERBOSE + 32 MiB`，保持现有产品边界。

### 现在就加入 OkHttp DNS/TCP/TLS EventListener

最强理由是能进一步回答“哪一跳重置连接”。未采纳原因是当前 5 次 Edge 流停顿和 FGS 生命周期问题并不依赖 DNS/TCP/TLS 细分，先补低风险、直接覆盖当前问题的关键事件；弱网细分留待后续真实样本仍无法归因时再引入。

## Consequences

- 已补齐 Edge 续传、FGS 保温生命周期、HTTP 监听启停、阶段上下文和写回字节数观测点；beta.15 未触发续传与保温自然到期，不能把日志可观测等同于行为已验收。
- 复测时必须使用 `VERBOSE + 32 MiB`，并在日志导出中保留原始阶段名、请求 ID 和关键事件。
- 仍不能从 NovelTTS 单侧证明阅读器点击/取消/实际播放状态；若新日志仍不足以区分，需要同步采集阅读器侧日志或系统音频焦点事件。
