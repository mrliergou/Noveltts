# Agent Note: 系统 TTS 前台服务保温生命周期

Status: implemented

## Problem

系统 TTS 的每一句请求都会在 [NovelTtsService](../../../../app/src/main/java/app/noveltts/service/NovelTtsService.kt) 中打开一个 `PlaybackSession` lease，并在请求结束时关闭；旧实现在 open 和 close 时都会调用 `startForegroundService`，[PlaybackForegroundService](../../../../app/src/main/java/app/noveltts/service/PlaybackForegroundService.kt) 再在无活动会话时立即停止自己。结果是连续听书被拆成大量 FGS 启停和通知中断。

2026-12-26 跨夜取证中，`23:30:09–02:46:57` 的 3 小时 16 分内出现 1,525 次 `PlaybackForegroundService` start/stop、1,525 次 `playback` 通知中断，以及 33 次超过 5 秒的 FGS stop→start 空窗（最长 16 秒）。没有证据表明这是 Doze、权限或系统杀进程导致；该问题与系统 TTS 路径的逐句生命周期直接相关，并可能放大首句延迟、停声抖动和通知噪音。

## Decision

[PlaybackSession](../../../../app/src/main/java/app/noveltts/service/PlaybackSession.kt) 引入纯 Kotlin 的 `PlaybackServiceLifecycle` 状态机与 `PlaybackWarmSnapshotStore`，[PlaybackForegroundService](../../../../app/src/main/java/app/noveltts/service/PlaybackForegroundService.kt) 与 [NovelTtsService](../../../../app/src/main/java/app/noveltts/service/NovelTtsService.kt) 按该状态执行前台服务保温：

- 只在服务尚未连接、尚未请求或旧实例停止期间需要重启时调用 `startForegroundService`；服务已处于保温态时，新 lease 只更新会话快照和通知，不重复启动。
- 最后一个 `SYSTEM_TTS` lease 关闭后，服务保持前台最多 30 秒；新 lease 在窗口内到来时取消待停止并复用当前服务。窗口到期执行 `stopForeground(STOP_FOREGROUND_REMOVE)`、`stopSelf` 并释放 WakeLock/WiFiLock。
- 保温只针对 `SYSTEM_TTS` 来源；应用内朗读、试听、平台 `onStop`、通知停止和服务销毁保持立即停止语义。保温期间保留最后一条系统 TTS 的 `warmSnapshot`，通知内容、锁屏隐私、`setOnlyAlertOnce(true)`、停止/角色规则操作与 `keepAwake`/网络锁语义保持不变。
- 极短首请求仍先完成前台提升；旧服务在 `stopping` 期间遇到新请求时用 `restartPending` 保留待重启状态，旧实例销毁不会清除新实例的保温截止时间和 `warmSnapshot`。

## Alternatives considered

### 维持每句 start/stop

最强理由是生命周期最简单，阅读停止后通知立即消失，不会出现保温窗口内的残留通知。未采纳原因是实测 3 小时 16 分产生 1,525 次 FGS 启停和通知中断，调度空窗最长 16 秒；这与系统 TTS 连续听书的实际生命周期不匹配，且会放大通知和耗电噪音。

### 让前台服务一直存活到 NovelTtsService.onStop/onDestroy

最强理由是最彻底地消除句间启停，通知也能持续显示当前朗读状态。未采纳原因是外部阅读器不保证在章节结束或停止朗读时及时调用 `TextToSpeech.stop()`；服务可能无限期持有通知和锁，破坏现有“停止后释放资源”的契约。

### 系统 TTS 完全不起前台服务

最强理由是彻底消除 1,525 次通知中断和 FGS 开销。未采纳原因是系统 TTS 在后台被阅读器调用时需要前台保活和可停止通知，且现有通知承担「角色规则」与「停止」操作；直接移除会回归已有的后台可靠性和交互契约。

## Verification

- [PlaybackSessionLifecycleTest](../../../../app/src/test/java/app/noveltts/service/PlaybackSessionLifecycleTest.kt) 覆盖首次启动去重、30 秒保温窗口内复用、新 lease 取消待停止、到期停止与锁释放、仅 `SYSTEM_TTS` 保温、非系统来源立即停止、极短请求前台提升、停止过渡期间重启、启动失败重试、显式停止，以及旧服务销毁后保留待重启保温期限和 `warmSnapshot` 的竞态。
- 定向 JVM 测试通过；全量 `.\gradlew.bat --console=plain :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` 通过（70 套件 / 551 项，550 通过、1 项显式跳过、0 失败、0 错误）。
- 独立审查发现并确认修复了“旧服务销毁与极短系统请求保温窗口重叠”的 Medium 竞态；复核通过。

## Consequences

- **收益**：连续系统 TTS 请求预期从每句 start/stop 收敛为每个连续会话一次前台服务启动；窗口内不再因 open/close 重复触发 FGS 启动与通知中断，同时保留 30 秒覆盖句间空窗的保活。
- **代价与边界**：最后一个系统 TTS 句子结束后，通知和已持有的 WakeLock/WiFiLock 可能最多多保留约 30 秒；如果真机体验要求更短，可在仍覆盖 16 秒最大句间空窗的前提下收紧窗口。
- [beta.15 非插电复测](../testing/2026-12-27-beta15-battery-and-idle-audio.md)覆盖约 90 分钟含 BGM 的系统朗读，749 笔请求仅一组播放服务启停。显式停止后系统音频锁退出，30 秒无新请求自然到期仍待单独复验。
