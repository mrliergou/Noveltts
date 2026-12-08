# Agent Note: 收敛角色配置的生效范围与预览职责

Status: rejected — 互斥角色入口方案已被统一角色工作区取代，零散预览候选不再常驻提案目录

## Problem

用户反馈应用内全局角色与配音约束冗杂。2026-12-03 在 `c69cfb1` 基线上核对当前文档、三入口、角色规划、编辑与持久化调用链后，确认书籍模式已经隔离全局角色；剩余复杂度主要来自配置入口、规则测试与实际生效范围表达不同，以及旧文档仍描述已经取消的叠加关系。本提案规划后续收敛，不表示产品代码已修改或已完成新的设备验收。

### 项目结构与本轮边界

| 层次 | 当前职责 | 对本轮的约束 |
| --- | --- | --- |
| 应用、系统 TTS、HTTP | AppPlaybackController、NovelTtsService、EngineForwardBackend 各自捕获配置并持有合成会话 | 共用规划算法，但入口音色和倍率来源有区别；不能把共用链路写成入口参数完全相同 |
| 文本规划 | SynthesisPlanBuilder → TextPipeline → SpeakerAttributor / SpeakerEvidence；用户正则经 RuleRuntime 在独立进程执行 | 优先复用现有规划器；预览不能另写一套归属算法 |
| 长期角色 | SettingsStore 管默认声音；RulesRepository 管全局规则；BookRolesRepository 管按书人物、候选和绑定 | 三类存储有各自意义；临时回落不得改写长期绑定 |
| 编辑与方案 | 工作台简易角色面板和规则页高级编辑器操作同一组全局规则；阅读方案保存设置与启用分组 | 简易/高级入口政策不同，不能仅因字段相似合成万能编辑器；阅读方案不等于书籍 |
| 音源与播放 | 包和独立服务经 VoiceRegistry 汇合；MultiSegmentSynthesizer 共用调度、缓存和后端，应用内另有 AudioTrack / 续读 | 保留稳定音色 ID、独立取消和播放生命周期；本轮不改后端或音频算法 |
| 备份与验证 | JSON / SharedPreferences、配置锁、版本校验与恢复事务；JVM 和设备证据分开 | 角色入口调整不应触发存储迁移；如后续触及写入，验证对应持久化边界 |

### 已确认的交叉点

| 现状与源码依据 | 实际含义 |
| --- | --- |
| [BookRoleProfile.withRules](../../../../app/src/main/java/app/noveltts/domain/BookRoles.kt) 已只输出本书人物，但仍接受未使用的 `global` 参数；[架构文档](../../../../docs/ARCHITECTURE.md)曾同时描述完全隔离与保留剩余全局规则 | 行为已互斥，接口与文档却暗示合并；应消除误导，不能重新实现一次隔离 |
| [WorkbenchPage](../../../../app/src/main/java/app/noveltts/ui/workbench/WorkbenchPage.kt)选书后仍提供“添加全局角色”和可展开编辑的全局卡片；[RolesPage](../../../../app/src/main/java/app/noveltts/ui/rules/RolesPage.kt)标题仍为“角色规则”，没有当前书籍范围提示 | “已启用”只表示规则本身启用，不等于当前书籍下生效；保存了规则也可能完全不参与本次朗读 |
| [MainViewModel.testRoleMatch / testReplacements](../../../../app/src/main/java/app/noveltts/ui/MainViewModel.kt)均使用全局角色；前者不传 `book`，后者直接调用 TextPipeline 且未传当前无归属策略 | 编辑器测试与工作台实际预览语境不同。隔离测试本身有用，但必须标明范围；不能将测试命中当作当前书籍会命中 |
| [TextPipeline.activeRoles](../../../../app/src/main/java/app/noveltts/domain/TextPipeline.kt)先按优先级、再分组顺序、再条目顺序排序，随后分成 AUTO 与旧式匹配；AUTO 成功后不再执行旧式匹配 | 规则页“组内按优先级”不准确；高优先级旧式规则也不会压过已经确定的 AUTO。AUTO 同名歧义不能靠调高优先级强选人物 |
| [NovelTtsService.prepareRequest](../../../../app/src/main/java/app/noveltts/service/NovelTtsService.kt)优先工作台旁白，而 [EngineForwardBackend.synthesize](../../../../app/src/main/java/app/noveltts/forward/ForwardServer.kt)优先显式 HTTP `voice` | HTTP 覆盖是现有公开协议，不是书籍/全局隔离失效；“三入口旁白完全统一”省略了协议例外 |
| [RuleEditorSheet](../../../../app/src/main/java/app/noveltts/ui/rules/RuleEditorSheet.kt)与 [ReplacementsPage](../../../../app/src/main/java/app/noveltts/ui/rules/ReplacementsPage.kt)只从 `state.roles` 选取/判断目标；规划器可以消费 `book:<bookId>:<characterId>` | 书籍人物定向替换的底层身份与编辑入口未贯通；另一模式下不存在于有效集合的目标会被报告为缺失，需区别“当前模式不参与”和真实删除 |
| TextPipeline 的全文替换发生在归属前，旁白/对话替换发生在归属后，指定角色替换发生在选定角色后 | 替换不直接分配声音，但全文替换可以改变姓名、引号和后续归属证据；不能宣称替换与归属互不影响 |

另有两项容易混淆但不宜顺手改变的现状：默认对话倍率用于未命中角色的片段；书籍人物即使选择“跟随默认对话”，目前仍以临时 RoleRule 的中性倍率匹配，只跟随音色。来源语速已在 VoiceRegistry 折入音色默认速度，合成器不能再次乘入。上述均是源码事实，尚不据此认定用户听感故障。

## Proposal

本篇互斥模式与分散入口方案由用户明确选择的[统一角色入口与跨书复用](../../implemented/architecture/2026-12-03-unified-role-workspace.md)部分取代。下文保留提出时的方案理由；替换预览与按书定向替换仍未实施，不作为本次入口统一的完成条件。

### 用生效范围组织配置

保留“选书只用本书人物，未选书才用全局角色”。面向用户固定为三个层次：

1. **默认声音**：旁白、未识别对话及其各自倍率；与全局人物列表分开呈现。
2. **当前人物来源**：当前书籍或全局角色，两者互斥。工作台主操作跟随当前模式，选书时进入本书人物管理；全局规则在明确命名的入口管理，并显示“当前书籍下不参与朗读”。
3. **高级文本规则**：全局角色的匹配方式/排序与替换规则。保留现有规则和高级能力，不自动迁移到书籍，也不自动修改启用状态。

展示应回答“当前是哪本书、这条规则是否参与、最终使用哪个声音”。优先复用现有数据和页面，只读摘要按当前配置计算，不新增另一份可写的“生效角色库”。暂停的旧朗读继续使用冻结计划，摘要须与当前编辑配置区分，不能暗示旧音频会立即重配。

### 把规则测试与当前朗读预览分清

保留全局角色编辑器的草稿隔离测试，明确标为“全局规则测试”，提示当前选书不会采用该结果；不在后台切换当前书籍。当前朗读效果以已有工作台预览为准。

替换规则测试应复用 SynthesisPlanBuilder，携带当前书籍、已选无归属策略和当前规则快照，只把正在编辑的替换规则以草稿叠加。测试不调用 `prepare` / 候选记录等写入操作，也不把预览结果持久化为人物绑定。单条测试与全部已保存规则一起测试的差异继续显式保留。

本轮优先把定向替换的范围提示说清。新增书籍人物目标选择属于后续功能：只有实际需要按书纠正发音时，再在既有 `targetRoleId` 上补齐选择与校验，保留全局规则引用和已删除目标，不另建替换文件或自动按名字重绑。

### 收敛实现，保持兼容契约

- 清除 `withRules` 未使用的全局参数，并使用能表达“转换本书人物规则”的接口名称；同步调用者与既有测试，保持结果相同。
- 只在实际修改触及两条保存路径时，复用 RulesRepository / RuleMutations 已有校验与提交逻辑，保留简易编辑器的名称/音色约束和高级草稿政策，不以本提案启动整个 MainViewModel 拆分。
- 默认声音的入口选择与参数来源由入口适配负责，共用规划器负责最终可用音色、角色归属和回落。保留 HTTP 显式 `voice`、系统 TTS 请求倍率和 HTTP 请求倍率；不新增“统一优先级”开关，也不删除兼容用 `systemVoice`。
- 继续保留角色 ID、音色后缀及旧 ID 兼容、规则 schema 2、书库 schema 1、SharedPreferences、固定绑定及人工修正。自动加入只影响后续新计划，不追溯改变本次已完成的音频。

近期执行顺序由本机计划维护，本篇只维护设计理由和验收边界。

## Existing decisions

检索活跃笔记中的“全局角色、角色规则、旁白、替换、职责、重复、倍率”，并核对 proposed / implemented 分类。当前没有 rejected 目录，也没有需要完全取代或归档的笔记。

- **部分重叠，互链**：[规则边界](../../implemented/architecture/2026-12-02-voice-and-role-rule-boundaries.md)保留已实施的隔离、系统旁白、重配及自动加入决定；本篇修正其入口解释并提出 UI/预览收敛。[状态职责专项](2026-12-01-state-ownership-and-duplication.md)保留大范围拆分候选，本篇只限定角色配置相关的切口。
- **行为依据，不取代**：[候选发现](../../implemented/feature/2026-12-01-book-character-candidates.md)保留成功后记录与人工纠错；[声音参数](../../implemented/feature/2026-12-02-sound-filter-budget-and-online-params.md)保留来源倍率与服务能力；[共享筛选](../../implemented/feature/2026-12-01-shared-voice-filters.md)保留选择与绑定分离；[字段编解码](../../implemented/architecture/2026-12-01-rule-codec-and-backup-settings.md)保留存储/导入/草稿差异。
- **约束依据，不另立决定**：[后台加载与续读](../../implemented/architecture/2026-12-01-background-loading-and-reading-writes.md)、[弹层稳定性](../../implemented/bug-fix/2026-12-01-bottom-sheet-stability.md)、[交接治理](../../implemented/process/2026-11-30-handoff-note-governance.md)、[按原需求收口](../../implemented/process/2026-12-01-issue-scope-and-user-feedback.md)、[避免过度防御](../../implemented/process/2026-12-02-avoid-over-defensive-issue-fixing.md)继续有效。
- **无直接改动关系**：长期架构候选中的标识迁移、设备压力与播放边界、在线凭据恢复、MP3 错误分类、已保存 Key 管理、声音入口与费用说明；本轮不扩展这些专项。

## Alternatives considered

- **把书籍人物和全局规则合成一张带优先级的列表**：编辑入口最少，也能复用跨书配角；但重新引入已被实际体验否定的跨书抢声，还需迁移身份、替换引用与备份。保留互斥模式，只统一解释与必要的公共操作。
- **删除全局角色，仅保留按书人物**：用户心智最简单；但会丢失未建书场景、旧式正则、轮转和已有导入规则，超出本轮规划目标。保留能力，降低其在书籍模式下的干扰。
- **只增加帮助文字**：变更小，能立即补充 HTTP 例外；但无法解决测试语境差异和工作台主操作仍指向非当前模式的问题。因此先修事实，再做有边界的入口与预览调整。
- **按页面全面拆 ViewModel 并建立统一规则管理器**：代码归属看起来整齐；但没有直接消除哪些规则生效的歧义，还可能复制状态和改变会话生命周期。本轮只复用现有规划及数据层，不先建框架。

## Acceptance criteria

1. 从工作台、书籍页或全局规则页均能判断当前模式；书籍模式主操作管理本书人物，全局规则仍可显式管理且不被偷偷启停。取消选书后原全局规则恢复参与。
2. 草稿隔离测试明确标注全局范围；当前朗读预览与替换测试在同一配置下使用相同的有效人物与无归属策略，预览不写人物、候选或绑定。
3. 旧式规则排序说明符合“优先级 → 分组顺序 → 条目顺序”，并说明 AUTO 归属先于旧式补缺。同名 AUTO 歧义不被描述成调优先级即可解决。
4. 应用/系统/HTTP 入口优先级和请求倍率有明确说明；HTTP 显式 `voice` 的协议保持。当前缺声回落、人物固定绑定、旧规则导入及定向替换 ID 不变。
5. 复用已有 BookRolesTest、SpeakerAttributionTest、BuiltInRoleSettingsTest、RoleSaveTest、CharacterCandidatesTest 等与实际改动相关的回归；仅对现有测试无法捕捉的预览语境差异补回归，不穷举与本需求无关的矩阵。UI 修改安排编译及对应无障碍流程，安装仍依据会话授权。
6. 每个批次完成自己的边界即收口；本轮调研只验证文档、链接、状态与忽略规则，不构建 APK、不复用旧 JVM 数量冒充新执行，也不把候选方向登记成新故障。

## Risks

入口调整会改变用户寻找全局规则的位置，需要保留明确入口和已有草稿。替换预览改为当前模式后，原本仅在全局测试中命中的规则可能不再显示结果，这是范围纠正，必须解释原因。

仅凭源码不能证明用户实际配置下的听感或误识别频率。本轮不改变 INHERIT 默认策略、不自动重配人物、不扩大自动加入范围，也不承诺解决代词、跨请求或整本扫描。若用户需要全局规则同时参与书籍、默认对话倍率传给所有人物，或 HTTP 不再覆盖旁白，应作为明确的行为变更另行权衡，不能夹带在简化中。
