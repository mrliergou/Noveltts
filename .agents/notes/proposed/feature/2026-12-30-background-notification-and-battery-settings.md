# Agent Note: 从朗读和 HTTP 转发设置直达系统通知与电池管理

Status: proposed

## Problem

用户已允许通知，想减少转发通知的打扰，或在锁屏停声后检查后台耗电限制，却只能看到「后台通知已开启」。用户需要自己在手机设置里找回 NovelTTS，也很难判断应该调整通知、耗电策略还是应用内的保活开关。

[现有权限组件](../../../../app/src/main/java/app/noveltts/ui/common/BackgroundNotifications.kt)在 Android 13 及以上仅于未授权时提供系统通知设置入口。授权后只显示文字，Android 8 至 12L 整组隐藏。[转发设置](../../../../app/src/main/java/app/noveltts/ui/settings/SettingsPlaybackSections.kt)在开启静音保活后提示允许后台运行，但没有电池设置入口。即使已获通知权限，用户也可能单独关闭了某个通知类别。

## Proposal

建议纳入 1.3.2 的阅读器联动体验评审。沿用「设置 → 朗读与分段」和「设置 → 阅读器与 HTTP 转发」两处现有位置，共用一组「通知与后台运行」。两行始终可点，以箭头表示前往系统设置。用户可以在系统里开启、关闭或调整，返回后就地看到结果。无需新增设置首页层级。

| 入口 | 用户看到的内容 | 点按后 |
| --- | --- | --- |
| 后台通知 | 显示「应用通知已允许」「应用通知未允许」或「去系统查看」。已知某个类别关闭时点名该类别 | 打开本机的 NovelTTS 通知设置，用户可分别管理「朗读状态」和「HTTP 转发与背景音乐」 |
| 电池管理 | 显示「已豁免系统电池优化」「未豁免系统电池优化」或「去系统查看」。提示「在列表中找到 NovelTTS」 | 打开系统电池优化列表。若手机另设后台耗电管理，可通过同组的「应用详情」文字链接查找「电池」或「耗电管理」 |

电池说明保持简短，建议用「后台朗读中断时可检查此项。放宽限制可能增加耗电，游戏模式仍可能暂停应用。」不将未豁免标红，也不要求所有用户都放宽限制。两行只展示 NovelTTS 的状态。用户在手机的耗电管理页改了「允许后台活动」后，系统电池优化豁免状态可能仍保持原值。

### 状态从哪里读取

- 覆盖项目最低版本 Android 8（API 26）。用 [areNotificationsEnabled](https://developer.android.com/reference/android/app/NotificationManager#areNotificationsEnabled()) 读取应用通知总状态。Android 13 及以上同时检查 `POST_NOTIFICATIONS`。保留[首次使用后台功能时的一次请求](../../../../app/src/main/java/app/noveltts/ui/NovelTtsScreen.kt)和手动「允许通知」。打开设置页、拒绝后返回、查看电池管理均不额外请求权限。系统不再弹窗时仍能点通知行。
- 总开关允许时，检查已存在的[朗读渠道](../../../../app/src/main/java/app/noveltts/service/PlaybackForegroundService.kt) `playback` 和[转发与音乐渠道](../../../../app/src/main/java/app/noveltts/service/ForwardForegroundService.kt) `forward`。仅将 `IMPORTANCE_NONE` 标为该类别关闭，两个都关闭时分别说明。尚未创建的渠道不判为关闭，不为展示状态提前创建渠道。应用级授权不能保证每条通知可见，尤其要考虑[媒体会话通知的例外](https://developer.android.com/develop/ui/compose/notifications/notification-permission#exemptions)。
- [isIgnoringBatteryOptimizations](https://developer.android.com/reference/android/os/PowerManager#isIgnoringBatteryOptimizations(java.lang.String)) 只反映系统电池优化豁免。厂商的后台活动、自启动、任务锁定和游戏策略仍需用户在本机核对。读不到状态时保留入口并显示「去系统查看」。
- 首次进入、权限回调与 `ON_RESUME` 时重新读取。用户取消或未修改时保留真实状态。两处页面不分别保存副本，不新增偏好、备份字段、权限或轮询。

### 各机型的跳转与回退

1. 通知行使用 [ACTION_APP_NOTIFICATION_SETTINGS](https://developer.android.com/reference/android/provider/Settings#ACTION_APP_NOTIFICATION_SETTINGS) 和 `EXTRA_APP_PACKAGE`。即使某个类别被关闭，仍允许在同一页查看总开关和其他[通知类别](https://developer.android.com/develop/ui/compose/notifications/channels)。
2. 电池行使用 [ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS](https://developer.android.com/reference/android/provider/Settings#ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)。此入口打开列表，不接受指定应用的参数。保留独立的应用详情入口，覆盖列表能打开却找不到目标选项的机型。不申请 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`。
3. 系统找不到目标页面或拒绝启动时，回退到 [ACTION_APPLICATION_DETAILS_SETTINGS](https://developer.android.com/reference/android/provider/Settings#ACTION_APPLICATION_DETAILS_SETTINGS)，传入本应用的 `package:` URI。详情也打不开时，留在原页提示「长按 NovelTTS 图标，打开应用信息，查看通知或耗电管理」。用户正常返回不触发下一次跳转。

### 与已有决策的关系

检索 proposed、implemented 和 rejected 中的后台通知、通知渠道、电池优化、系统设置与保活记录。以下三篇部分重叠，保留原决定并互链。

- [三入口动态通知](../../implemented/feature/2026-12-14-stateful-icon-cues-and-live-notifications.md)负责通知内容与播控。此处只引导管理系统通知，双通知归属和待机收起另行评估。
- [锁屏防挂起](../../implemented/bug-fix/2026-12-19-lockscreen-suspend-wakelock-and-edge-pool.md)提出电池白名单引导的重访条件。保留请求级唤醒锁和「锁屏持续朗读」原义。
- [HTTP 转发防冻结](../../implemented/bug-fix/2026-12-20-forward-freeze-protection-and-edge-stall-recovery.md)记录了电池白名单生效后仍发生冻结的样本。保留静音通道开关、五分钟窗口和背景音乐让位。此提案不作为 I-025 或 I-026 的修复依据。

其余命中涉及设置导航、主题与日志入口、转发启停、独立音乐、通知刷新、构建裁剪、跨夜取证和阅读器播放操作，均不决定系统权限入口。没有需要取代、归档或否决的笔记。

## Alternatives considered

- **应用内开关**最省一次跳转。但用户可随时在系统里修改权限和渠道，应用无法直接替用户切换所有选项。拨动后仍需跳转或确认，会让人误以为已生效。只有应用能立即执行的「锁屏持续朗读」和「防后台冻结保活」等功能继续使用开关。
- **按品牌直达私有耗电页**在适配准确时步骤最少。厂商可能按系统版本更换页面或限制调用。首版使用公开入口，若某机型实测两条路径都无法找到对应选项，再补该版本验证过的文字指引。
- **只在未授权时展示按钮**能节省空间，但用户授权后仍需要降低打扰、检查单个渠道或撤销授权。一直保留入口才覆盖这些操作。

## Acceptance criteria

- Android 8 至 12L 的两处页面均有入口，无运行时通知弹窗。Android 13 及以上覆盖首次授权、拒绝、再次进入、系统撤销与重新允许。单独关闭转发渠道时能识别，未使用过的朗读渠道无误报。
- 在一加和小米上分别记录通知页、电池列表及应用详情实际落点。核对修改后返回、直接取消、页面不存在和启动被拒。两页状态一致，无循环跳转、崩溃或错误的成功提示。用大字和 TalkBack 验证能辨认状态及跳转动作。
- 朗读或转发运行时访问设置，应用不主动停止、重启服务或改写保活选项。不因拒绝通知或未获电池优化豁免而阻止朗读、系统 TTS 或 HTTP 转发。

## Risks

管理通知可能让用户在通知栏找不到停止按钮，需保留应用内停止入口。切入系统设置也可能改变游戏前台状态，返回后恢复出声不能用来证明电池设置生效。跳转可达性和实际后台稳定性分开验收。
