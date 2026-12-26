# Agent Note: 全仓死代码清理与低风险去冗余

Status: implemented

## Problem

在 [2026-12-06 全仓精简](../../archived/simplification/2026-12-06-codebase-and-docs-streamlining.md) 之后，随着 `1.2.4` 开源改造与 `1.2.5` Edge/通用在线流式管线、角色识别重构的连续推进，源码中积累了一批已被新管线完全取代的零引用死代码、遗留构造参数、写后即弃数据字段、重复常量/界面区块及超大单文件维护负担。

## Decision

在保持功能、存储格式与公开入口完全兼容的前提下，按「第一档确定性死代码与重复常量清理 + 第二档低风险界面去冗余」一次性收口：

### 1. 第一档：零引用旧路径、死符号与重复常量删除

- **旧整文件与非 spool 死路径**：删除 `Mp3PcmDecoder.decodeToPcm16(file, ...)`（89 行及未使用导入）、`MultiSegmentSynthesizer` 非 spool 分支 `streamAt` / `SegmentCallback` / `Job.current`（约 90 行，`spoolDir` 明确为必填 `File`）、`BaiduSpeech.synthesize(...)`、`OnlineEngineAdapter` 未使用构造参数 `directory: File`（同步清理 `OnlineHttpsTest` 19 处构造调用）。
- **其他孤立符号与潜在泄漏字段**：移除 `BgmPlayer` 未使用成员字段 `context: Context`、`EdgeTtsEngine` 未使用参数 `context: Context` 与冗余 `speak()` 包装、`MicrosoftEmbeddedEngine` 冗余 `speak()` 包装、`OnlineWav.Stream.emittedBytes`、`EntryDependencies.usableVoiceIds()`、`DiagnosticsLog.log`/`detachStore` 静态转发、`SynthesisError.INIT_FAILED`（同步清理 `RetryPolicy`）、`PacksPage.PackCard` 未读参数 `browsableCount`、`RuleOperations.testRoleMatch` 不可达的 `if (matched.isEmpty())` 分支、`LogPage.LevelFilter.title`，以及 10+ 处 UI 未使用导入。
- **重复表合并与写后即弃字段清理**：`TextPipeline` 直接复用 `SpeechCues.QUOTE_PAIRS`；`GenderHintBuiltin` 直接复用 `SpeechCues.COMPOUND_SURNAMES` 统一单一权威复姓集合；移除 `CharacterDiscovery.abbSuffix` 重复字符与 `RulesRepository` 过时 v1 迁移注释；移除 `PackVoice`/`PackEngine`/`ParsedVoice`/`ParsedEngine` 中全仓零读取的 7 个冗余字段（`PackYaml` 继续静默忽略原版 YAML 中的 `note`/`avatar`/`type` 键，保持原版双 YAML 语音包完全兼容）；收窄 `ReplacementBudget.charge`、`GenderHintMatcher.resolveLocal`、`RuleOperations.rulesExportJson`/`replacementsExportJson`、`SettingsSections.SettingsEntryRow` 可见性为 `private`。

### 2. 第二档：低风险界面去冗余与超大文件拆分

- 移除 `PackOperations.kt` 中重复的 `loadRules` 辅助方法；
- 在 `VoicePreferenceControls.kt` 提取 `effectiveVoicePreference` 与 `voicePreferenceLabel`，由 `VoicePreferenceControls`、`BookRolesPage` 与 `RolesPage` 共同复用；
- 在 `RuleEditorSheet.kt` 抽出共用的 `RuleDraftTestSection` 消除 `RoleEditor`/`ReplacementEditor` 重复测试区，并用既有 `ToggleSettingRow` 取代重复的 `LabeledSwitch`；
- 将原 935 行 `SettingsSections.kt` 按职责拆分为同包 3 个清晰文件：`SettingsSections.kt`（索引与公共行组件）、`SettingsAboutSection.kt`（关于与更新）与 `SettingsPlaybackSections.kt`（朗读、合成、BGM、HTTP 转发与系统集成）。
- **克制边界**：核实 `MainUiState` 全部 105 个字段、`MainViewModel` 全部公开方法与 `AppIcons` 全部 39 个图标均有生产调用，明确保留既有 `MainViewModel` 门面与有明确测试价值的内测钩子，不做破坏性架构重写。

## Existing decisions

- 与[代码与文档精简](../../archived/simplification/2026-12-06-codebase-and-docs-streamlining.md)（已归档）部分重叠并互链：延续其按生产调用证据清理死代码的原则，收口 12-06 之后新演进遗留的旧路径。
- 与[通用在线语音包流式加速管线](../architecture/2026-12-09-unified-online-streaming-pipeline.md)及[Edge 流式解码与规则缓存](../architecture/2026-12-09-edge-streaming-and-rules-ipc-cache.md)部分重叠并互链：清理其流式改造完成后不再调用的整文件 `decodeToPcm16`、`BaiduSpeech.synthesize` 与 `OnlineEngineAdapter.directory`。
- 与同期[全仓缺陷修复与热路径性能优化](../bug-fix/2026-12-11-codebase-audit-reliability-and-hotpath-fixes.md)配套实施、职责分离。
- 沿用[状态职责与重复逻辑](../../rejected/architecture/2026-12-01-state-ownership-and-duplication.md)的结论，不重写 `MainViewModel`。

## Alternatives considered

### 方案 A：继续保留旧整文件与非 spool 路径作为备选

零清理工作量；但零调用分支已与当前预算/缓存/取消契约脱节且增加审计与编译维护负担，未来若确需回溯可从 Git 历史准确找回。

### 方案 B：同步重写 `MainViewModel` 与全量合并多选选声弹层

虽可进一步压缩 `MainViewModel` 转发方法，但改动横跨几乎全部 UI 页面且无当前功能收益，易引入交互回归，故明确保留现状。

## Verification

- 2026-12-12 执行 `.\gradlew.bat --console=plain :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` 全部通过（**53 套件 / 406 项：405 通过、1 项显式本机替换评估按配置跳过、0 失败、0 错误**），包含原版双 YAML 语音包解析测试（`PackYamlTest` / `OnlinePackTest`）验证忽略多余 YAML 键完全向后兼容，且 `compileDebugKotlin` 仅余 1 条系统旧常量弃用提示（`WIFI_MODE_FULL_HIGH_PERF`），零自定义代码告警。
- 独立反向 Bug 复审确认全部删除与拆分均未引入调用缺失或行为偏差；`npm run verify-notes` 全仓校验通过。

## Consequences

- **收益**：净删除 ~280+ 行零引用生产死代码与冗余封装，消除 `BgmPlayer` 隐性非 Application Context 字段滞留风险，统一复姓表、引号表与配音偏好文案单一事实源，并将 935 行 `SettingsSections.kt` 拆分为 3 个职责清晰的同包文件降低后续维护与合并冲突成本。
- **代价与边界**：`MultiSegmentSynthesizer` 构造参数 `spoolDir` 改为必填非空 `File`（全部生产与测试调用均已满足）；若未来确需整文件 `MediaExtractor` MP3 解码，需从历史实现按当前取消与预算契约重新接入。

[历史快照：清理死代码、旧格式兼容包袱、冗余状态投影与一次性探针](../../archived/simplification/2026-12-06-codebase-and-docs-streamlining.md)
