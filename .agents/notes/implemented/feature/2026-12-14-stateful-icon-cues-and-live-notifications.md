# Agent Note: 状态可感知图标反馈与三入口动态通知

Status: implemented

## Problem

在完成主界面层级收敛后，实体机日常使用暴露出两类「状态不可见 / 反馈生硬」的体验缺口：

1. **图标状态难以一眼分辨**：
   - [NovelTtsScreen.kt](../../../../app/src/main/java/app/noveltts/ui/NovelTtsScreen.kt) 顶栏「氛围与音效」按钮关闭时使用高对比 `Ink`、开启时仅切为 `primary` 加单点，且将 `bgmEnabled || chapterSfxEnabled` 混为一态，无法区分「全关 / 仅切章音效 / 仅背景音乐 / 全开」，也无法识别「已开 BGM 但歌单为空、缺权限或报错」的空开异常。
   - 顶栏「主题」按钮仅以纯色圆点表示，无法反映当前昼夜模式（浅色 / 深色 / 跟随系统 / 纯黑 OLED）。
   - [WorkbenchPage.kt](../../../../app/src/main/java/app/noveltts/ui/workbench/WorkbenchPage.kt) 朗读进行中时，顶部「旁白｜默认对话」双栏无实时发声反馈；[PreviewRow.kt](../../../../app/src/main/java/app/noveltts/ui/workbench/PreviewRow.kt) 未区分整篇朗读当前段与暂停停留段；「语速与全局调节」折叠箭头硬切无过渡，且误拉至 `静音 0%` 或开启分来源语速微调时折叠态不易察觉。
   - [SettingsSections.kt](../../../../app/src/main/java/app/noveltts/ui/settings/SettingsSections.kt) 设置首页全部前导图标统一为灰色，与顶栏活跃状态语义脱节。
2. **三入口前台服务通知生硬且缺乏实用信息**：
   - [PlaybackForegroundService.kt](../../../../app/src/main/java/app/noveltts/service/PlaybackForegroundService.kt) 始终显示写死的「正在朗读 / 点击返回工作台，或在此停止朗读」，未将 [PlaybackAudioPolicy.kt](../../../../app/src/main/java/app/noveltts/audio/PlaybackAudioPolicy.kt) 既有的原生 `MediaSession` 绑定到 `Notification.MediaStyle` 与 `MediaMetadata`，通知栏既看不到当前角色、音色与正在合成的句子，也缺少应用内朗读的暂停/继续/切段控制。
   - [ForwardForegroundService.kt](../../../../app/src/main/java/app/noveltts/service/ForwardForegroundService.kt) 仅在启动时固定写出「监听 host:port」，外部阅读器高频请求合成时通知毫无变化。
   - 两处服务均沿用系统古老的 `android.R.drawable.ic_media_play` 作为状态栏小图标，与品牌单色「气泡 + 声波」视觉语言割裂。

## Decision

在不引入第三方依赖、不增加多余设置开关、保持底部 4 Tab 零微点纯净的前提下，建立统一的 **四态图标视觉语法** 与 **三入口动态通知契约**：

### 1. 全应用四态图标语义与微反馈（[StatefulIcons.kt](../../../../app/src/main/java/app/noveltts/ui/common/StatefulIcons.kt)、[SurfacePrimitives.kt](../../../../app/src/main/java/app/noveltts/ui/common/SurfacePrimitives.kt)）

统一视觉语义：**安静灰（`Muted`，关闭或静态）｜ 主题亮（`primary`，开启或活跃）｜ 微型角标 / 柔和底晕（复合状态）｜ 暖橙（`Accent`，静音 / 缺权限 / 故障预警）**。所有颜色与角度过渡遵循 `LocalVisualPreferences.current.reducedMotion`，不添加常驻循环闪烁动画。

- **顶栏 & 设置首页共用「氛围与音效」4 态 + 异常态图标（`AmbienceIndicator` / `AmbienceStatusGlyph`）**：
  - 全关：灰色音符（`Muted`）；
  - 仅切章音效开：主题色亮音符（`primary`）；
  - 仅背景音乐开：主题色亮音符 + 右上微型「双声波」角标（`primary`）；
  - 切章 + 背景音乐全开：亮音符 + 右上微型角标 + 柔和圆形底晕（`primaryContainer`）；
  - BGM 已开但空歌单 / 缺文件权限 / 播放报错：右上角标转暖橙感叹标识（`Accent`）；
  - 单击继续直达 L2「氛围与音效」页，TalkBack 精确朗读组合状态。
- **顶栏「主题」昼夜图标（`ThemeModeGlyph`）**：[NovelTtsScreen.kt](../../../../app/src/main/java/app/noveltts/ui/NovelTtsScreen.kt) 将原纯色圆点替换为当前主题色（`primary`）绘制的 15 dp 线性图形——浅色太阳、深色弯月（开启纯黑 OLED 时加细外环）、跟随系统半圆对比，保留配色预览同时直观表达明暗模式。
- **朗读页微联动（[WorkbenchPage.kt](../../../../app/src/main/java/app/noveltts/ui/workbench/WorkbenchPage.kt)、[RoleCard.kt](../../../../app/src/main/java/app/noveltts/ui/workbench/RoleCard.kt)、[PreviewRow.kt](../../../../app/src/main/java/app/noveltts/ui/workbench/PreviewRow.kt)）**：
  - 整篇朗读期间，当前声部入口使用主题浅底、反色图标和右上角圆点，并为读屏提供「正在朗读」状态。暂停和试听时取消高亮。声部随段落类型切换，具体人物及实际声音仍以段落信息为准。
  - `PreviewRow` 区分单段试听中、整篇朗读当前段（主题色 3 dp 竖线 + 轻底晕）与暂停停留当前段（柔和灰竖线 + 极轻底晕），并平滑色值过渡；
  - 「语速与全局调节」折叠箭头改用 `graphicsLayer { rotationZ }` 弹簧旋转；合成音量 `0%` 时摘要以暖橙强调 `静音 0%`，分来源语速非 `1.00×` 时补 `· 分源`。
- **设置首页前导图标对齐（[SettingsSections.kt](../../../../app/src/main/java/app/noveltts/ui/settings/SettingsSections.kt)）**：`InsetListRow` 扩展可选 `leadingContent` 槽位；「氛围与音效」复用 `AmbienceStatusGlyph`、「阅读器与 HTTP 转发」按未启（灰）/ 运行中（主题亮+微点）/ 异常（暖橙）着色、「关于与更新」有新版本时亮主题色微点；其余静态配置入口保持安静灰。
- **底部 4 Tab 保持绝对纯净**：不放置任何未读点或状态点，避免制造未读红点焦虑。

### 2. 三入口动态通知焕新与锁屏隐私守护（[NotificationFormatter.kt](../../../../app/src/main/java/app/noveltts/service/NotificationFormatter.kt)、[PlaybackSession.kt](../../../../app/src/main/java/app/noveltts/service/PlaybackSession.kt)、[PlaybackForegroundService.kt](../../../../app/src/main/java/app/noveltts/service/PlaybackForegroundService.kt)、[ForwardForegroundService.kt](../../../../app/src/main/java/app/noveltts/service/ForwardForegroundService.kt)）

- **专属品牌单色状态栏小图标**：在 `app/src/main/res/drawable/` 新增 `ic_notif_speech.xml`（精简「气泡 + 三柱声波」）、`ic_notif_forward.xml`（双侧声波信号节点）及 `ic_notif_{prev,next,pause,play,stop}.xml` 媒体动作矢量图标，取代系统 `android.R.drawable.ic_media_play`。
- **应用内朗读（原生 `MediaStyle` 媒体卡片）**：[PlaybackAudioPolicy.kt](../../../../app/src/main/java/app/noveltts/audio/PlaybackAudioPolicy.kt) 暴露既有 `MediaSession.Token` 并新增 `updateMetadata`（仅写入角色·音色与规则/段数进度，绝不写入小说正文）；[AppPlaybackController.kt](../../../../app/src/main/java/app/noveltts/ui/AppPlaybackController.kt) 在启动、选声、切段与待合成时更新 `PlaybackSession.Lease`，由 `PlaybackForegroundService` 以 `Notification.MediaStyle` 呈现当前台词并提供「上一段 / 暂停或继续 / 下一段 / 停止」。
- **系统 TTS 朗读（跟句卡片 + 一键纠错）**：[NovelTtsService.kt](../../../../app/src/main/java/app/noveltts/service/NovelTtsService.kt) 通过 `MultiSegmentSynthesizer` 的 `onProgress` / `onPlayback.onVoiceSelected` 持续上报说话人、音色、句子与临时回落；绝不使用 `MediaStyle`、绝不触碰外部阅读器音频焦点，采用 `Notification.BigTextStyle` 并提供「角色规则」（经 `MainActivity` `open=books` 直达当前配音规则页）与「停止」。
- **HTTP 语音转发**。[ForwardServer.kt](../../../../app/src/main/java/app/noveltts/forward/ForwardServer.kt) 追踪角色、音色、台词与最近活跃时间。通知显示合成状态、并发与排队数，没有合成或排队任务时显示「HTTP 转发 · 待机」和一行监听信息。最近 120 秒内有角色或音色时在地址旁标明「上次」，过期后只显示监听地址。无地址和近期标签时显示「等待新请求」。缓存播放和普通待机都可能没有请求，常驻通知不推测播放状态。[游戏中停声](../testing/2026-12-29-i025-existing-logs-and-exit-audit.md#游戏前台播放缓存后停声与监听队列积压)的恢复方法保留在 [HTTP 使用说明](../../../../docs/HTTP_API.md)。默认提供「角色规则」与「停止转发」。[独立播放](2026-12-15-independent-background-music.md)期间共享通知，折叠显示音乐状态和曲名，展开补充一行转发信息。提供音乐暂停、继续与结束操作，转发运行时保留停止转发。
- **节流防抖与锁屏隐私**：应用内与系统 TTS 通知采用 `NotificationThrottle(380 ms)`，HTTP 转发通知收敛至 `NotificationThrottle(1_500 ms)` 并在灭屏期间抑制非关键的纯台词滚动刷新、亮屏时立即补刷（详见[热路径配置与缓存降耗及转发服务事件驱动改造](../architecture/2026-12-25-hotpath-io-cache-and-forward-power-optimization.md)）；两处服务均在已启动的前台服务上通过 `NotificationManager.notify` + `setOnlyAlertOnce(true)` 合并刷新，并对展示文本做空白规整与长度截断（折叠 `48` 字 / 展开 `140` 字）；所有通知统一采用 `Notification.VISIBILITY_PRIVATE` + 不含正文台词的 `publicVersion`，不新增冗余设置开关。

## 历史决策审计与关联

- **扩展并互链**：[Apple 风格视觉语言、页面层级与交互重构](2026-12-12-apple-style-ui-ia-and-interaction-redesign.md) — 细化其顶栏按钮、设置索引图标与减弱动效下的微交互表现。
- **扩展并互链**：[真机交互精简、开放式模型选择与识别入口收敛](2026-12-13-ui-ergonomics-and-open-model-selection.md) — 在常驻「旁白｜默认对话」双栏上补充播放态轻量联动，并保持零新增抽屉。
- **保持不变量**：[页面操作与播放归属](../architecture/2026-12-05-page-operations-and-playback-ownership.md) — `PlaybackAudioPolicy` 仍只归应用内朗读独占，系统 TTS 与 HTTP 转发绝不申请音频焦点或激活 `MediaSession`；`PlaybackSession` 仍按 lease 引用计数安全释放，停止与播控动作按 `sessionId` 严格隔离。
- **转发控制**：[HTTP 转发即时启停与「阅读」导入](2026-12-14-http-forward-toggle-and-reader-import.md)维护开关、参数与导入行为，通知栏和设置入口共用实际运行状态。
- [通知与电池管理入口提案](../../proposed/feature/2026-12-30-background-notification-and-battery-settings.md)讨论授权后如何继续管理通知类别，不改变通知内容与播控归属。

## Alternatives considered

- **在底部 4 Tab 导航栏增加状态微点（角色新发现 / HTTP 转发运行中 / 语音包故障）**：底栏圆点在移动端强烈暗示「未读通知待点击」，会诱导用户反复切换核查并破坏阅读平静感，评审后明确排除，底栏保持零微点。
- **点击顶栏音乐图标改为弹出氛围快控抽屉**：与此前「避免抽屉堆砌」的设计共识冲突，且 L2「氛围与音效」页已将切章音效置顶，单击直达更利落，故不采纳。
- **系统 TTS 通知也使用 `MediaStyle`**：会抢占外部阅读器自身的锁屏媒体卡片与耳机键控，破坏阅读器交互契约，故严格限定仅应用内朗读使用 `MediaStyle`。
- **锁屏公开显示小说正文或新增「锁屏隐藏通知台词」开关**：日常听书无需在锁屏看台词，默认 `VISIBILITY_PRIVATE` + 简洁 `publicVersion` 即可兼顾隐私与清爽，无需再堆低频开关，故不采纳。
- **无新请求时显示「正在播放缓存音频」**：能直接解释用户听见声音却看不到转发活动的困惑，但当前 HTTP 接口没有阅读器播放回报，停止、其他音源和播放已获取音频均可能没有新请求，每次空闲都展开缓存说明和故障处理步骤也会挤占通知栏。待机只显示转发状态。本应用缓存来源复用[已有诊断记录](2026-12-12-diagnostics-log-verbosity-tiers.md)展示。

## Verification

- [StatefulIconsTest.kt](../../../../app/src/test/java/app/noveltts/ui/common/StatefulIconsTest.kt) 覆盖 `AmbienceIndicator.resolve` 全部四态 + 空歌单/缺权限/报错异常态及 TalkBack 播报，以及 `resolveForwardIconState` 三态映射。
- [NotificationFormatterTest.kt](../../../../app/src/test/java/app/noveltts/service/NotificationFormatterTest.kt) 覆盖文本空白规整与截断、三入口文案与展开信息、`publicVersion` 零正文隐私断言、HTTP 转发 `120 s` 静置回落、初始和普通待机无展开长文、独立音乐共享通知及 `NotificationThrottle` 节流合并行为。
- 2026-12-14 执行 `.\gradlew.bat --console=plain :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleDebug` 通过：**63 套件 / 453 项 JVM 单测（452 通过、1 项显式本机替换评估跳过、0 失败、0 错误）**；构建 `1.3.1-beta.2 / code 21` Debug APK（`67,258,077` 字节，SHA-256 `7f2eb82a2bcfc6b616cbbb3c483acc0614e5e53ac2ce533d9a4eb030c290a4b2`）。真机状态栏图标、一加 `MediaStyle` 锁屏卡片与实际跟句手感待用户授权安装后核验。

## Consequences

- **收益**：用户无需翻页即可从顶栏与设置首页分辨切章音效/背景音乐四态及空开异常、当前昼夜主题与 HTTP 转发运行状态；朗读中声部与当前段落状态一目了然且底栏无红点打扰；应用内朗读获得原生媒体播控卡片，系统 TTS 与 HTTP 转发通知不再死板，可直接看到正在合成的角色与句子并一键跳转修改角色规则。
- **代价与边界**：外部阅读器连续极短句合成受 `380 ms` 节流保护，通知展示会以最后一条为准平滑跳帧而非逐毫秒闪动；应用内朗读暂停时沿用原 `AppPlaybackController` 释放前台服务与唤醒锁的省电策略，不维持常驻后台服务。
- **待评估体验反馈**：用户报告「转发开启 + 阅读本机听书」时出现双通知，复现与通知归属尚待核实。通知整合方案尚未决定，后续评估须保留实际服务状态、各自停止操作及阅读器播控边界。
