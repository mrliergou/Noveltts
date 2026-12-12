# Agent Note: 语音包内角色批量隐藏与已隐藏状态显式提醒

Status: implemented

## Problem

Edge 等大型语音包内置上百个非中文（英语、日语、东南亚语等）及粤语/港台地区音色。底层 [VoiceOverrides.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/VoiceOverrides.kt) 原先只支持单条 `enabled: Boolean` 覆盖，在 [PackVoicesSheet.kt](../../../../app/src/main/java/app/noveltts/ui/packs/PackVoicesSheet.kt) 中只能逐个点进编辑器停用：批量清理成本极高、缺少「已隐藏」恢复视图，且书籍人物/声音池/全局角色/工作台默认声音已绑定的音色被隐藏后缺少直观的 `（已隐藏）` 提醒。同时，部分第三方语音包未标注 `localeTag`，若按简单前缀过滤会误将整包音色全部隐藏。

## Decision

复用既有 `VoiceOverrides.enabled = false`（`files/config/voice-overrides.json`，schema 1，随备份/还原保留且跨语音包重导持久生效），不修改原语音包 YAML 文件，落地四项能力：

- **原子批量写入与空覆盖裁剪（[VoiceOverrides.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/VoiceOverrides.kt)）**：新增 `saveBatch(enabledById: Map<String, Boolean>)`，在 `CONFIGURATION_LOCK` 下一次性合并各音色 `enabled` 状态（保留原有 `alias / favorite / rate / pitch / volume / style / gender`），恢复默认状态时自动裁剪空条目并单次原子落盘；将 `!enabled` 的 `unusableReason` 统一为「音色已隐藏，引用仍保留；恢复后生效」。
- **保守语种分类与未标注保护（[VoiceLocaleCuration.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/VoiceLocaleCuration.kt)）**：将 `localeTag` 分为 `ZH_CN`、`ZH_HK_TW_YUE`、`NON_ZH`、`UNKNOWN` 四类；空串、`und`、`unknown`、`default`、`auto`、`*` 或非合法 BCP-47 均归为 `UNKNOWN`，**绝不被任何一键语种预设隐藏**；「仅保留中文」预设仅在当前包至少存在 1 个 `ZH_CN` 音色时才生效，防止未标注或纯外语包被误清空。
- **语音包音色页批量交互（[PackVoicesSheet.kt](../../../../app/src/main/java/app/noveltts/ui/packs/PackVoicesSheet.kt)）**：顶部筛选升级为「显示中 / 已隐藏（N）/ 全部」三段（默认「显示中」）；提供带精确计数的语种快捷隐藏按钮（「仅保留中文」「隐藏非中文」「隐藏粤语/港台」），并在存在未标注语种时提示“安全保留”；支持多选批量隐藏/恢复、单条快捷隐藏/恢复及「已隐藏」页一键全部恢复。
- **跨页面已隐藏显式提醒（[VoicePreferenceControls.kt](../../../../app/src/main/java/app/noveltts/ui/common/VoicePreferenceControls.kt)、[BookRolesPage.kt](../../../../app/src/main/java/app/noveltts/ui/books/BookRolesPage.kt)、[WorkbenchPage.kt](../../../../app/src/main/java/app/noveltts/ui/workbench/WorkbenchPage.kt)）**：保留既有绑定不删除，在书籍人物、书籍声音池、全局角色规则及工作台默认旁白/对话处显式标注 `已隐藏` / `（已隐藏）` / `含 N 个已隐藏`，朗读时继续按既有回落链处理，恢复显示后自动生效。

## Alternatives considered

- **物理删除已解压语音包内的 `voice.yaml` 条目**：不可逆且重新导入/升级语音包后会复原；复用 `VoiceOverrides` 零破坏、可恢复且天然纳入备份体系。
- **仅提供搜索 + 手动多选**：面对 Edge 等 300+ 音色大包仍需反复手动勾选，效率过低。
- **隐藏时自动删除书籍/规则中的既有绑定**：容易因误操作丢失人物配音映射；保留原绑定 + 显式提醒 `（已隐藏）` 更安全。

## Consequences

- **收益**：Edge 等大包可一键清干净非中文/粤语角色，声音池与选声器立竿见影清爽；未标注语种的第三方语音包绝不会被误清空；既有绑定被隐藏时用户可一眼发现并决定恢复或改绑。
- **代价与约束**：`zh-CN-liaoning` / `zh-CN-shaanxi` 等中文方言仍归入 `ZH_CN`，如需单独隐藏可通过多选或单条快捷按钮微调。
- **验证**：新增 [VoiceLocaleCurationTest.kt](../../../../app/src/test/java/app/noveltts/data/voicepack/VoiceLocaleCurationTest.kt) 覆盖未标注语种保护、无中文包防误清空、`saveBatch` 保留字段与默认裁剪、`displayLabel`，并通过 JVM 全量单测与 `compileDebugAndroidTestKotlin`。
