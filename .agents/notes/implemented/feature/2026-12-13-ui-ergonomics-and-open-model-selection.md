# Agent Note: 真机交互精简、开放式模型选择与识别入口收敛

Status: implemented

选声与声音池的标题吸顶及滚动定位另见[语音包分组与可用性](2026-12-15-voice-pack-grouping-and-availability.md)。

## Problem

在实体机体验最新界面层级、在线模型发现与可编辑说话人词表后，暴露出五处影响开箱易用性与多厂商长期扩展性的问题：

1. **选声与声音池仍呈「大胶囊」堆叠**：[VoicePickerSheet.kt](../../../../app/src/main/java/app/noveltts/ui/common/VoicePickerSheet.kt) 的独立圆角卡片每行重复展示宽体「试听」按钮、双徽标与费用说明，[VoicePoolPage.kt](../../../../app/src/main/java/app/noveltts/ui/books/VoicePoolPage.kt) 还在卡片外重复绘制第二遍 `VoiceCostSummary`；[VoiceFilterControls.kt](../../../../app/src/main/java/app/noveltts/ui/common/VoiceFilterControls.kt) 的来源选择沿用居中 `AlertDialog`。
2. **基于名称的模型硬拦截锁死未来型号与新厂商**：[在线服务模型发现](2026-12-13-online-service-settings-and-model-discovery.md) 在校验与运行期对特定命名做硬拦截，未来官方新命名模型、代理别名及 Google TTS 等新提供商均易被误锁。
3. **配音规则页低频全局项挤占首屏且残留 92% 大抽屉**：[BookRolesPage.kt](../../../../app/src/main/java/app/noveltts/ui/books/BookRolesPage.kt) 平铺「性别提示规则」与「说话人识别词表」挤走高频人物花名册，且 [GenderHintRulesSheet.kt](../../../../app/src/main/java/app/noveltts/ui/rules/GenderHintRulesSheet.kt) 仍以 92% 底部抽屉呈现。
4. **朗读首页将核心声部收进折叠区**：[WorkbenchPage.kt](../../../../app/src/main/java/app/noveltts/ui/workbench/WorkbenchPage.kt) 把「旁白」与「默认对话」藏入默认折叠区，对开箱即用不友好。
5. **氛围与音效顺序与 100% 上限受限**：[SettingsPlaybackSections.kt](../../../../app/src/main/java/app/noveltts/ui/settings/SettingsPlaybackSections.kt) 多曲目歌单把切章音效推至页底，且切章音量上限 `100%` 偏轻。

## Decision

### 1. 选声与声音池紧凑分组（[VoicePickerSheet.kt](../../../../app/src/main/java/app/noveltts/ui/common/VoicePickerSheet.kt)、[VoicePoolPage.kt](../../../../app/src/main/java/app/noveltts/ui/books/VoicePoolPage.kt)、[VoiceFilterControls.kt](../../../../app/src/main/java/app/noveltts/ui/common/VoiceFilterControls.kt)）

- `VoicePickerSheet` 与 `VoicePoolPage` 共用 `VoiceSourceSection` 与 `VoiceSelectRow`。分组首行显示来源，次行显示[命中音色的联网方式和数量](2026-12-01-shared-voice-filters.md)，每组在 `footnote` 集中列出不同费用条件。音色行在性别与语言之前显示联网属性，保留 ≥48 dp 试听按钮与选中勾。
- `VoiceFilterControls` 的指定来源触发条改为轻量 `InsetGroupedSection` / `InsetListRow`，选择弹窗由居中 `AlertDialog` 升级为 `AppModalBottomSheet`。

### 2. 开放式、面向多厂商的模型选择策略（部分取代原硬拦截决定）

- [OnlineService.validate](../../../../app/src/main/java/app/noveltts/data/online/OnlineService.kt) 与 [OnlineEngineAdapter](../../../../app/src/main/java/app/noveltts/engine/online/OnlineEngineAdapter.kt) 取消所有基于模型名称的硬拦截，仅保留 `1–128` 位合法字符语法校验，所有 `/models` 返回条目与自定义手填均可点选与保存。
- 以 `OnlineModelAdvisor`（`ModelTier`: `RECOMMENDED` / `NEUTRAL` / `CAUTION`，按 `provider` 可扩展，覆盖 MiMo 与后续 Google TTS 等命名线索）替代原 `OnlineModelClassifier`，仅用于排序与温和标签提示；`ModelPickerSheet` 顶部提供 **`推荐语音 (N) ｜ 全部模型 (M)`** 分段切换（无推荐或输入搜索时自动覆盖全部模型）。
- 防持续扣费底线完全由协议无关的运行期 `SynthesisError.MODEL_MISMATCH`（HTTP 200 纯文本先记账再立即中止多段续播、零重试、零换 Key）守住。

### 3. 保留高频「忽略池」、拆除性别提示大抽屉并收敛至 L2「高级识别规则」推送页

- [BookRolesPage.kt](../../../../app/src/main/java/app/noveltts/ui/books/BookRolesPage.kt) 的「新人物与配音」仅保留当前规则高频 3 项——**声音池 / 发现候选人物（含自动加入） / 忽略池**，彻底移除首页低频全局行与 `GenderHintRulesSheet` 底部抽屉。
- [GenderHintRulesSheet.kt](../../../../app/src/main/java/app/noveltts/ui/rules/GenderHintRulesSheet.kt) 改造为无抽屉页面内容（`GenderHintRulesPageContent`）及 L2 推送编辑页（`GenderHintRuleEditorPage` / `RoleDetailPage.GENDER_HINT_EDITOR`），与 [SpeakerCuesPage.kt](../../../../app/src/main/java/app/noveltts/ui/books/SpeakerCuesPage.kt) 合并为统一 L2 推送页 **`AdvancedRecognitionPage`（`RoleDetailPage.ADVANCED_RECOGNITION`）**，顶部分段切换 **`说话人词表 ｜ 性别提示`**，单顶栏统一返回与未保存草稿确认。
- 两处零占地入口直达：配音规则顶部既有 **`⋯` 菜单**（「高级识别规则（词表 / 性别）」）及 **设置 → 朗读行为**（[SettingsPlaybackSections.kt](../../../../app/src/main/java/app/noveltts/ui/settings/SettingsPlaybackSections.kt)）。

### 4. 朗读首页常驻「旁白｜默认对话」双栏直达（[WorkbenchPage.kt](../../../../app/src/main/java/app/noveltts/ui/workbench/WorkbenchPage.kt)）

- 顶部优先显示「旁白」与「默认对话」。[WorkbenchRoles 与 RoleCard](../../../../app/src/main/java/app/noveltts/ui/workbench/RoleCard.kt) 将两个声部分成独立的 16 dp 圆角入口，间距 12 dp。音色名用 20 sp，下一行依次显示异常状态、联网方式和来源。点击仍进入对应的 [RoleConfigSheet](../../../../app/src/main/java/app/noveltts/ui/workbench/RoleConfigSheet.kt)，保留原先的选声、试听、保存及放弃草稿流程。
- 原来每个声部都重复展示语速、音调与音量，挤压音色名。现在仅显示偏离默认值的参数，静音放在首位。若内容宽度小于 316 dp 乘以字体缩放倍率（倍率下限 1），或字体缩放达到 130%，两项改为上下排列。大字模式占用更多首屏高度，正文随页面滚动。
- 下方的 `InsetGroupedSection` 保留规则切换、管理角色与可展开的全局调节。摘要可换行，保证静音与分来源调速可见。点声部直接打开选声列表能少一次点击，但会把倍率调节和保存拆到另一路径，因此保留原有声部设置入口。

### 5. 氛围与音效：切章音效置顶 + `0–200%` 增益（[SettingsStore.kt](../../../../app/src/main/java/app/noveltts/data/settings/SettingsStore.kt)、[ChapterSfx.kt](../../../../app/src/main/java/app/noveltts/audio/ChapterSfx.kt)、[MultiSegmentSynthesizer.kt](../../../../app/src/main/java/app/noveltts/engine/MultiSegmentSynthesizer.kt)、[SettingsPlaybackSections.kt](../../../../app/src/main/java/app/noveltts/ui/settings/SettingsPlaybackSections.kt)）

- `AmbienceSettings` 将保留总开关、按需展开调整与试听的**切章音效**排在**背景音乐**之前；`CHAPTER_SFX_VOLUME_RANGE` 扩至 `0..200`（默认维持 `60%`，`BackupSettings` 自动承接），`ChapterSfx.loadPcm` 与 `MultiSegmentSynthesizer` 同步支持 200% 增益及 16-bit 饱和防溢出，界面提供 `±5%` 步进、跟手滑块与 `50% / 100% / 150% / 200%` 快捷档。

## 历史决策审计与关联

- **部分取代并互链**：[在线服务模型发现、误选防护与连接解耦](2026-12-13-online-service-settings-and-model-discovery.md) — 取代其基于模型名的校验与运行期硬拦截决定，保留连接解耦、只读 `/models` 与运行期 `MODEL_MISMATCH` 急停记账。
- **部分取代并互链**：[全局性别提示规则](2026-12-08-gender-hint-rules.md) — 取代其 92% 底部抽屉承载形态，并入 L2 推送页「高级识别规则」；规则优先级、`:rules` 隔离与备份不变。
- **部分扩展并互链**：[Apple 风格视觉语言、页面层级与交互重构](2026-12-12-apple-style-ui-ia-and-interaction-redesign.md)、[可编辑说话人识别词表](2026-12-13-editable-speaker-cues.md) 与 [切章音效](2026-12-12-chapter-transition-sound-effect.md)。

## Alternatives considered

- **保留对已知非语音模型的名称硬拦截**：客户端难以维护跨厂商长久不过时的黑名单且易误锁新模型；改用开放可选 + 温和标签 + 运行期 `MODEL_MISMATCH` 首错急停，故不采纳。
- **把「忽略池 / 性别提示 / 说话人词表」全部折叠或收进新抽屉**：「忽略池」属高频按书纠错操作不应折叠，新增抽屉会违背去抽屉原则；改为忽略池留主页、两项低频全局规则去抽屉合并进单一 L2 推送页，故不采纳。
- **切章音效仅调顺序、维持 100% 音量上限**：无法改善内置柔和音效与低电平自定义音频响度不足的问题；开放至 `200%` 并做 16-bit 饱和限幅更实用，故不采纳。

## Verification

- `OnlineServiceTest` 验证合法语法模型 ID（含 `mimo-v2-flash`、`dall-e-3`、`mimo-v2.5-tts-voiceclone`、`gemini-2.5-flash-preview-tts`、`chirp3-hd`）均可通过 `validate()` 且 `OnlineModelAdvisor` 正确给出 `RECOMMENDED / NEUTRAL / CAUTION`；`OnlineHttpsTest` 验证开放新模型名正常发起合成并继续保留 HTTP 200 纯文本 `MODEL_MISMATCH` 记账急停；`UiStateAndNavigationTest` 验证 `ADVANCED_RECOGNITION`、`SPEAKER_CUE_EDITOR`、`GENDER_HINT_EDITOR` 及从设置跳入返回原页；`ChapterSfxTest` 与 `BackupManagerTest` 验证 `0..200%` 增益缩放、满量程防回绕饱和及备份往返。
- 2026-12-13 执行 `.\gradlew.bat --console=plain :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleDebug` 通过：**61 套件 / 446 项 JVM 单测（445 通过、1 项显式本机替换评估跳过、0 失败），零主代码告警**；构建 `1.3.1-beta.1 / code 20` Debug APK（SHA-256 `453d0da06135e29b53674c77ef821192a6a1bda0d3a7324ddf2729c8a8d4d426`）。真机体验验收待获授权安装后确认。

## Consequences

- **收益**：音色选择与声音池单屏密度大幅提升、费用提示零重复；在线模型选择面向未来升级与多厂商彻底解除误锁；角色页既保留高频忽略池直达又再拆除一个 92% 大抽屉；朗读首屏声部一目了然；切章音效不被长歌单掩埋且响度充裕。
- **代价与边界**：开放模型选择后若用户执意选择纯文本模型会产生第 1 段尝试请求（随即由运行期 `MODEL_MISMATCH` 急停并记账）；极高电平自定义切章音频拉至 `200%` 时会触发 16-bit 饱和限幅（默认仍为 `60%`）。
