# Agent Note: 基于仓库内置规则的可编辑说话人识别词表

Status: implemented

## Problem

[角色识别与说话人归属引擎重构](../architecture/2026-12-11-character-recognition-architecture-redesign.md)在 [SpeechCues.kt](../../../../app/src/main/java/app/noveltts/domain/SpeechCues.kt)、[SpeakerEvidence.kt](../../../../app/src/main/java/app/noveltts/domain/SpeakerEvidence.kt) 与 [CharacterDiscovery.kt](../../../../app/src/main/java/app/noveltts/domain/CharacterDiscovery.kt) 中沉淀了经过回归验证的五类中文识别词表，但全部写死在源码中，用户无法按小说题材（如现代网聊「打字道」「私聊道」、仙侠「传音道」「识海」「执事」「公屏」）补充、切换、备份或一键还原。若采用整表拷贝 300+ 内置简繁体词条进用户配置的做法，会锁死后续内置规则升级、制造冗长难改的移动端长串，且容易因单字禁令误杀正常中文词。

## Decision

采用**「仓库内置规则为基座 + 用户轻量增量叠层（Base + Overlay）」**，延续 [全局性别提示规则](2026-12-08-gender-hint-rules.md) 的内置分层范式：

### 1. 五组词表与仓库内置基座一一对齐（[SpeechCues.kt](../../../../app/src/main/java/app/noveltts/domain/SpeechCues.kt)、[SpeakerCues.kt](../../../../app/src/main/java/app/noveltts/domain/SpeakerCues.kt)）

| 分组键 | 界面名称 | 仓库内置基座 | 生效范围 |
| --- | --- | --- | --- |
| `SPEECH_VERBS` | 说话动词 | `SpeechCues.DEFAULT_SPEECH_VERBS` | `SpeakerEvidence.explicit`、`SpeechCues.isInlineQuote`、`CharacterDiscovery` 共用 |
| `MANNER_MODIFIERS` | 动作与情绪修饰 | `SpeechCues.DEFAULT_MANNER_MODIFIERS` + `CharacterDiscovery.DEFAULT_MANNER_WORDS` | 归属器修饰链、`validSpeakerTail` 与候选修饰剥离统一生效；单独出现不等于开口 |
| `SELF_POSSESSIVES` | 本人身心与声音 | `SpeechCues.DEFAULT_SELF_POSSESSIVES` | 放行 `X的<自身词>`，继续拦截他人关系所有格 |
| `TITLES` | 称谓与职业头衔 | `OCCUPATION_TITLES`、`TITLE_SUFFIXES`、`LEADING_APPOSITIVES` | `collapseAppositives` 同位语合并与候选称谓剥离 / S 档具名称谓识别 |
| `CROWD_CUES` | 群像与场景重置 | `SpeechCues.DEFAULT_CROWD_CUES` | 纯旁白与跨段承接重置，并禁止入表为人物候选 |

- 所有句法守卫（否定、转述、听者、宾语、人物冲突）留在 `SpeakerEvidence` 引擎代码中，不开放用户正则；否定与转述守卫对全部生效的说话动词统一执行。

### 2. 轻量增量叠层、精准校验与跨入口同步

- `CueGroupPatch(includeBuiltin, added, removed)` 仅保存用户增量（单组上限 300 词，每词 1–12 个汉字/字母，支持 `|`、顿号、逗号或换行批量解析）；内置词表常驻代码，版本升级自动惠及开启 `includeBuiltin` 的自定义方案。
- 校验采用精确停用词与多字否定前缀拦截，拦截纯语法虚词/否定词/代词/他人关系名词本身，同时放行合法中文合成词（如 `请求道`、`叫喊道`、`打听道`、`对答道`、`没好气`）。
- 方案存放在 `book-roles.json` 顶层可选 `speakerCues`（schema 1 兼容，上限 20 套，旧备份缺字段保留本机方案；单套导入/导出使用 `format: "noveltts-speaker-cues-2"`）。
- 应用内朗读、系统 TTS、HTTP 转发与 `CharacterDiscovery` 共享同一 `CueProfile` 快照，轻量 `CueWords` 经 `RuleWork` / `RuleWire` 传入 `:rules` 子进程；`DialogueSessionMemory.rolesDigest` 纳入词表指纹并在切换/保存生效方案时立即清空会话记忆。

### 3. 移动端界面与实时试测（[SpeakerCuesPage.kt](../../../../app/src/main/java/app/noveltts/ui/books/SpeakerCuesPage.kt)、[BookRolesPage.kt](../../../../app/src/main/java/app/noveltts/ui/books/BookRolesPage.kt)）

- 入口归位于角色页既有「规则配置」分组（「性别提示规则」下方），无孤立单行卡片；「仅使用全局角色」模式下与「性别提示规则」同属「全局识别与提示」分组。
- 方案列表页（`RoleDetailPage.SPEAKER_CUES`）支持一键非破坏性「一键恢复内置默认」（保留全部自定义方案），并对每套方案（含未激活项）直接提供切换与 `⋯` 菜单（编辑 / 复制 / 导出 JSON / 删除）。
- 方案编辑页（`RoleDetailPage.SPEAKER_CUE_EDITOR`）纳入统一 `PageDestination` 推送栈：单顶栏「返回 / 保存」，系统返回与顶栏 `←` 均触发未保存修改放弃确认；组内主视图聚焦补充词输入与芯片管理，内置词参考与屏蔽默认折叠且支持搜索；底部提供使用未保存草稿纯本地运行的「实时试测」沙盒。

## 历史决策审计与关联

- **扩展并互链**：[角色识别与说话人归属引擎重构](../architecture/2026-12-11-character-recognition-architecture-redesign.md) — 在原有内置词表基座上叠加增量定制层，保留全部内置精准守卫。
- **沿用范式**：[全局性别提示规则](2026-12-08-gender-hint-rules.md) 与 [Apple 风格视觉语言、页面层级与交互重构](2026-12-12-apple-style-ui-ia-and-interaction-redesign.md)。
- **协同不冲突**：[中文「他 / 她」代词归属词界修复与优先级收紧](../architecture/2026-12-13-chinese-pronoun-attribution-and-voice-hints.md) 负责代词边界，本功能不开放代词消解规则编辑。

## Alternatives considered

- **整表复制 300+ 内置简繁体词条到每套用户方案**：无需区分 `added`/`removed`，但冻结了内置词表升级、让手机端编辑陷入 2,500+ 字拼接长串并放大 `:rules` IPC 载荷，故不采纳。
- **把 `selfPossessive` 拆成「心理 / 身体 / 声音」三组凑五组**：遗漏仓库真实写死的称谓头衔与群像场景词表，且人为制造多余分组切换，故不采纳。
- **开放用户自定义正则**：热路径回溯与击穿否定/听者守卫的风险过高，故保持字面词叠层 + 引擎固定守卫。

## Verification

- `SpeakerAttributionTest` 验证五组叠层全链路生效（`打字道` / `请求道` / `叫喊道` / `敲键盘` / `没好气` / `识海` / `执事` / `公屏`）、屏蔽单个内置词（`曰`）、否定与听者冲突拦截及短时会话摘要变化；`CharacterDiscoveryTest` 验证修饰剥离、称谓同位语与 S 档转正、群像词拦截；`RuleWireTest` 验证轻量 `CueWords` 往返；`BookRolesRepositoryTest` 验证 JSON 往返、旧备份保留本机方案、单套导出导入及停用词/合法词校验；`UiStateAndNavigationTest` 验证列表页与编辑页推送返回栈。
- 2026-12-13 执行 `.\gradlew.bat --console=plain :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleDebug` 全部通过（61 套件 / 445 项 JVM 单测：444 通过、1 项显式本机替换评估跳过、0 失败；零主代码告警）。实体设备窄屏、大字体与 TalkBack 验收待获授权后补齐。

## Consequences

- **收益**：用户可轻量补充并分享任意题材的五类识别词、随时一键恢复默认且不损失未来内置规则升级；实时试测与单顶栏返回保护大幅降低误改成本；`:rules` 传输与配置文件体积保持极小。
- **代价与边界**：若用户手动屏蔽高频内置动词（如 `说`、`道`）或关闭 `includeBuiltin`，对话将退回默认音色；界面已将内置词开关与屏蔽折叠收纳，并提供单组及全局一键恢复默认兜底。`book-roles.json` 的 JSON 深度检查上限由 6 调至 8 以承载嵌套增量对象。
