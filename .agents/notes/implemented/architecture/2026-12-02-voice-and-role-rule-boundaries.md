# Agent Note: 统一三入口旁白并明确书籍与全局角色职责边界

Status: implemented

## Problem

多套音色与角色配置在运行期存在隐性覆盖，导致用户修改工作台旁白或关闭全局角色后仍听到非预期音色：

1. **系统 TTS 旁白被旧默认音色劫持**：`MultiTtsService.onGetDefaultVoiceNameFor` 只检查 `settings.systemVoice`，为空时直接返回按离线优先排序的第一个中文音色（如云希）；外部阅读器把该音色写入 `request.voiceName` 回传后，`prepareRequest` 将 `request.voiceName` 排在 `config.narratorVoice` 之前，导致工作台旁白在外部阅读器里失效。
2. **书籍模式与全局角色叠加混跑**：选中当前书籍后，`BookRoleProfile.withRules` 仍把抽屉里启用的全局角色拼入匹配列表；用户以为书籍页已完全接管角色，却被后台全局角色规则抢走对话配音。
3. **更换声音池后缺少一键重配与自动采用能力**：将声音池从旧音源切换到新音源后，已有 `POOL` 模式人物仍绑定旧音色只能逐条修改；发现的新人物也必须逐条手工确认才会进入人物表。

## Decision

[配音偏好界面](../feature/2026-12-08-voice-preference-interface.md)已在本书首次分配和显式重配时应用人工偏好，未指定或缺同类时仍从当前可用池选声；它保留本篇的成功后采用、人工绑定与临时回落边界。[自动配音提案](../../proposed/feature/2026-12-08-voice-pool-defaults-and-gender-rules.md)继续持有尚未实施的规则及全局自动分配。

明确每一类音色与角色规则的**唯一职责与隔离边界**，消除隐性跨层覆盖：

| 规则 / 配置 | 唯一职责 | 隔离与覆盖边界 |
| --- | --- | --- |
| 工作台「旁白」(`narratorVoice`) | 默认旁白音色 | 应用内与系统 TTS 优先采用；HTTP 未指定 `voice` 时采用，显式 `voice` 仍按既有协议覆盖。系统阅读器的旧 `request.voiceName` 与 `systemVoice` 不再覆盖可用旁白；未选书时旧式角色规则仍可匹配旁白 |
| 工作台「默认对话」(`dialogueVoice`) | 未命中人物/角色的对话及回落音色 | 不覆盖已匹配到的书籍人物或全局角色 |
| 系统 TTS 兜底音色 (`systemVoice`) | 保留历史配置、方案与备份兼容字段 | 仅在 `narratorVoice` 未配置或不可用时作为系统 TTS 兜底；`onGetDefaultVoiceNameFor` 与 `onGetLanguage` 均优先跟随 `narratorVoice` |
| 书籍角色模式（已选定当前书籍） | 独占对话角色归属（本书人物 + 本书声音池） | `BookRoleProfile.withRules` 仅输出本书人物规则，**完全隔离抽屉全局角色**，不混入 `global.items` |
| 全局角色模式（未选定书籍） | 抽屉里的全局规则负责匹配；AUTO 只判断对话，旧式规则可按 `onlyDialogue` 扩展到旁白 | 仅在未选书时生效；一旦选定书籍自动让位 |
| 声音池一键重配 | 用户主动按当前可用声音池重新分配所有 `POOL` 模式人物 | 仅重配 `POOL` 人物，保留 `FIXED` 手动指定与 `DEFAULT` 跟随默认人物；普通编辑声音池仍保持不自动洗掉旧绑定 |
| 发现新人物与自动加入 | 按书独立控制候选收集与可选自动加入 | `discoverCharacters=true` 且 `autoAdoptCharacters=false` 时进入「待确认」；两个开关同时开启时，应用整篇播放完成、系统成功交付、HTTP 合成成功后直接以 `POOL` 模式加入 `characters` 并分配当前可用池音色，后续新计划才采用，已忽略或删除过的称呼不自动重生 |
| 替换规则 (`replacements`) | 文本预处理与多音字替换 | 不直接指定音色；全文替换先于归属，可能改变姓名/引号等证据，角色定向替换在归属之后 |

### 关键实现与兼容

- [NovelTtsService](../../../../app/src/main/java/app/noveltts/service/NovelTtsService.kt)：`onGetDefaultVoiceNameFor` 和 `onGetLanguage` 优先读取 `settings.narratorVoice`；`prepareRequest` 将 `config.narratorVoice` 置于 `request.voiceName` 和 `config.systemVoice` 之前；完成回调传入当前可用音色 ID 集合以支持自动加入分配。
- [BookRoles](../../../../app/src/main/java/app/noveltts/domain/BookRoles.kt)、[BookLibraryJson](../../../../app/src/main/java/app/noveltts/data/config/BookLibraryJson.kt) 与 [BookRolesRepository](../../../../app/src/main/java/app/noveltts/data/config/BookRolesRepository.kt)：新增可选布尔字段 `autoAdoptCharacters`（旧配置缺失默认 `false`，保持 schema 1 向后兼容）；`withRules` 只返回本书合成组与本书人物；新增显式 `reassignPoolCharacters`；`recordCandidates` 接受 `usableIds` 并在开启自动加入时直接入表分配。
- [BookRolesPage](../../../../app/src/main/java/app/noveltts/ui/books/BookRolesPage.kt)、[WorkbenchPage](../../../../app/src/main/java/app/noveltts/ui/workbench/WorkbenchPage.kt) 与 [SettingsSections](../../../../app/src/main/java/app/noveltts/ui/settings/SettingsSections.kt)：在角色页顶部直接展示当前生效旁白/对话/隔离状态，提供「自动加入人物并配音」子开关与「按池重配人物」二次确认操作；设置页明确标注系统 TTS 兜底音色优先跟随工作台旁白；工作台明确标注全局自定义角色在选书时已隔离。

## Related decisions

- 本篇书籍/全局互斥部分由[统一角色入口与跨书复用](../../implemented/architecture/2026-12-03-unified-role-workspace.md)的新决定取代；`autoAdoptCharacters` 自动加入门控由[角色识别与说话人归属引擎重构](2026-12-11-character-recognition-architecture-redesign.md)细化为两阶段分级证据转正；下文保留原决定及其验证范围，系统旁白、重配与回落不改绑决定继续有效。

- [角色配置与预览收敛](../../rejected/architecture/2026-12-03-role-configuration-convergence.md)部分重叠：提出时沿用本篇隔离与绑定决定，其互斥入口方案现由上述统一角色决定部分取代；剩余替换预览调整未实施。本篇对 HTTP 显式音色与替换顺序的描述按源码校正，不表示修改协议或执行顺序。
- [按书收集人物候选](../../implemented/feature/2026-12-01-book-character-candidates.md)部分重叠：本篇沿用其提取规则、忽略列表与版本检查，在其基础上增加可选的「自动加入人物并配音」开关（默认关闭，保留原待确认模式）；双方互链。
- [声音筛选、额度保护与在线参数](../../implemented/feature/2026-12-02-sound-filter-budget-and-online-params.md)部分重叠：共同面向日常听书配置清晰度，本篇负责音色与角色规则的层级边界；双方互链。
- [禁止过度防御式问题修复](../process/2026-12-02-avoid-over-defensive-issue-fixing.md)约束测试范围：聚焦旁白归属、书籍/全局隔离、声音池重配与自动加入的直接回归，不展开无关矩阵。

## Alternatives considered

- **在书籍模式下保留全局角色叠加，仅在界面增加文字提醒**：保留旧行为兼容性，避免修改已有单测；但两套角色同时生效本质上仍会造成“已选书并配置好声音池却仍跳出旧全局音色”的困扰，因此彻底改为“选书独占本书人物，未选书用全局角色”的清晰互斥边界。
- **保留外部阅读器 `request.voiceName` 高于工作台旁白，只改 `onGetDefaultVoiceNameFor` 回落**：允许外部阅读器按音色覆盖旁白；但实际阅读器普遍会持久化缓存第一次拿到的系统默认音色，一旦缓存了离线音色就会永久架空应用内工作台旁白，因此改为始终优先使用工作台 `narratorVoice`。
- **修改声音池时自动重配全部已有 `POOL` 人物**：少点一次按钮；但会违背“固定绑定不因调整声音池顺序或增减池音色而意外变声”的产品约束，因此提供带二次确认的显式「按池重配人物」按钮。

## Verification

- 2026-12-02 执行 `:app:testDebugUnitTest :app:assembleDebug` 通过：**81 套件 / 635 项 JVM 测试全绿**（0 失败、0 错误、0 跳过），覆盖 `BookRolesTest`（选书隔离全局角色、`reassignPoolCharacters` 仅重配池人物）、`SpeakerAttributionTest`（选书别名与全局角色隔离）与 `CharacterCandidatesTest`（`autoAdoptCharacters` 自动加入人物并分配声音池及删除忽略）。
- 2026-12-02 在 Xiaomi M2102J2SC / Android 13 保留数据安装最新 Debug APK（核对本地包与设备 `base.apk` 摘要一致），通过 `UiProbe` 无障碍（零截图）验证工作台隔离提示、书籍角色页「当前生效规则（互不覆盖）」卡片与「按池重配人物」入口，且用户当前配置保持不变。外部阅读器连续跨章朗读与自动加入新人物的实际体验交由用户日常使用核验。

## Consequences

**收益**：系统 TTS 不再用阅读器缓存的旧默认音色覆盖可用的工作台旁白；HTTP 保留显式请求音色的既有契约，未指定时使用工作台旁白。选书后角色规则完全收敛到本书人物与声音池，不再被抽屉全局角色干扰；换音源后可一键重配池人物，也可按需开启新人物自动加入配音。

**代价与边界**：依赖“在选书同时用全局角色规则兜底配角”的旧用法不再自动生效，若需要全局通用配角需在书内维护或切回全局角色模式；外部阅读器主动在自身设置里切换单个系统音色覆盖 NovelTTS 旁白的能力让位于工作台旁白统一控制；开启「自动加入人物并配音」可能把个别误识别称呼直接写入人物表，需要通过删除人物（自动加入忽略列表）纠偏。
