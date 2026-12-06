# Agent Note: 状态职责与重复实现的专项收敛

Status: proposed

## Problem

原 MainViewModel 同时拥有播放会话、表单操作、配置恢复和多种页面状态；修改一个领域时需要理解其他领域的线程、锁与取消约定。重复的字段转换和保存流程又让同一契约分散维护，单纯移动函数到几个大文件不能消除这种耦合。

2026-12-01 实施前对 `app/src/main` 的 159 个 Kotlin 文件做体量、引用和相同片段扫描，并定点阅读入口、配置、编辑器、音频与已有测试。MainViewModel 所在文件 2463 行，MainUiState 有 90 个构造字段，含声明文件共 16 个文件引用该类型。这些数字只用于定位，不证明卡顿、内存泄漏或所有页面必然重组。相同片段扫描忽略空行、注释和导入，比较连续 10 条有效行；检出 5 组跨文件匹配，经人工区分业务重复与常规界面/回调样板，不等同完整语义调用图。

本篇细化[长期架构候选](2026-11-30-architecture-convergence.md)的调用关系核对与职责拆分，原本机问题 I-003 的剩余范围已按[收口决定](../../implemented/process/2026-12-01-issue-scope-and-user-feedback.md)迁回路线图 D-05。第 0～1 节已按[纯转换实施笔记](../../implemented/architecture/2026-12-01-rule-codec-and-backup-settings.md)落地并完成本地及相关设备回归；第 2～5 节与第 6 节的旧入口裁剪由[页面、操作与播放所有权](../../implemented/architecture/2026-12-05-page-operations-and-playback-ownership.md)实施，后续 beta.4 补核心播放和身份探针，beta.6 补导航及全局调节验证。D-05 原任务已交付；本篇仅为可选 PCM/spool/日志抽取保留 proposed，完整生命周期等未测事实不构成待办或结项阻塞。

### 源码确认与相似情况

| 范围 | 实际入口与证据 | 判断与处理优先级 |
| --- | --- | --- |
| 状态与业务操作集中 | [MainViewModel](../../../../app/src/main/java/app/noveltts/ui/MainViewModel.kt) 保留导航、加载与薄转发；规则/书籍/包/备份/缓存操作迁到各自协作者，AppPlaybackController 使用 ReadingRequest | 源码拆分已实施，页面使用窄投影或只读接口；聚合 StateFlow 仍统一原子发布，播放不保存整份 MainUiState |
| 入口重复组装 | MainViewModel、[NovelTtsService](../../../../app/src/main/java/app/noveltts/service/NovelTtsService.kt)、[ForwardServer 中的 EngineForwardBackend](../../../../app/src/main/java/app/noveltts/forward/ForwardServer.kt) 均使用 EntryDependencies | 创建代码统一、实例与 close 仍按入口隔离；beta.4 有应用内、系统 TTS/HTTP 核心播放证据，完整销毁与跨入口并发取消未测 |
| 刷新牵连多个领域 | 完整刷新保留配置锁和一次发布；书籍操作使用 refreshBooks，包/服务使用 refreshVoices；voiceOverrides 单次读取，在线页删除 voices → 服务 reload 桥接 | 源码已收窄，音色变化仍准备人物绑定并刷新预览；局部刷新不重载规则/方案或重启转发，初次加载失败仍走完整重试；无性能提升结论 |
| 规则编解码重复 | [RulesRepository](../../../../app/src/main/java/app/noveltts/data/config/RulesRepository.kt) 与 [RulesImport](../../../../app/src/main/java/app/noveltts/data/config/RulesImport.kt) 原先各有角色/替换字段编码、解码与分组读取；RuleDrafts 已复用 RulesImport | 第 1 节已共享 RuleJsonCodec；缺省 ID、外部文件限制、草稿允许不完整等政策保持，实施与证据见纯转换笔记 |
| 设置映射分散 | [SettingsStore](../../../../app/src/main/java/app/noveltts/data/settings/SettingsStore.kt) 维护键、默认值与取值范围，原先 Main 的 `settingsSnapshot`/`applyBackupSettings` 维护另一份字段映射，[BackupManager](../../../../app/src/main/java/app/noveltts/data/backup/BackupManager.kt) 维护可迁移白名单，UI 另有镜像 | 已确认维护点分散。导出排除 endpoint、转发监听等是有意边界，不是字段遗漏缺陷；第 1 节已迁出 BackupSettings 投影与归一化，仍区分 UI 状态、合成快照和可迁移设置 |
| 编辑与保存路径重叠 | [RoleConfigSheet](../../../../app/src/main/java/app/noveltts/ui/workbench/RoleConfigSheet.kt) 与 [RuleEditorSheet](../../../../app/src/main/java/app/noveltts/ui/rules/RuleEditorSheet.kt) 都构造角色草稿；`saveConfiguredRole` 与 `saveRole` 都校验、写仓库、刷新状态。RolesPage/ReplacementsPage 还有相同导入结果处理 | 已确认共用业务步骤，简易入口的唯一名称/可用音色要求及高级入口的新分组、原始字段草稿不同。共用保存操作，保留入口政策和各自表单；不合并为万能编辑器 |
| 音频转换与交付相似 | [Mp3PcmDecoder.normalize](../../../../app/src/main/java/app/noveltts/engine/edge/Mp3PcmDecoder.kt)、[OnlineWav.decode](../../../../app/src/main/java/app/noveltts/engine/online/OnlineWav.kt)、[AndroidTtsBridgeAdapter.resampleToPcm16](../../../../app/src/main/java/app/noveltts/engine/android/AndroidTtsBridgeAdapter.kt) 都做 24 kHz PCM 转换；Edge/微软后端有相同分块交付片段 | 部分相似，不能认定可互换：输入格式、混音、舍入、取消和预算不同。低优先级，先刻画输出再考虑纯算法抽取；HTTP 的 WavPcm 是写 WAV 头，不能当重复解码器 |
| 旧路径与多余公开入口 | SpeechController、SpeechVoice、SystemProxyEngine、旧 SynthesisEngine/VoiceProfile 和 Main 的 `saveRoleSet`/`saveReplacementSet` 经主源码、测试、清单及字符串引用复核后已删除 | 编译与 JVM 通过；EngineManager → AndroidTtsBridgeAdapter → WavAudio 仍有依赖，桥接和旧包读取保留 |
| 其他大类 | [MultiSegmentSynthesizer](../../../../app/src/main/java/app/noveltts/engine/MultiSegmentSynthesizer.kt) 857 行，同时管理重试、缓存、spool、预取与取消；[DiagnosticsLog](../../../../app/src/main/java/app/noveltts/engine/DiagnosticsLog.kt) 542 行，包含脱敏、内存事件、磁盘写队列与轮转 | 是次级拆分候选，不是已确认故障。状态机耦合强，先保留；有测试隔离需求时再抽缓存/spool 或日志存储边界。AppIcons 等声明密集文件不因行数多而列为问题 |

启动 IO 与续读顺序已由[后台加载与写入边界](../../implemented/architecture/2026-12-01-background-loading-and-reading-writes.md)独立实施，保留原批次同设备冷/热测量；新播放所有者沿用队列，旧测量不外推为本批收益。后续用户明确选择主身份迁移，由[主身份与兼容边界](../../implemented/architecture/2026-12-05-noveltts-identity-and-legacy-compatibility.md)实施，取代此前保持旧命名的评估结论。

[在线朗读提速](../../implemented/architecture/2026-12-04-online-speech-latency.md)针对用户实际反馈的系统 TTS 短句等待，已在共用合成入口实施临时批次与请求内预取；它定点修改合成器，不使全部结构拆分或播放职责迁移自动成为前置任务。

[人物候选](../../implemented/feature/2026-12-01-book-character-candidates.md)复用现有书籍仓库并增加纯提取模块；未来迁移书籍操作时需保留确认、忽略和版本检查。[真机分层验证](../../implemented/testing/2026-12-01-device-pressure-and-playback-boundaries.md)提供生命周期和入口隔离的已有证据，不代表本篇后续职责迁移已完成。

## Proposal

用户针对全局角色与配音规则冗杂的后续需求已由[统一角色入口与跨书复用](../../implemented/architecture/2026-12-03-unified-role-workspace.md)实施入口与本书优先规则；[原配置与预览提案](2026-12-03-role-configuration-convergence.md)保留剩余预览候选。该切口与本篇部分重叠，不启动本篇其余领域拆分，也不改变第 0～1 节已实施的事实。

采用“保留外部行为、逐个建立职责边界”的方式。先复用纯转换和业务操作，再收窄状态与生命周期所有权；不引入 DI 框架、数据库、依赖或新的 TTS 协议。身份命名和迁移范围由[主身份与兼容边界](../../implemented/architecture/2026-12-05-noveltts-identity-and-legacy-compatibility.md)及[取消旧应用自动迁移](../../implemented/simplification/2026-12-05-remove-legacy-app-migration.md)承接，只保留原语音包与凭据兼容；本篇继续保留原职责边界的设计依据和剩余可选抽取。

### 所有权与边界

| 层次 | 建议职责 | 不变量 |
| --- | --- | --- |
| 数据与纯转换 | 规则字段编解码、备份设置投影、仓库、现有恢复事务 | 文件版本、兼容缺省值、锁顺序、回滚与白名单不变；UI 不再自己定义存储转换 |
| 业务操作协作者 | 规则/书籍编辑、包安装确认、备份恢复、方案与缓存操作；沿用现有 ForwardController | 每类只持有所需依赖，返回结果和受影响领域；不接收整份 MainUiState，不复制另一份可写真状态，不建立万能 BaseViewModel/Manager |
| 页面状态与 Main 外观 | 每个领域只有一个可写状态所有者，Main 保留导航和暂时兼容投影；页面逐个改接状态与回调 | 先迁一个领域的写入者再删旧字段写入；组合投影只读，跨域刷新按同一配置版本发布，避免半新半旧 |
| 播放会话 | 应用范围的朗读/试听状态、AudioTrack、音频焦点、BGM、续读和代际屏障 | [NovelTtsApplication](../../../../app/src/main/java/app/noveltts/NovelTtsApplication.kt) 持有 ViewModelStore 的现状先保留；Activity 销毁不关播放，页面不能自行 shutdown |
| 对象创建 | 主进程懒加载的依赖提供者与入口工厂，每个入口得到自己的合成会话资源 | 不把 EngineManager/MultiSegmentSynthesizer 直接改成全局单例；其 shutdown 会取消任务并关闭引擎。VoiceRegistry 有可变错误/来源结果，也先保持入口隔离 |
| 请求 | 开始时冻结所需合成参数、规则和书籍，后端继续使用现有共享调度 | 旧请求不因 UI 草稿改变重配；停止一个入口不误关另一个入口，参数、截止时间、回落与迟到结果规则不变 |

`:rules` 进程只执行正则，不初始化新容器的磁盘/后端资源；冷启动恢复仍先于配置读取。SharedPreferences 的 UI 镜像是合法呈现需求，目标是消除手工转换与多写入点，而非消灭所有快照。相同 JSON 文件的仓库可在验证无额外可变缓存后复用，但“只有一个构造入口”和“只有一个实例”是两个决定。

### 分节推进及停止条件

以下保留原分节边界和设计约束，供追溯取舍，不是当前执行队列。第 0～5 节及第 6 节旧入口裁剪均已实施，设备证据分别归对应版本。原方案要求的完整矩阵按收口规则不再作为本次结项条件；第 6 节剩余抽取按实际需要进入。

| 小节 | 具体工作与交付 | 进入下一节的条件 |
| --- | --- | --- |
| 0：基线与裁剪清单（已完成本批） | 固定当前源码基线，列出目标符号的调用方、清单/反射/测试及释放方；记录现有保存政策与配置投影。使用假配置建立现状样例 | 将“无静态调用”与“确认可删”分开；筛选、声音入口和 Key 主要交互已验，其余未测范围不冒充已验证基线 |
| 1：纯转换收敛（已实施） | 先抽规则字段编码及共用分组读取；再以明确的存储/外部导入/草稿模式复用字段解码。另一个小改动把备份设置投影与归一化从 Main 移到 data 层，保留导出白名单 | 旧 schema、缺省 ID、缺组、未完成草稿、倍率、定向替换、备份缺字段/显式空值和不导出项与旧实现逐项等价；只有这一节也可单独交付 |
| 2：迁出非播放操作 | 依次迁出规则/书籍保存，再迁备份/阅读方案，最后迁包/缓存；转发直接依托 ForwardController。先保留 Main 方法作为薄转发，UI 暂不全量改签名 | 每个批次的失败保留草稿、过期拒绝、锁内合并、确认及恢复测试通过；恢复文件集合和内存回滚仍由同一事务统筹；禁止只把 Main 复制成第二个大类 |
| 3：状态与刷新收窄 | 一个页面域一个页面域替换 MainUiState 参数；拆出只读 PlaybackUiState 与声音/规则/设置等必要投影。以领域变化/版本驱动刷新，收敛服务页的双向 LaunchedEffect 桥接 | 能用计数测试验证重复观察不引发额外全量加载；声音变更仍通知系统 TTS/HTTP，书籍待分配仍在原有有效时机发生；草稿、筛选、管理返回保持 |
| 4：统一组装 | 用简单工厂集中三个入口的依赖创建与初始化顺序，先不变实例作用域；明确创建、持有、close 三方。每次只迁一个入口 | 三入口计划快照等价，独立取消/销毁、HTTP 重启、系统绑定/解绑和应用重建均通过；不得把统一组装当作已经解决 I-002 的同步 IO |
| 5：播放职责提取 | 把播放句柄、AudioTrack/焦点/BGM、ReadingSession 与续读放到应用范围的播放协作者；以最小不可变请求快照替代 ReadingSession 保存整份 MainUiState | 首段实验与参数冻结保持；实际交付按播放改动范围验证暂停/试听/恢复等路径，完整焦点/后台/旋转/销毁矩阵未测，不把未测写成通过 |
| 6：条件性减法 | 对第 0 节确认无消费者的旧类/整表写入口独立裁剪；PCM、spool/cache、日志存储只在有独立测试边界收益时另开小批次 | 编译和相关回归通过，兼容入口有去留依据；音频舍入或格式接受范围改变属于行为变更，需新提案，不能混入“等价抽取” |

第 0～1 节的 1.2.2 设备结果见[规则字段与备份设置转换](../../implemented/architecture/2026-12-01-rule-codec-and-backup-settings.md)。D-05 源码阶段的 JVM、beta.4 核心播放与身份、beta.6 导航/调节分别见对应实施笔记；后续结果不改写早期批次记录，也不扩大为全场景验收。设备交付按实际改动面执行，不恢复已经取消的历史细碎矩阵，也不把其他长期产品任务扩大成本专项条件。

### 需要保留的细节

- RulesRepository 的旧角色缺 ID 可回落名称，RulesImport 使用导入 ID；草稿可保留空模式/空查找与原始输入。外部单次导入和完整备份的大小、数量限制也不同。共享字段实现时保留这些政策，不强求逐字相同的容器 JSON。
- `saveConfiguredRole` 的新建唯一名称/可用音色验证与 `saveRole` 的新分组、expected 基线各有用途。统一操作必须显式携带入口选项，保存结果应可重新观察；已接受的写入不能因关闭页面或旋转而重复提交。现有行为与希望改善的行为先分别刻画。
- `refreshAll` 并非纯读取：[BookRolesRepository.prepare](../../../../app/src/main/java/app/noveltts/data/config/BookRolesRepository.kt) 会为未绑定人物分配并保存音色，随后还有预览与转发动作。拆刷新不能顺手删掉这些效果，也不能在多个订阅者中重复执行。
- Key 的短期展示状态不得进入共享 MainUiState、保留的 ViewModel 或任何备份；配置锁 → 账号锁顺序、revision/来源/密文摘要校验和后台屏障沿用已实施契约。
- OnlineWav 的严格 PCM16/块完整性、WavAudio 的多位深/浮点/扩展格式兼容，以及 MP3 的平台解码分别保留。三处重采样的舍入和增益顺序尚不等价，不宣称抽出公共函数自然能保持声音一致。

## Alternatives considered

- **一次把 MainViewModel 按页面改成多个 ViewModel**：页面归属直观，能迅速缩小文件；但当前播放由 Application 持有，恢复事务横跨多种数据，直接按页面切分容易制造重复会话和多份真状态。选择先迁业务操作，再逐域迁状态所有权。
- **全局单例 AppContainer 共享所有引擎和合成器**：最直接减少对象与重复组装；但当前关闭合成器会取消其全部工作并关闭引擎，三个入口结束时机不同。先用工厂保留隔离，后续若要共享资源，另行设计租约和所有权证据。
- **把相似 JSON、表单和音频流程做成统一框架**：后续新增字段或入口时改动点少；但导入/存储缺省规则、表单政策、音频接受格式有真实差异。只共享证实等价的部分，暂不引入泛型 CRUD 框架、通用解码器或依赖注入框架。
- **仅按行数拆文件**：风险低、阅读方便，可作为局部整理；但不会减少可写状态所有者或重复契约。本专项以依赖与操作归属验收，行数不设硬指标。

## Acceptance criteria

以下作为后续可选抽取与相关修改时的设计约束；已完成的第 0～5 节与旧入口裁剪不重新进入验收队列。

1. 每个实施小节都能说明删掉哪处重复契约、谁拥有状态/任务/资源、哪些旧行为保持；没有只是换名字的新大类。已实施边界由对应 implemented 笔记维护，不以本篇 proposed 状态否定实际交付。
2. 规则、设置投影各有一处共用字段实现与明确的边界政策。缺省 ID、稳定音色引用、草稿基线、定向替换、配置损坏处理、备份白名单和跨存储恢复不退化。
3. Main 迁出所选领域的具体 IO/转换/事务编排；对应页面只接收所需状态与动作。异步成功、失败、取消和迟到结果有唯一责任方；无额外可写镜像。
4. 三入口共享现有规划/合成算法，工厂保留独立会话与销毁范围，应用播放在 Activity 重建后继续。对合成器/媒体生命周期的改动必须有本批 APK 真机证据。
5. 无静态调用的目标先完成清单、字符串/反射、测试与依赖复核再删除；原版 YAML/旧包解析和 Android 桥接保留。旧应用身份转换与旧组件按用户批准的[精简决定](../../implemented/simplification/2026-12-05-remove-legacy-app-migration.md)移除，本篇不再要求保留旧前缀别名。

### 回归与真机要求

| 范围 | 现有回归入口与需要新增的断言 | 是否需要真机 |
| --- | --- | --- |
| 检查/规划阶段 | 笔记门禁、链接/状态、忽略边界、差异；源码摘要保持 | 仅整理时不需要；实施批次按各节影响构建 |
| 规则/设置纯转换 | RulesRepositoryMigrationTest、RulesImportTest、RuleDraftsTest、DraftBaselineTest、BuiltInRoleSettingsTest、BackupManagerTest、AuditBackupTest；补三种解码政策及字段往返/排除项对照 | 纯函数阶段以 JVM 为主；触及实际偏好迁移、SAF/恢复时需要设备 |
| 规则/书籍/备份操作 | RoleSaveTest、RuleEditorSaveTest、RuleMutationsTest、BookRolesRepositoryTest、BookBackupTest、RestoreDepthTest、OnlineServiceTest、SavedServiceKeyTest；补关闭/旋转后操作结果与注入失败 | 需要验证真实表单、SAF、Keystore、进程中断恢复；Key 使用临时凭据 |
| 状态与目录刷新 | VoiceCatalogTest、VoiceFiltersTest、VoiceCostsTest、目录/覆盖回归；补失效合并、加载失败和迟到结果、局部刷新调用次数 | 需要验证筛选记忆、包/服务往返、草稿、后台/旋转、无障碍 |
| 入口工厂与播放 | BackendSchedulerTest、SynthesisCallbackPumpTest、ForwardLifecycleTest、ForwardPcmCollectorTest、ReadingSnapshotTest、PrefetchSynthesisTest、SynthesisDeadlineTest、EmptySynthesisTest、BookVoiceFallbackTest；按改动补跨入口关闭隔离 | 修改取消、焦点、生命周期、HTTP 重启或续读时验证相应路径；原完整矩阵不恢复为常驻任务，旧 I-004/I-005 场景与长时压力保持原证据范围 |
| 音频/日志的可选抽取 | OnlinePackTest、MimoSpeechTest、DiagnosticsLogSanitizeTest、DiagnosticsLogPersistenceTest；补音频极值、帧数、增益/舍入、预算/取消与畸形输入夹具 | MediaCodec、原生后端、实际声音和文件轮转涉及 Android 时需要；普通文本脱敏可 JVM 验证 |

表中测试名已在本机源码核对，列出不代表整套专项已经执行；第 0～1 节的实际结果见纯转换实施笔记。按[开发手册](../../../../docs/DEVELOPMENT.md#按改动选择回归)定点运行，阶段收敛时才完整回归；设备证据绑定实际 APK 摘要，采用配置备份/恢复与无障碍节点流程。性能收益仅在相同设备、数据、冷/热条件下测量后报告；I-002 已完成启动 IO 与续读顺序的独立验收，不能据此推定后续职责迁移的性能收益。

## 历史笔记检索

检索 proposed、implemented、rejected 的“ViewModel、职责、重复、拆分、状态、凭据、音频、筛选”并核对分类目录，现有 8 篇逐一分类：

- [架构收敛候选](2026-11-30-architecture-convergence.md)：部分重叠，本篇细化 A/B；旧篇保留总体候选与性能测量边界，身份已由实施笔记承接，双方互链，不完全取代。
- [共享筛选](../../implemented/feature/2026-12-01-shared-voice-filters.md)、[声音入口](../../implemented/feature/2026-12-01-sound-entry-and-cost-guidance.md)、[Key 管理](../../implemented/feature/2026-12-01-saved-api-key-management.md)：部分重叠于状态/生命周期，本篇承接拆分约束，互链，原行为与待验范围继续有效。
- [凭据恢复](../../implemented/bug-fix/2026-12-01-online-service-credential-recovery.md)、[MP3 错误分类](../../implemented/bug-fix/2026-12-01-online-mp3-decode-errors.md)：部分重叠于事务和音频边界，互链，禁止职责调整覆盖其决定。
- [交接治理](../../implemented/process/2026-11-30-handoff-note-governance.md)、[听者归属](../../implemented/bug-fix/2026-12-01-heard-voice-attribution.md)：不承载运行时职责收敛决定，分类为无关，保持原样。

没有完全吸收、过时提案或需要归档的笔记。分节落地时只将对应已实施决定移入 implemented；若仍有未落地部分，拆出独立笔记并互链，不把整份专项提前标成 implemented。

## Risks

拆分期间会短暂保留 Main 转发层和投影，维护成本先增加；只有调用者迁完、旧写入点移除才算完成该边界。变化范围较大的 UI、播放和恢复流程必须逐步对照，否则可能把原有未验行为与新回归混在一起。

共享实例会改变线程、取消和关闭范围；抽状态会改变草稿与操作结果的寿命；统一解码可能抹去兼容缺省；把刷新视为纯读取会丢失人物首次配音；音频舍入统一可能改变输出。静态扫描不能证明设备性能、反射不可达或所有平台行为。遇到不能保持既有行为的差异，先缩小改动或作为新行为提案，不以代码减少为由跳过证据。
