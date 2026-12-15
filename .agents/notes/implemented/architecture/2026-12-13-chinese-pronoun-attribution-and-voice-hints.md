# Agent Note: 中文「他 / 她」代词归属词界修复与优先级收紧

Status: implemented

## Problem

在 [角色识别与说话人归属引擎重构](2026-12-11-character-recognition-architecture-redesign.md) 落地带三重守卫的 `他 / 她` 代词消解后，定向回归暴露出两类确定性缺陷：
1. `SpeakerEvidence.pronounCue` 仅排除简体「们」，导致繁体「他們」「她們」、复合词「他人 / 他日 / 他乡 / 他国」以及并列合说「他和她异口同声道」误判为单人主语并经 `remember()` 污染后续裸对白；未指定性别的单人还会连吃相反代词（「他问」「她答」），前后对立代词（「他低声说：“……”她答道」）也未被拦截。
2. `SpeakerAttributor.resolvePronoun` 优先读更早的 `lastMale / lastFemale`，导致紧邻的未指定性别近景行动主语（`沈青`）被更早段落的同性别角色（`周明`）劫持；此外单段无换行两句（「林月推开门。她轻声说：“进来吧。”」）因未检查同段前一句主语而退化为未知。

## Decision

在保留中文 `他 / 她` 语法性别消解能力（典型男女对手戏高精准区分）与纯本地低开销边界的前提下，收紧词界并修正近邻主语优先级（[SpeakerEvidence.kt](../../../../app/src/main/java/app/noveltts/domain/SpeakerEvidence.kt)、[SpeakerAttribution.kt](../../../../app/src/main/java/app/noveltts/domain/SpeakerAttribution.kt)、[DialogueSessionMemory.kt](../../../../app/src/main/java/app/noveltts/domain/DialogueSessionMemory.kt)）：

1. **单数主语词界、繁简体复数与合说拦截**：
   - `pronounCue` 同时排除简体「们」、繁体「們」与「俩 / 倆」、并列合说（`他和她`、`她和他`、`异口同声` 等）以及 `他人 / 他日 / 他乡 / 他国 / 他处 / 他年 / 他山 / 他物 / 他用 / 他杀 / 他妈 / 他方 / 他界` 等非代词复合词，并保护 `他认为 / 他仍然 / 他忍不住 / 他日常 / 他日夜 / 他方才 / 他方向` 等真代词前缀；同步将 `cues` 传入 `SpeechCues.hasCrowdCue`，使自定义群像词一致生效。
   - 失败归属且含相邻旁白（如「他人说道」）沿用现有 `reset()`，彻底阻断后续裸对白错误继承。
2. **同段前句唯一具名主语与前后代词冲突拦截**：
   - `SpeakerAttributor.decide` 新增 `priorSentenceActor`，当引语前紧邻末句仅含代词时回看同段内前一句的唯一已知具名行动主语，对齐「同段两句」「换行两段」「逐段连续请求」三种输入。
   - 引语前后旁白分别命中相反代词（如 `他低声说：“……”她答道`）时判定冲突直接放弃。
3. **近邻未指定主语防劫持与相反代词锁定**：
   - `resolvePronoun` 优先检查紧邻近景主语（同段前句或上段纯旁白 `narrationActor`）：性别一致则直选；明确相反则仅允许回退到唯一性别兼容的近期对话伙伴；若近景主语性别未指定且存在更早的同性别候选竞争，判定歧义放弃而非让旧指针劫持。
   - `DialogueCarryover` 扩展纯内存可选字段 `lastPronounRoleId` 与 `lastPronounChar`（经 `RuleWire` 透传、不落盘）：未指定性别角色在无新具名依据下连续遇到相反代词（先 `他` 后 `她`）时自动拒判，遇新显式具名说话人即清除。

## 历史决策审计与关联

- **局部修正并互链**：[角色识别与说话人归属引擎重构](2026-12-11-character-recognition-architecture-redesign.md) — 保留显式归属优先、三重守卫与纯内存短时会话记忆框架，修补 `pronounCue` 词界遗漏与 `resolvePronoun` 优先级倒置。
- **边界清晰**：[自动配音与性别规则提案](../../proposed/feature/2026-12-08-voice-pool-defaults-and-gender-rules.md) 继续保有低优先的正文上下文选声提示候选，[全局性别提示规则](../feature/2026-12-08-gender-hint-rules.md) 与 [可编辑说话人识别词表](../feature/2026-12-13-editable-speaker-cues.md) 不被改写。

## Alternatives considered

- **彻底废除按性别消解 `他 / 她`**：会摧毁男女双人对手戏中最直观的区分信号，大量明确对白退化为未知；修正近景未指定主语优先级即可解决劫持，故不采纳。
- **跨请求未闭合引号续读与单字 `她` 碎片缓存**：外部阅读器跳段、重读与网文漏打闭引号极易导致整段旁白误变对白，并发 HTTP 亦无顺序保证，风险高于收益，故不采纳。
- **捆绑正文代词投票选声与双人标注统计流水线**：外部阅读器单段请求下两票门槛触发率近零，重型标注流程亦脱离当前项目节奏，故不采纳。

## Verification

- `SpeakerAttributionTest.pronounWordBoundariesTraditionalPluralsIntraParagraphAndPriorityGuardsFixI024` 覆盖全部 `I-024` 反例（`他人说道` 及后续两句裸对白、`他們 / 她們`、`他日 / 他乡`、`他和她异口同声道`）、真代词保护（`他仍然` / `他认为`）、同段无换行主语（`林月推开门。她轻声说：`）、近景未指定 `沈青` 防被 `周明` 劫持、男女对手戏性别消解保留、单人未指定连遇 `他问 / 她答` 拒判与前后代词冲突放弃；既有 78 项 `SpeakerPrecisionTest` 与全部 `RuleWireTest` 零退化。
- 2026-12-13 执行 `.\gradlew.bat --console=plain :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleDebug` 全部通过（61 套件 / 445 项 JVM 单测：444 通过、1 项跳过、0 失败）。

## Consequences

- **收益**：彻底消除复合词、繁体复数、合说、相反代词连吃及旧性别指针劫持引起的串台，同时对齐同段无换行与换行/流式请求的归属表现并保留男女对手戏精准识别。
- **代价与边界**：存在「旧已知性别角色 + 新近景未指定性别角色」竞争时保守回落默认对话音色（略微收窄弱猜测覆盖率以换取零错配）；若用户出于艺术效果为男性角色手动设定女声偏好，静态偏好仍参与代词性别匹配。
