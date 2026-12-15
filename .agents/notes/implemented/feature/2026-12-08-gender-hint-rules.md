# Agent Note: 全局性别提示规则与默认兜底词表

Status: implemented

## Problem

仅靠人工逐个选择人物的男声/女声偏好，在新建或自动发现人物较多时操作负担明显；而如果直接把所有弱姓名特征或正文上下文扫进默认配置，又可能带来误判或额外的正文扫描/存储复杂度。项目需要一套全局统一、默认即可用的兜底性别提示规则，同时允许用户用普通关键词或正则表达式自定义规则，并严格保持“只提示、不改已有声音绑定、不覆盖人工偏好”的边界。

## Decision

### 规则结构与默认兜底词表

- 性别提示规则采用**全局唯一规则列表**（`GenderHintSet`），同时作用于本书人物与全局角色；不再按书籍拆分独立性别规则，多条规则按列表顺序**首条命中即止**。
- `GenderHintRule` 独立于正文替换与说话人归属规则，包含 `id`、`name`、`pattern`、`preference`（仅 `MALE` / `FEMALE`）、`matchMode`（`CONTAINS` / `LITERAL_EXACT` / `PREFIX` / `SUFFIX` / `REGEX`）、`enabled` 与 `sortIndex`。普通关键词模式支持半角 `|` 或全角 `｜` 分隔多个词条；正则模式在 `:rules` 子进程校验与执行。
- 求值优先级固定为：**人工偏好（`VoicePreference.MALE / FEMALE / ANY`） > 用户自定义启用规则（按 `sortIndex` 顺序首条命中） > 内置默认兜底规则（`builtinEnabled`，默认开启） > 未指定**。
- 内置默认兜底规则（`GenderHintBuiltin`，`默认 · 显性称谓与强名部用字`）分两步求值，冲突时不猜测：
  1. **显性称谓优先**：先跨人物名称与全部别名检查男/女称谓；其中女性复合称谓（如 `公主`、`郡主`、`王妃`、`皇后`、`太后`、`女皇`、`伯爵夫人` 等）先于男性词根匹配，并排除 `徒弟`、`老师`、`宗主` 等中性词；跨别名同时命中男女称谓时取消提示。
  2. **去姓氏强特征名部用字兜底**：仅在称谓未命中时，对 2–4 字纯中文姓名剥离常见双字复姓或首字单姓（避免 `姜`、`姬`、`姚` 等姓氏误伤），检查极强区分度名部字集（剔除 `雪/月/明/华/清/文/凯/兰` 等跨性别或音译高发字）；名部或别名之间同时命中男用字与女用字时自动作废。

### 运行边界、存储与界面

- **仅作建议与首次池分配参考**：规则建议不写入 `BookCharacter.voicePreference` 或 `RoleRule.voicePreference`。`BookRoleProfile.assignPending` 与 `reassignPoolCharacters` 仅对 `voiceMode == POOL`、`voiceId` 为空且人工偏好为 `UNSPECIFIED` 的人物采纳规则建议；修改、启停或恢复规则只刷新建议展示与后续首次分配，绝不改写任何已绑定音色或覆盖人工偏好。
- **全局角色安全提取**：`GenderHintMatcher.roleTargetNames` 对 `LITERAL_EXACT` 或可由 `RoleAliases.decode` 还原的纯称呼全局角色提取目标名；无法还原的复杂正则规则返回空列表，不把规则展示名称或正则源码当人名猜测。
- **隔离执行与后台计算**：用户 `REGEX` 规则通过 `RuleRuntime` / `RuleWire` 派发至 `:rules` 子进程批量求值（`genderBatch`）与校验（`genderRule`）；不含启用正则规则时直接本地求值。`MainViewModel` 在后台线程预计算 `bookCharacterHints` 与 `globalRoleHints`，不在 Compose 主线程执行正则。
- **持久化与备份**：`RulesRepository` 在配置锁内以 `gender-hints.json`（schema 1）原子读写用户规则与 `builtinEnabled`，缺失时默认启用内置兜底规则，损坏时保留 `.corrupt` 并拒绝静默覆盖；`BackupManager` schema 2 通过可选 `genderHints` 字段参与导出、预览与合并还原（`REPLACE_ALL` / `SKIP` / `OVERWRITE`）。
- **界面入口与测试**：角色管理页（`BookRolesPage`）提供全局统一的「性别提示规则」入口，在 `GenderHintRulesSheet` 内同弹层切换列表与编辑，内置即时名称测试框、默认兜底开关/恢复默认及内置范围说明。人物/角色列表与编辑器区分展示 `手动`、`规则建议` 与 `未指定`，并在选声排序与池重配预览中沿用有效偏好；未指定时点击偏好选项即转为人工偏好，有规则建议时提供「恢复规则建议」。

## Related decisions

按 性别、配音偏好、规则、GenderHint、RuleRuntime 检索活跃及 rejected 笔记：

- 与[配音偏好界面](2026-12-08-voice-preference-interface.md)共同构成人物偏好的手动与默认规则闭环，双方保留人工优先、偏好与绑定分离、缺同类继续分配边界；后续[真机交互精简与识别入口收敛](2026-12-13-ui-ergonomics-and-open-model-selection.md)已拆除本篇原 92% 底部抽屉载体，将其并入统一 L2 推送页「高级识别规则」。
- 承接并实施[自动配音提案](../../proposed/feature/2026-12-08-voice-pool-defaults-and-gender-rules.md)中的全局性别提示规则与内置默认词表部分；该提案继续保留上下文 `他/她` 选声提示、全局自动配音集合、来源编码映射与真实用户验证（跨来源批量分类已由[跨来源统一音色整理架构](../architecture/2026-12-13-unified-voice-curation-across-sources.md)实施）。[中文「他 / 她」代词归属词界修复与优先级收紧](../architecture/2026-12-13-chinese-pronoun-attribution-and-voice-hints.md)仅收紧说话人归属，不改写这里的静态规则优先级。
- 复用[共同 codec 与备份边界](../architecture/2026-12-01-rule-codec-and-backup-settings.md)与[声音和角色边界](../architecture/2026-12-02-voice-and-role-rule-boundaries.md)，不更改三入口规划顺序与运行期回落语义。
- [旧分类提案](../../rejected/feature/2026-12-04-gender-aware-voice-pool.md)保持 `rejected`，不恢复缺同类阻塞绑定或重上下文推断。

## Alternatives considered

- **在人物发现阶段同步引入上下文 `他/她` 代词统计**：虽可提升普通姓名覆盖率，但涉及正文发现管线变更及计数/策略边界确认；先交付纯名称/别名全局规则与强特征兜底，把上下文 `他/她`（仅内存统计、只存最终枚举结果）留待后续按需启用。
- **按书籍与全局分别维护两套性别提示规则**：可针对不同小说隔离同名角色，但增加了用户配置与冲突合并心智负担；改用单一全局规则列表配合人工偏好覆盖。
- **仅启用称谓匹配，把名部用字设为默认关闭**：误判概率更低，但会漏掉大量常规纯姓名人物；采用“显性称谓 + 收窄后的去姓氏强名部用字（双向冲突作废）”作为唯一默认兜底规则，兼顾覆盖与克制。
- **将内置大词表序列化为数十条用户可删改条目**：看似统一，但升级词表困难且表单冗长；将内置兜底封装为固定可开关条目，与用户自定义规则清晰分层。

## Verification

- `:app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleDebug` 通过；51 套件共 386 项测试中 385 项通过、1 项本机样本评估按配置跳过，0 失败、0 错误，主代码、Android 测试代码与 Debug APK 均构建成功。
- 新增 `GenderHintRulesTest` 9 项，覆盖显性称谓优先级与中性词排除、去姓氏强名部用字与冲突取消、别名优先称谓、自定义关键词/正则覆盖默认兜底、本书声音池仅对未指定未绑定人物采纳建议且不改人工偏好、全局复杂正则跳过猜名、`gender-hints.json` 读写与 `.corrupt` 保留、备份导出/合并、非法正则拒绝，以及 `RuleWork`/`RuleReply` 跨进程 `RuleWire` 往返序列化。
- 修复 `GenderHintRulesSheet` 草稿测试在校验完成后未重跑以及 `BookEditorSheet` 单人重选预览在主线程调用规则计算的问题；真机交互与听感尚未验证。

## Consequences

用户无需手工逐一标注，常见称谓与强特征姓名即可获得男声/女声建议并参与声音池首次分配；同时可通过关键词或正则补充规则，并随时停用或恢复默认兜底规则。

代价是无显性称谓且无强特征名部字的中性姓名（或未在别名中体现性别称谓的角色）仍会显示“未指定”，需后续结合可选上下文线索或人工偏好补全；旧版本软件无法读取新增的 `gender-hints.json` 与备份中的 `genderHints` 字段。
