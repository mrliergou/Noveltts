# Agent Note: 跨来源统一音色整理架构（VoiceCuration 与 SourceVoicesPage）

Status: implemented

包内未注册声明在「全部」中集中展示，遵循[联网筛选](../feature/2026-12-01-shared-voice-filters.md)。按引擎展开原因和下一步操作另见[语音包分组与可用性](../feature/2026-12-15-voice-pack-grouping-and-availability.md)。

## Problem

当前应用存在两类音色来源——**语音包（`VoicePack`）**与**独立在线服务（`OnlineService`，目前为小米 MiMo，后续按路线图扩展更多提供商）**。二者在底层存储、注册表合并和界面管理上走了两条平行管线，导致近期新增的音色整理能力反复出现「修了一个来源、漏掉另一个来源」的结构性漂移：

1. **批量隐藏与语种清理能力不对等**：[语音包批量隐藏](../../implemented/feature/2026-12-12-pack-voice-hide-and-batch-curation.md) 仅对接 [VoiceOverrides.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/VoiceOverrides.kt) 与 [PackVoicesSheet.kt](../../../../app/src/main/java/app/noveltts/ui/packs/PackVoicesSheet.kt)。[VoiceRegistry.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/VoiceRegistry.kt) 合并覆盖层时跳过 `raw.serviceId != null`，而 [OnlineServicesPage.kt](../../../../app/src/main/java/app/noveltts/ui/online/OnlineServicesPage.kt) 仅把音色平铺在服务折叠区内，没有「显示中 / 已隐藏 / 全部」、一键语种隐藏、多选隐藏或单条快捷隐藏；MiMo 内置的 4 个英文音色（Mia / Chloe / Milo / Dean）只能逐个点进 `VoiceEditorPage` 拉到底取消勾选「启用此音色」再保存。
2. **同源缺口集中暴露**：由于未共享整理管线与界面，独立在线服务同时缺少**收藏**（`ServiceVoice` 无 `favorite` 字段，选声器「仅收藏」永远覆盖不到 MiMo）、**音色搜索与多条件筛选**、**批量声音分类（男声 / 女声 / 未标注）**与**阅读前一键批量测音色**。
3. **服务停用与单音色隐藏语义混用**：[VoiceRegistry.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/VoiceRegistry.kt) 将在线服务音色的 `userEnabled` 设为 `service.enabled && voice.enabled`。当用户停用整个 MiMo 服务时，角色页、声音池与朗读页的 [VoicePreferenceControls.kt](../../../../app/src/main/java/app/noveltts/ui/common/VoicePreferenceControls.kt) 会把整组音色误标为 `· 已隐藏`，掩盖真实原因「在线服务已停用」。
4. **后续扩展维护成本倍增**：未来新增在线提供商（`ROADMAP` D-01）或落地 [自动配音提案](../../proposed/feature/2026-12-08-voice-pool-defaults-and-gender-rules.md) 中的批量分类等整理能力时，若不先合流，每项能力都必须在多套页面与 ViewModel 中重复实现并再次漂移。

## Decision

采用**「来源连接运维」与「音色整理（Curation）」分层**：语音包与在线服务分别保留连接、凭据、目录和计费数据的来源权威；隐藏/恢复、语种预设、收藏、分类、搜索筛选和批量测试统一基于来源无关的 `VoiceDescriptor`、`VoiceCurationRepository` 与 `SourceVoicesPage`。这优于在两处页面复制整理逻辑，同时不把在线服务设置、Key 或日限写入语音包覆盖文件。

### 1. 数据语义修正与存储权威边界（统一门面 + 按来源分流落盘）

延续 [配音偏好界面](../../implemented/feature/2026-12-08-voice-preference-interface.md)「不让包覆盖层遮蔽在线服务自身配置」的约束，保持双文件各自作为对应来源的单一事实源，不迁移既有字段：

- **修正 `VoiceDescriptor.userEnabled` 语义（[VoiceRegistry.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/VoiceRegistry.kt)）**：
  - `userEnabled` 严格仅表示**单音色是否未被用户隐藏**（语音包取 `override.enabled`，在线服务取 `voice.enabled`）；
  - 当 `!service.enabled` 时，`usable` 为 `false`、`unusableReason` 为 `"在线服务已停用"`，但 `userEnabled` 保持 `voice.enabled` 原值，不再触发跨页 `（已隐藏）` 误报；
  - 当 `service.enabled && !voice.enabled` 时，`unusableReason` 与语音包统一为 `"音色已隐藏，引用仍保留；恢复后生效"`。
- **在线服务模型向后兼容扩展（[OnlineService.kt](../../../../app/src/main/java/app/noveltts/data/online/OnlineService.kt)）**：
  - `ServiceVoice` 新增可选字段 `val favorite: Boolean = false`；
  - `OnlineServiceJson.decode` 在旧配置或旧备份缺少 `favorite` 键时默认解析为 `false`（存在非布尔值时显式报错），`encode` 序列化 `favorite`；自动纳入既有 schema 2 备份往返，无破坏性迁移；
  - `OnlineService.withDiscovered` 继续按 `remoteId` 增量合并，不覆写用户已编辑的 `enabled`、`favorite`、`gender` 与播放参数；
  - `VoiceRegistry` 构造在线服务 `VoiceDescriptor` 时传入 `favorite = voice.favorite`，使在线服务音色同步参与选声器「仅收藏」筛选与收藏置顶排序。
- **批量落盘原语**：
  - [VoiceOverrides.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/VoiceOverrides.kt) 扩展 `applyBatch(patchesById: Map<String, VoiceOverridePatch>)`，在 `CONFIGURATION_LOCK` 下一次合并 `enabled` / `favorite` / `gender`（支持保留 `null` 恢复来源标签与 `-1` 明确未标注的区别），恢复默认时自动裁剪空条目并单次原子落盘；
  - [OnlineServiceStore.kt](../../../../app/src/main/java/app/noveltts/data/online/OnlineServiceStore.kt) 新增 `curateVoices(patchesByServiceId: Map<String, Map<String, ServiceVoicePatch>>)`，在 `CONFIGURATION_LOCK` 下重读最新 `online-services.json`，按 `serviceId` 与 `voice.id` 批量更新 `enabled` / `favorite` / `gender`，仅递增受影响服务的 `revision` 并单次原子写盘（`.bak` 保护），不触碰 Keystore 凭据。

### 2. 统一音色整理门面（`VoiceCurationRepository` & `MainViewModel`）

- 新增 `VoiceCurationRepository`（协调 `VoiceOverrides` 与 `OnlineServiceStore`），定义来源无关的整理补丁 `VoiceCurationPatch(enabled, favorite, gender)`：
  - 接收待整理的目标 `VoiceDescriptor`（或按注册表解析 `systemName`），在 `CONFIGURATION_LOCK` 下按 `serviceId == null` / `serviceId != null` 自动分流至对应存储；
  - 完成后统一触发一次 `VoicePackEvents.notifyChanged` 并刷新状态，确保应用内朗读、系统 TTS 与 HTTP 转发的三入口目录快照同步更新。
- [MainViewModel.kt](../../../../app/src/main/java/app/noveltts/ui/MainViewModel.kt) 提供统一的来源无关入口 `curateVoices(voices: List<VoiceDescriptor>, patch: VoiceCurationPatch): Result<Int>`，一次承载隐藏/恢复（`enabled`）、收藏（`favorite`）与声音分类（`gender` 限定 `1` 男声、`2` 女声、`-1` 未标注），并在写入成功后刷新状态，供所有页面复用。
- [OnlineServicesViewModel.kt](../../../../app/src/main/java/app/noveltts/ui/online/OnlineServicesViewModel.kt) 在音色整理后同步刷新服务列表（响应 `MainUiState` 刷新或返回推送页时重载），确保服务卡片上的数量摘要与乐观并发 `revision` 始终一致；正在编辑服务连接表单时既有 `expectedRevision` 乐观锁继续防止脏写覆盖。

### 3. 统一音色管理推送页（`SourceVoicesPage`）

以单一的 **`SourceVoicesPage`** 取代语音包专用的 [PackVoicesPage](../../../../app/src/main/java/app/noveltts/ui/packs/PackVoicesSheet.kt) 与 [OnlineServicesPage.kt](../../../../app/src/main/java/app/noveltts/ui/online/OnlineServicesPage.kt) 中手写的折叠音色列表：

- **统一推送路由（[PageNavigation.kt](../../../../app/src/main/java/app/noveltts/ui/PageNavigation.kt)、[NovelTtsScreen.kt](../../../../app/src/main/java/app/noveltts/ui/NovelTtsScreen.kt)、[SoundsPage.kt](../../../../app/src/main/java/app/noveltts/ui/SoundsPage.kt)）**：
  - 将 `PageDestination.packDetailId: String?` 泛化为 `voiceSourceDetailKey: String?`（格式沿用既有的 `"pack:<packId>"` 与 `"service:<serviceId>"`），`MainViewModel.openSourceVoices(sourceKey)` 统一推送进入 `SourceVoicesPage`，单顶栏显示 `"<来源名> · 音色"` 与标准返回，保留悬浮迷你播控；
  - 语音包列表点整行、在线服务列表点「音色」以及「管理声音」带 `source` 跳转全部复用此同一入口。
- **跨来源一致的内置整理能力（全部基于 `VoiceDescriptor` 与 `VoiceCuration`）**：
  1. 顶部可见性分段：**显示中 / 已隐藏（N）/ 全部**（默认「显示中」）；
  2. 搜索框 + 局部 `VoiceFilterControls`（仅收藏、男声/女声/未标注、在线/离线、语言）+ 分类统计行；
  3. 保守语种一键隐藏预设（复用 [VoiceLocaleCuration.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/VoiceLocaleCuration.kt)）：对 MiMo 等含外语预设的服务自动提供「仅保留中文」「隐藏非中文」等按钮，同时 `und`（「MiMo 默认」）与未标注语种继续受 `UNKNOWN` 保护，绝不误隐藏；
  4. 多选批量栏：**隐藏已选 / 恢复已选 / 批量设为男声·女声·未标注**（保存前显示已选数量）；
  5. 列表行显示名称、分类和语言，常驻收藏与试听/停止。普通模式点整行编辑参数，多选模式点行切换选中。隐藏/恢复与单项测试放入行菜单，批量操作由「编辑」进入。长指令和播放参数留在详情页。
  6. 「已隐藏」视图提供一键**「恢复全部已隐藏音色（N）」**；
  7. 含在线音色时在「编辑」中提供「阅读前测试音色」。复用 `PackVoiceCheckDialog` 的检测逻辑，长结果在页面内展示，仅用短确认提示可能的费用。
  8. 当在线服务本身处于停用状态（`!service.enabled`）时，顶部展示温和提示条「当前服务已停用，音色暂不可用于朗读；隐藏、收藏与分类整理仍可正常保存」，清晰区分服务开关与单音色隐藏。
- **最小化来源扩展槽（只放真正不同的运维入口）**：
  - `onEditVoice`：语音包打开 `VoiceOverrideEditor`（含别名、倍率与恢复来源标签），在线服务进入全屏 `VoiceEditorPage`（含风格指令、remoteId 与推荐参数恢复）；
  - `onAddVoice`：仅在线服务提供顶部「+ 手动添加音色」操作；
  - `unlistedSection`：仅语音包在「全部」视图下展示未支持引擎的声明条目。

### 4. 在线服务卡片精简、统一返回栈与保存前试听

- 在线服务首页卡片已收敛为名称、模型、Key 计数、启停开关与「音色 / 设置 / 更多」短入口，移除卡片内嵌音色折叠区并将余额与用量收拢至设置页；服务设置（`OnlineEditor.SERVICE`）、音色参数（`OnlineEditor.VOICE`）与批量音色测试（`voiceCheckFilter`）均通过 `PageDestination` 进入统一返回栈，单顶栏提供返回与保存，有未保存修改时返回确认放弃。后续的连接/保存解耦、`/models` 获取与运行期误选急停已在[模型发现、误选防护与连接解耦](../feature/2026-12-13-online-service-settings-and-model-discovery.md)落地。
- 从选声器的「管理声音」带来源进入时，沿原路径返回，保留筛选、多选草稿和滚动位置。
- `VoiceEditorPage` 作为独立详情页，先展示试听/停止、语速与音量，再展示风格预设与自定义指令；显示名称与分类位于音色信息区，服务音色 ID 与语言位于高级参数区。恢复推荐参数仅更新草稿，隐藏/恢复由列表统一处理。
- 用户主动点击试听时，以已保存服务和当前音色草稿的快照（`draftPreview = true`）合成短样例。沿用现有预览播放通道、费用提示、额度检查与取消逻辑，不将草稿写入服务配置、角色绑定、音色注册表或 `OnlineVoiceAccess` 能力证据；试听可能产生真实用量，取消编辑不回滚消费。停用、缺少凭据或参数无效时显示原因，不用备用音色冒充试听结果。
- 重复试听、离开编辑器或服务版本失效后，停止旧试听并丢弃迟到音频。仅显式保存提交当前音色，沿用 `expectedRevision` 版本检查，冲突时保留草稿并提示重新核对。

### 5. 防回归机制（避免再次单边漂移）

- **跨来源行为回归**：`VoiceCurationRepositoryTest` 验证包/服务分流写入、混合批次、旧服务配置缺少 `favorite` 的兼容、MiMo 语种预设与 `und` 保留、服务停用和单音色隐藏隔离、陈旧目标及试听证据隔离；`BackupManagerTest` 与 `OnlineServiceTest` 验证收藏配置/备份往返。新增音色来源时，将整理不变量加入现有契约测试，不另建平行实现。
- **架构边界写入文档**：已在 `docs/ARCHITECTURE.md` 明确约定——所有音色整理功能（隐藏、收藏、筛选、批量分类、批量测试等）`must` 基于 `VoiceDescriptor` + `VoiceCurationRepository` + `SourceVoicesPage` 单处实现，`never` 在 `PacksPage` 或 `OnlineServicesPage` 单边堆叠。

## 历史决策审计与关联

按 `VoiceOverrides`、`ServiceVoice`、`PackVoices`、`VoiceLocaleCuration`、`批量隐藏`、`批量分类`、`favorite` 检索 `.agents/notes/{proposed,implemented,rejected}`（排除 `archived/`）：

- **将部分取代并互链**：[语音包角色批量隐藏与显式提醒](../../implemented/feature/2026-12-12-pack-voice-hide-and-batch-curation.md) — 本决定将其仅限语音包的批量隐藏与 `PackVoicesPage` 泛化为跨来源 `VoiceCurationRepository` 与 `SourceVoicesPage`，保留其未标注语种安全保护、保留绑定与跨页 `（已隐藏）` 提醒契约。
- **部分扩展并互链**：[配音偏好、声音分类与人物选声界面](../../implemented/feature/2026-12-08-voice-preference-interface.md) — 继续遵守「服务配置不绕入包覆盖层」与「改分类不重绑已有声音」的边界，在此基础上补齐跨来源批量分类与在线服务收藏。
- **部分吸收并互链**：[自动配音提案](../../proposed/feature/2026-12-08-voice-pool-defaults-and-gender-rules.md) — 本决定承接其第 3 节规划的「多选批量设为男声 / 女声 / 未标注」，该提案剩余的上下文 `他/她` 线索、来源编码统一、整池逐人变更预览与全局自动分配保持 `proposed`。
- **部分扩展并互链**：[Apple 风格视觉语言、页面层级与交互重构](../../implemented/feature/2026-12-12-apple-style-ui-ia-and-interaction-redesign.md) — 将 `PageDestination.packDetailId` 泛化为 `voiceSourceDetailKey`，消除在线服务卡片内嵌长音色折叠区，使声音页两类来源遵循完全一致的 L2 推送页宪法。
- **保留不变、仅作前置约束**：[共享筛选](../../implemented/feature/2026-12-01-shared-voice-filters.md)、[声音筛选、额度与在线参数](../../implemented/feature/2026-12-02-sound-filter-budget-and-online-params.md)、[页面所有权](../../implemented/architecture/2026-12-05-page-operations-and-playback-ownership.md) 与 [性别提示规则](../../implemented/feature/2026-12-08-gender-hint-rules.md) 不被本提案取代；[状态职责与重复逻辑](../../rejected/architecture/2026-12-01-state-ownership-and-duplication.md) 与 [旧性别声音池](../../rejected/feature/2026-12-04-gender-aware-voice-pool.md) 保持 `rejected`。

## Alternatives considered

- **先保存再试听**可直接复用已注册音色，但每次试调都会影响正在使用该音色的角色和其他朗读入口。采用临时快照，额外承担试听取消与版本校验。

- **方案 A：仅在 `OnlineServicesPage` 折叠区补一个「隐藏」按钮与语种过滤**：短期改动最小、无需调整导航路由；但保留两套独立音色列表，在线服务仍缺收藏、搜索、批量分类与批量测试，且下次新增整理能力或新在线提供商时必然再次出现不对称漂移，故不采纳。
- **方案 B：把在线服务的 `enabled`、`favorite`、`gender` 全部迁入 `voice-overrides.json` 统一覆盖**：`VoiceRegistry` 只需读取一份覆盖文件、无需在 `OnlineServiceStore` 新增批量方法；但违背 [配音偏好界面](../../implemented/feature/2026-12-08-voice-preference-interface.md) 既有约束，且会造成 `ServiceVoice.enabled` / `ServiceVoice.gender` 与 `VoiceOverride` 双份真相源冲突，需要额外数据迁移并在 `VoiceEditorPage` 保存时双端同步，维护风险更高，故不采纳。
- **方案 C：新增独立全局「全部音色整理」页替代来源内整理**：便于跨包跨服务一次性整理；但弱化了按具体语音包/在线服务检视语种预设与缺失音色的上下文，且容易在误选全局范围时批量误隐藏其他来源。保留按来源推送进入统一的 `SourceVoicesPage`，同时底层 `VoiceCurationRepository` 天然支持多来源混合批次，为未来按需增加全局入口留出干净扩展点。

## Consequences

- **收益**：两类来源继续由各自文件保存权威数据，服务 revision、Key 与角色引用无需迁移；整理交互收拢到单一 `SourceVoicesPage` 与 `VoiceCurationRepository`，消除了语音包与在线服务的单边功能漂移，未来新来源可直接复用。临时参数试听重用合成器的账号、额度与停止边界，不改写服务配置、注册表、绑定或能力证据。
- **代价与维护边界**：
  - **双 ViewModel 状态同步窗口**：`MainViewModel` 持有 `VoiceRegistry` 投影，`OnlineServicesViewModel` 持有 `OnlineServiceStore` 列表。通过 `VoiceCurationRepository` 更新在线服务后，须靠 `SoundsPage` 监听 `MainUiState.voices` 同步重载，编辑保存依赖 `OnlineServiceStore.save(expectedRevision)` 阻止脏写；
  - **跨文件混合批次部分失败边界**：常规单来源页只写单一文件、全原子；若调用跨包+服务的混合批次且后写文件发生 I/O 错误，先写文件已提交，仓储通过报错并广播刷新暴露现状；
  - **阶段 1 复审收口已完成**：手动添加在线音色时必填 `remoteId` 与语言直接展现在音色信息区；`SourceVoicesPage` 音色行收编为无外溢按钮的 `InsetGroupedSection` 分组行（行尾常驻星标收藏、试听/停止与 `⋯` 菜单）；`VoiceCheckPanel` 通过 `voiceCheckFilter` 纳入 `PageDestination` 单顶栏推送栈；`ServiceEditorPage` 常驻展示非忙碌态操作反馈；`VoiceEditorPage` 进入时清空旧试听错误；`MultiSegmentSynthesizer` 对 `AudioCache` 显式校验 `!voice.draftPreview`。
  - 连接/保存解耦、`/models` 选择与运行期非音频急停已由[模型发现、误选防护与连接解耦](../feature/2026-12-13-online-service-settings-and-model-discovery.md)承接；多 Key 轮询与安全故障转移已由[在线服务多 Key 调度、安全容错与额度隔离](2026-12-13-online-service-key-rotation.md)承接。

## Verification

- `SourceVoicesPage` 从 `voiceSourceDetailKey` 加载语音包或在线服务，提供同一组搜索筛选、可见性分段、收藏、批量隐藏/恢复、批量分类和来源语言预设；在线服务停用提示不与音色隐藏状态混淆。设置与音色参数编辑通过 `OnlineEditor` 进入统一 `PageDestination` 返回栈。
- `VoiceCurationRepositoryTest` 覆盖混合来源批量写入、数据源分开、配置 revision 与原有音色覆盖保留、无变更不写盘、过期目标不落盘、MiMo 四个英文音色预设隐藏并安全保留 `und`，以及草稿试听证据不写回 `OnlineVoiceAccess`。
- `OnlineServicesViewModelTest` 覆盖试听使用草稿语速/音量/指令、不改变保存服务、停用服务拒绝试听和仅在试听副本启用隐藏音色；`BackupManagerTest` 覆盖在线收藏备份往返与旧配置缺省值；`UiStateAndNavigationTest` 覆盖在线服务与音色编辑器返回来源页。
- 2026-12-13 阶段 1 复审修补连同阶段 2/3 一起执行 `:app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleDebug` 通过：61 套件 / 445 个 JVM 用例（444 通过、1 项显式本机替换评估跳过、0 失败）；未发起真实在线语音请求。
- 320 dp、小屏、大字体、TalkBack 与实体设备交互验收待当前会话获授权后补齐。
