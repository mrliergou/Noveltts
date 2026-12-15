# Agent Note: 面向小说听书的 Apple 风格视觉语言、页面层级与交互重构

Status: implemented

语音包列表以包为单位独立分组，组内展示[联网方式](2026-12-01-shared-voice-filters.md)和可用数。导入结果定位和原位展开另见[语音包分组与可用性](2026-12-15-voice-pack-grouping-and-availability.md)。

## Problem

随着 BGM 多曲目伴播、切章音效、语音包批量隐藏、角色识别与忽略池等功能连续落地，原有界面在视觉气质、空间层级与交互载体上同时暴露出五类结构性问题：

1. **视觉主题偏离「小说听书 / 阅读」气质**：原有默认配色沿用冷青绿工具色板与冷青夜底，未配置面向中文阅读的 `Typography`，也将系统状态栏与导航栏涂死为不透明色块，整体更像工具后台而非温润沉静的听书应用。
2. **卡片感过重**：全仓 UI 存在 57 处带 `1 dp` 描边的 `SectionCard` 与带贯穿横线的 `SectionTitle`（形成双线叠加），外加角色卡、分段预览、语音包与日志行逐项套盒，正文、人物花名册与已装语音包被大量工具卡片挤出首屏。
3. **导航重复、侧边栏与多处浮层抽屉膨胀**：存在重复底栏 4 入口的左侧汉堡抽屉（`ModalNavigationDrawer`）、设置页重复的「在线服务」入口、硬跳详情页的顶栏主题按钮、10 处满屏底部弹层、14 处包含超长表单的居中 `AlertDialog`（`ServiceEditor`、`VoiceEditor`、`BookPickerDialog`）及三层叠加的全屏 `SoundManagementDialog`，而 `LogPage` 游离于统一导航壳之外。
4. **音频氛围藏得深且操控粗糙，忽略池易误触**：背景音乐与切章音效分置设置页不同二级页，BGM 单曲相对音量缺少精确步进与撤销移除；忽略池在人物长列表内以小芯片平铺、点击即删。
5. **按书建档与连续换书心智冲突**：「新建书籍」让用户误以为每次换书都须重新建档与切换，而日常跨多部小说连续听书时更希望复用一套配音规则与声音池。

## Decision

分三个阶段完成全应用视觉语言、零依赖毛玻璃材质、四层导航宪法、去卡片化页面重建及跨书「配音规则」演进，同时严格维持音频合成、角色识别、`:rules` 子进程、schema 2 备份与既有启动 Intent 的向后兼容。

### 1. 书卷纸墨色板、纯黑深色与中文排印

- **纸墨与暖夜基底（[Color.kt](../../../../app/src/main/java/app/noveltts/ui/theme/Color.kt)、[ThemePalettes.kt](../../../../app/src/main/java/app/noveltts/ui/theme/ThemePalettes.kt)）**：浅色画布采用温润宣纸白 `#F7F5F0` + 纯净暖白分组面 `#FFFFFF` + 炭墨字 `#1C1B19`；深色画布采用暖夜墨底 `#111110` + 暖炭分组面 `#1C1B1A` + 羊皮暖白 `#ECE9E2`，冷启动窗口资源（`res/values/colors.xml`、`values-night/colors.xml`）同步对齐。
- **默认主色与 6 组预设 + 壁纸取色（[ThemeColor.kt](../../../../app/src/main/java/app/noveltts/data/settings/ThemeColor.kt)）**：保留全部 `ThemeColor` 存储枚举键与 `ThemeColor.DEFAULT = TEAL` 备份兼容，将默认 `TEAL` 升级为低饱和温润的**书墨青**（浅 `#1F5E5B` / 深 `#73C2BA`），同步重调霁蓝、紫檀靛、绯梅、暖陶、松烟墨 5 组预设并锁定告警与错误语义色。
- **可选纯黑 OLED 深色（[SettingsStore.kt](../../../../app/src/main/java/app/noveltts/data/settings/SettingsStore.kt)、[BackupSettings.kt](../../../../app/src/main/java/app/noveltts/data/backup/BackupSettings.kt)）**：新增非敏感布尔键 `pureBlackDark`（默认关闭，仅在深色生效时将画布压至 `#000000` 并保留极低明度分组面），纳入 schema 2 白名单备份往返（旧备份缺键不覆盖本机）并随 `resetAppearance()` 原子重置。
- **中文排印（[Typography.kt](../../../../app/src/main/java/app/noveltts/ui/theme/Typography.kt)）**：显式接入 `NovelTtsTypography`，大标题微负字距、正文 1.6× 行高（`16/26 sp`、`15/24 sp`），全部数值标签默认启用等宽数字 `tnum` 防止跳动。

### 2. Edge-to-Edge、零依赖毛玻璃与流体弹簧

- **全屏延伸与无障碍感知（[MainActivity.kt](../../../../app/src/main/java/app/noveltts/MainActivity.kt)、[Theme.kt](../../../../app/src/main/java/app/noveltts/ui/theme/Theme.kt)）**：启用 `enableEdgeToEdge()` 透明系统栏，注入 `LocalVisualPreferences` 自动感知 `ValueAnimator.areAnimatorsEnabled()`（减少动态效果）、`PowerManager.isPowerSaveMode` 及 Android 12+ `WindowManager.isCrossWindowBlurEnabled`（系统级窗口模糊开关）。
- **零依赖三层材质（[GlassChrome.kt](../../../../app/src/main/java/app/noveltts/ui/common/GlassChrome.kt)、[AppModalBottomSheet.kt](../../../../app/src/main/java/app/noveltts/ui/common/AppModalBottomSheet.kt)）**：
  - Layer 0 内容画布始终使用高可读实底，绝不对正文或列表行加毛玻璃；
  - Layer 1 顶栏与悬浮底坞（底栏与迷你播控共用单层玻璃，绝不双层叠加）在 Android 12+ 且系统允许模糊时通过 Compose 内置 `rememberGraphicsLayer()` + 硬件 `RenderEffect.createBlurEffect` 仅对铬层小区域裁剪采样并叠 `0.5 dp` 镜面高光线，在 API 26–30 或减少透明/省电模式下平滑降级为高不透明度半透明罩；
  - Layer 2 底部轻弹层保留顶部/水平 `safeDrawing` 外置测量的稳定性不变量，并在 API 31+ 启用系统窗口 `FLAG_BLUR_BEHIND` 背景虚化。
- **可打断弹簧（[FluidMotion.kt](../../../../app/src/main/java/app/noveltts/ui/common/FluidMotion.kt)）**：默认临界阻尼 `Spring.DampingRatioNoBouncy`（`stiffness = 400f`），按压即时缩放（`fluidPressScale`），减少动态效果时自动降级为短时淡入淡出。

### 3. 全量去卡片化与四层导航宪法

- **淘汰 `SectionCard` 与双线 `SectionTitle`（[SurfacePrimitives.kt](../../../../app/src/main/java/app/noveltts/ui/common/SurfacePrimitives.kt)、[SectionCard.kt](../../../../app/src/main/java/app/noveltts/ui/common/SectionCard.kt)）**：以无外描边的 `InsetGroupedSection`（画布/容器明度差 + 外部无下划线组题 + `0.5 dp` 文字起点 `InsetDivider`）、`InsetListRow`、`EditorialReadingSurface` 与 `WideContentContainer`（宽屏居中限宽 `680 dp`）替换全仓 57 处 `SectionCard` 并删除死函数。
- **拆除汉堡抽屉与多层叠加弹窗（[NovelTtsScreen.kt](../../../../app/src/main/java/app/noveltts/ui/NovelTtsScreen.kt)、[PageNavigation.kt](../../../../app/src/main/java/app/noveltts/ui/PageNavigation.kt)、[SoundsPage.kt](../../../../app/src/main/java/app/noveltts/ui/SoundsPage.kt)）**：
  - **L1 唯一根导航**：底部 4 Tab **朗读 / 角色 / 声音 / 设置**（原首屏「工作台」更名「朗读」，保留 `open=workbench` 路由；`声音` 图标固定 `VOICE`；重选当前 Tab 经 `LocalTabReselectTick` 平滑回顶）；彻底移除 `ModalNavigationDrawer`、`AppDrawer`、`MenuCloseIcon.kt` 与设置页重复的「在线服务」入口；
  - **L2 统一推送二级页**：将跨来源音色管理（[SourceVoicesPage](../../../../app/src/main/java/app/noveltts/ui/packs/PackVoicesSheet.kt)）、声音池管理（[VoicePoolPage.kt](../../../../app/src/main/java/app/noveltts/ui/books/VoicePoolPage.kt)）、防误触忽略池（[IgnoredNamesPage.kt](../../../../app/src/main/java/app/noveltts/ui/books/IgnoredNamesPage.kt)）、合并后的「氛围与音效」（[SettingsPlaybackSections.kt](../../../../app/src/main/java/app/noveltts/ui/settings/SettingsPlaybackSections.kt)）及诊断日志（[LogPage.kt](../../../../app/src/main/java/app/noveltts/ui/log/LogPage.kt)）全部纳入单顶栏统一返回栈并保留悬浮迷你播控；删除全屏叠加的 `SoundManagementDialog`，点击「管理声音」改为标准推送页往返并由 `SaveableStateProvider` 保留表单草稿；
  - **在线服务编辑与跨来源收口**：[OnlineServicesPage.kt](../../../../app/src/main/java/app/noveltts/ui/online/OnlineServicesPage.kt) 仅保留精简服务卡片（音色 / 设置 / 更多），移除原大弹窗与内嵌音色折叠区；[跨来源统一音色整理架构](../architecture/2026-12-13-unified-voice-curation-across-sources.md)已将两类来源音色浏览与批量测试统一至 `SourceVoicesPage` / `VoiceCheckPanel` 并纳入单顶栏返回栈；[模型发现、误选防护与连接解耦](2026-12-13-online-service-settings-and-model-discovery.md)与[在线服务多 Key 调度](../architecture/2026-12-13-online-service-key-rotation.md)进一步补齐解耦保存/测试连接、`ModelPickerSheet`、运行期急停与渐进式多 Key 池管理。
  - **L3 轻量化就地弹层**：顶栏「主题」改为就地 `ThemeQuickSheet`（不破坏返回栈，附「更多外观与预览」），配音规则切换升级为 `AppModalBottomSheet`（取代居中 `AlertDialog`）；
  - **L4 破坏性确认与就地撤销**：清空正文、移出单首 BGM（`restoreBgmTrack`）与移出单条忽略称呼均提供就地撤销，破坏性删除与清空全部保留 `ConfirmDialog`。

### 4. 四大页面重建与「氛围与音效」整合

- **朗读页（[WorkbenchPage.kt](../../../../app/src/main/java/app/noveltts/ui/workbench/WorkbenchPage.kt)、[PreviewRow.kt](../../../../app/src/main/java/app/noveltts/ui/workbench/PreviewRow.kt)、[RoleCard.kt](../../../../app/src/main/java/app/noveltts/ui/workbench/RoleCard.kt)）**：顶部[旁白与默认对话](2026-12-13-ui-ergonomics-and-open-model-selection.md)常驻首位，配音规则与全局调节单独成组，仅折叠调节滑块，正文改为无硬边框纸面编辑区，分段预览改为连续书页排版流（当前播放段轻底晕 + 左侧 3 dp 竖线 + 独立 48×48 dp 试听键），底部播控去除常驻两行空白占位；顶栏直达「氛围与音效」并显示开启状态点。
- **氛围与音效（[SettingsPage.kt](../../../../app/src/main/java/app/noveltts/ui/settings/SettingsPage.kt)、[SettingsSections.kt](../../../../app/src/main/java/app/noveltts/ui/settings/SettingsSections.kt)、[SettingsPlaybackSections.kt](../../../../app/src/main/java/app/noveltts/ui/settings/SettingsPlaybackSections.kt)）**：合并 BGM 与切章音效至设置第一组首位（保持枚举名 `BACKGROUND_MUSIC` 以兼容 `open=bgm`）；保留 BGM 默认 20% 与 `10 / 20 / 35 / 50%` 快捷档，歌单曲目默认单行收起、点击弹性展开 `±5%` 步进（`0–200%` 边界禁用与 `0/100/200%` 锚点触感）、跟手滑块、`50 / 100 / 150%` 快捷值及可撤销移除；设置页重组为 5 组无重复入口并收拢诊断日志。
- **声音页（[PacksPage.kt](../../../../app/src/main/java/app/noveltts/ui/packs/PacksPage.kt)、[OnlineServicesPage.kt](../../../../app/src/main/java/app/noveltts/ui/online/OnlineServicesPage.kt)）**：去掉顶部大介绍卡与多按钮横滚条，已装语音包与已连接服务直入首屏 `InsetGroupedSection` 列表。

### 5. 跨书复用「配音规则」与防误触忽略池

- **内置「默认规则」与旧库无损兼容（[BookRoles.kt](../../../../app/src/main/java/app/noveltts/domain/BookRoles.kt)、[BookLibraryJson.kt](../../../../app/src/main/java/app/noveltts/data/config/BookLibraryJson.kt)、[BookRolesRepository.kt](../../../../app/src/main/java/app/noveltts/data/config/BookRolesRepository.kt)、[BookOperations.kt](../../../../app/src/main/java/app/noveltts/ui/BookOperations.kt)）**：
  - 以稳定保留 ID `BookRoleProfile.DEFAULT_ID = "default-profile"` 识别内置「默认规则」（`isBuiltIn`），与用户同名规则独立不合并；
  - `ensureDefaultProfile()` 在全新安装（文件不存在）时自动创建并选中内置默认规则；已有配置文件升级时补齐内置项且保持原选中项或显式「仅使用全局角色」（`""`）不变；文件损坏时继续抛 `RulesStoreException` 进入恢复流程，绝不覆写损坏盘面；
  - 内置规则独立于 `MAX_BOOKS = 100` 自定义上限计数，满 100 套旧书库升级、备份往返与重复启动均只保留单一内置项且不挤掉用户数据；内置规则可编辑不可删除，删除当前自定义规则后自动回落内置默认规则；
  - 切换规则时清空 `DialogueSessionMemory.clearAll()` 避免上一本书尾句串场，既有 `recordCandidates` 的规则 ID + revision 守卫继续隔离迟到候选。
- **角色中心与防误触忽略池（[BookRolesPage.kt](../../../../app/src/main/java/app/noveltts/ui/books/BookRolesPage.kt)、[BookEditorSheet.kt](../../../../app/src/main/java/app/noveltts/ui/books/BookEditorSheet.kt)、[IgnoredNamesPage.kt](../../../../app/src/main/java/app/noveltts/ui/books/IgnoredNamesPage.kt)、[RolesPage.kt](../../../../app/src/main/java/app/noveltts/ui/rules/RolesPage.kt)、[GenderHintRulesSheet.kt](../../../../app/src/main/java/app/noveltts/ui/rules/GenderHintRulesSheet.kt)）**：顶部升级为 **配音规则 / 全局角色 / 替换规则** 三段切换（大字号降级下拉），角色页收敛为无框规则头 + 「新人物与配音」设置 + [人物花名册及待处理筛选](../architecture/2026-12-03-unified-role-workspace.md)；忽略池独立推送页分离搜索与手动添加，整行点击不删、单条移出支持就地撤销、清空确认标明规则名与总数，手动添加严格校验空白/控制字符/60 字/重复/现有人物冲突/1,000 上限并同事务移出命中候选。

## Related decisions

- **部分取代并互链**：[设置层级与可预测的返回路径](2026-12-05-settings-navigation-and-back.md)（拆除抽屉及抽屉返回拦截，扩展统一推送栈；保留单顶栏详情与滑块松手提交）。
- **部分扩展并互链**：[独立的明暗模式与主题选色](2026-12-05-theme-color-selection.md)（升级纸墨色板、新增 `pureBlackDark` 并恢复顶栏就地主题弹层；保留明暗/颜色分离与对比度门禁）。
- **部分扩展并互链**：[面向日常朗读的操作层级与界面维护契约](2026-12-05-reading-controls-and-ui-contract.md)（重构朗读页层级与玻璃播控坞；保留 `ReadingControls` 状态机、独立试听停止与清空撤销）。
- **部分扩展并互链**：[统一角色入口并支持书籍人物跨书复用](../architecture/2026-12-03-unified-role-workspace.md)（升格为跨书「配音规则」并在角色页并入「替换规则」；保留局部优先与独立全局副本）。
- **沿用约束、互链不取代**：[底部弹层稳定性](../bug-fix/2026-12-01-bottom-sheet-stability.md)、[BGM 多曲目伴播](2026-12-12-bgm-playlist-and-system-tts-companion.md)、[切章音效](2026-12-12-chapter-transition-sound-effect.md)、[语音包批量隐藏](2026-12-12-pack-voice-hide-and-batch-curation.md)、[诊断日志三档分级](2026-12-12-diagnostics-log-verbosity-tiers.md)、后续真机精简 [真机交互精简、开放式模型选择与识别入口收敛](2026-12-13-ui-ergonomics-and-open-model-selection.md) 及并行提案 [自动配音与性别规则](../../proposed/feature/2026-12-08-voice-pool-defaults-and-gender-rules.md)。

## Alternatives considered

- **保留冷青绿主题色与 57 处 `SectionCard`，仅拆除侧边栏抽屉**：改动面小，但无法消除卡片套框的视觉噪声与工具后台气质，不采纳。
- **将默认主色直接切为「暖陶琥珀」**：纸书暖调更强，但会突变现有升级用户的品牌基准色；改为维持 `TEAL` 升级为温润「书墨青」作默认，并将「暖陶」作为一等预设提供。
- **引入第三方毛玻璃库（如 `Haze`）替代零依赖自研**：API 现成，但因项目 `release` 构建暂未启用 R8 裁剪（`isMinifyEnabled = false`），整库进入 DEX 且存在随 `compose-bom` 升级的外部兼容风险；自研 `GlassChrome.kt` 零外部依赖且仅采样顶/底两处小区域。
- **全量页面套用毛玻璃卡片**：视觉冲击强，但在长文本与多角色列表上损害对比度且增加低端机耗电；改为仅 Layer 1/2 铬层分层使用毛玻璃，Layer 0 内容画布坚持实底。
- **将全部管理任务继续塞进 `AppModalBottomSheet`**：虽能移除左侧抽屉，却制造满屏底部抽屉臃肿与弹层嵌套；改为严格区分推送二级页（重任务）与轻量化就地弹层（单步快调）。
- **为每本小说自动复制配音模板**：能隔离同名角色，但违背连续换书零操作的诉求；改为一套配音规则覆盖多套书，仅在确需区分同名或题材时切换规则。

## Verification

- 2026-12-13 三阶段实施完成后执行标准全量验证 `.\gradlew.bat --console=plain :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleDebug`：**全部通过**（`59` 套件 / `423` 项单测：`422` 通过、`1` 项显式本机替换评估按配置跳过、`0` 失败、`0` 错误；零自定义代码编译告警）：
  - [ThemeTest.kt](../../../../app/src/test/java/app/noveltts/ui/theme/ThemeTest.kt)：覆盖全部 6 组预设在浅色、深色、纯黑 OLED 深色下的 `primary` / `primaryContainer` / `body` / `background` / `muted` / `warning` / `error` 全量 ≥ 4.5:1 对比度、静态缓存与 `NovelTtsTypography` 等宽数字及阅读行高；
  - [BackupManagerTest.kt](../../../../app/src/test/java/app/noveltts/data/backup/BackupManagerTest.kt)：覆盖 `pureBlackDark` 备份往返及旧备份缺键不覆盖本机；
  - [UiStateAndNavigationTest.kt](../../../../app/src/test/java/app/noveltts/ui/UiStateAndNavigationTest.kt)：覆盖「朗读 / 氛围与音效 / 诊断日志 / 配音规则」命名、`voiceSourceDetailKey` / `OnlineEditor` / `managedSoundSource` / `RoleDetailPage.VOICE_POOL` / `RoleDetailPage.IGNORED_NAMES` 统一推送与返回栈还原；
  - [BookRolesRepositoryTest.kt](../../../../app/src/test/java/app/noveltts/data/config/BookRolesRepositoryTest.kt)：覆盖新装自动创建并选中内置默认规则、重复启动不重复创建、内置项不可删与删自定义规则回落默认、旧库已选/仅全局/同名「默认规则」/满 100 项升级与备份合并兼容、损坏文件不覆写、手动忽略称呼全量校验（空白/控制字符/60 字/重复/人物冲突/1000 上限/同事务移出候选/撤销恢复）及切换规则迟到候选隔离。
- `npm run verify-notes` 通过（树、相对链接、格式全绿）。
- **未验证边界**：本次仅完成 JVM 回归与 APK 编译，尚未在实体 Android 12–15 设备上核验真实毛玻璃视觉观感、帧率、Edge-to-Edge 刘海/手势栏安全区、TalkBack 朗读、大字号横屏矩阵及 `RulesProcessProbe` 真机探针；实机验收须在获用户授权后按备份→测试→还原流程补齐。

## Consequences

- **收益**：彻底消除左侧汉堡抽屉、全屏叠加 `SoundManagementDialog` 与全仓 57 处 `SectionCard` 硬描边套框；建立统一的纸墨视觉气质、中文排印与零依赖分层玻璃铬层；常用氛围/主题调节与跨书配音规则开箱即用，忽略池与 BGM 单曲操控具备防误触与就地撤销。
- **代价与维护边界**：
  - `GlassChrome.kt` 依赖 Layer 0（`glassBackdropSource`）与 Layer 1（`glassChromeSurface`）为同级兄弟节点的绘制顺序，后续调整 `NovelTtsScreen` 布局时不得将悬浮铬层嵌套进采样源内部；
  - `BookLibraryJson` 允许 `MAX_BOOKS + 1`（100 自定义 + 1 内置）条目，与旧版客户端直接降级导入满 101 项备份不完全兼容（少于等于 100 项时可无损读写）；
  - 语音包音色、声音池、忽略池与日志改走推送页后，跨页界面状态依赖 `SaveableStateProvider` 与 `rememberSaveable`。在线服务编辑草稿由 `OnlineServicesViewModel` 持有，Key 明文不得进入可保存状态。
