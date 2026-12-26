# Agent Note: 清理死代码、旧格式兼容包袱、冗余状态投影与一次性探针

Status: implemented
Archived: 2026-12-25

## Problem

多轮迭代累积了不可达分支、半残废兼容逻辑、重复工具代码与防御性样板：

1. 工作台移除自定义角色卡片后，`RoleConfigSheet` 仍保留约 500 行自定义角色增删改查死代码；`EngineCatalog`、未接通注册链路的 `AndroidTtsBridgeAdapter` / `WavAudio`、`FirstSegmentExperiment` 30 组配对报告门禁、`compatibilityProxy` 及装入后零可用音色的 `pack.json`（`LEGACY_JSON`）长期驻留生产代码。
2. 规则存储仍保留早期 `schema 1` 自动迁移、v2 角色冗余双写单字段 `voiceId` 与替换规则遗留字段 `order`。
3. `MainUiState`、`PageContracts` 与 `PageStates` 形成三重平行状态搬运，其中 `packsUiState` 与 `booksUiState` 写回闭包漏拷状态字段造成静默丢失；各仓库在写盘后立即反序列化重读自证，合成参数跨五层重复 `coerceIn`。
4. `androidTest` 堆积 17 个单次历史探针并通过反射强读私有字段；公开与本机文档存在大量重复免责套话与过时模块说明。

## Decision

按六个模块批次收敛代码、文案、测试与文档：

1. **死代码与旧兼容清理**：删除 `EngineCatalog`、`FirstSegmentExperiment`、`AndroidTtsBridgeAdapter`、`WavAudio`、`MainActivity` 调试改写 extras、`RoleConfigSheet` 自定义角色死分支、`compatibilityProxy`、`pack.json`（`LEGACY_JSON`）、规则 `schema 1` 迁移与双写字段、明文 `forwardToken` 迁移及未引用的资源与权限；保留原版 MultiTTS 双 YAML 语音包解析与 `multitts` 加密凭据只读兼容。
2. **数据与引擎公共逻辑合并**：提取 `AtomicFiles`、`Hashes`、`PackInput.readUtf8`、`RuleJsonCodec` 分组归一化与唯一 ID 分配、`PcmAudio`（24 kHz 线性重采样、PCM16 增益与 WAV 头）和 `Ssml`，将单调用方胶水文件（`EngineAdapters`、`SpoolFiles`、`SegmentProgressListener`、`SegmentPlaybackListener`、`BoundedAudioBuffer`、`ForwardConnectionWatcher`、`SecretEnvelope`）内聚回各自宿主，并在 `EntryDependencies` 统一系统 TTS 与 HTTP 的目录读取和合成器参数配置。
3. **收敛内部过度防御**：外部文件 I/O、用户配置与语音包解析、网络、Android Keystore/AudioTrack 和跨进程序列化边界保留完整校验与错误处理；移除仓库原子写盘后的自解码回读、播放会话暂停/跳段的内存 JSON 往返（改为 `ReadingSnapshot.rebind`）、第四层重复 `coerceIn` 及静默吞错的 `runCatching`，将 `DiagnosticsLog` 测试可变钩子抽为可实例化的 `DiagnosticsLogger`，并在 `RuleWire` 序列化边界统一将非 `ArrayList` 列表视图转为 `ArrayList`。
4. **UI 状态压平与组件复用**：删除 `PageContracts`、`PageStates`、`ConfigurationFiles`、`ConfigurationTransaction` 与 `PreviewExplanation`，所有页面与 `*Operations` 直接基于不可变 `MainUiState` 原子更新，修复状态写回丢字段缺陷；移除 `BookEditorSheet` JSON 字符串传参与操作 ID 轮询，抽取 `ManagedRulesPage` 通用骨架、`BatchVoiceSelectionRow`、`SelectedVoiceReorderRow`、`AppIntSliderRow` 与剪贴板工具。
5. **统一术语与错误文案**：统一“系统 TTS /「阅读」(Legado) / 角色 / 密钥”术语，重写含糊引导提示并将底层直抛的英文校验异常和裸 Java 类名改为可读中文。
6. **测试合并与文档瘦身**：`androidTest` 仅保留跨进程规则隔离 `RulesProcessProbe` 与系统 TTS 回调契约 `AuditDeviceProbe`，单元测试由 91 个碎片文件按模块合并为 46 个套件；清理 3 篇僵尸 `proposed` 提案与本机过程归档，消除公开和本机文档中的免责套话与过期描述。

## Related decisions

- 部分更新 [页面操作、播放会话与入口依赖的所有权](../architecture/2026-12-05-page-operations-and-playback-ownership.md) 与 [规则编解码与备份设置归属](../architecture/2026-12-01-rule-codec-and-backup-settings.md)：保留 `*Operations`、`AppPlaybackController`、`EntryDependencies`、`RuleJsonCodec` 和 `BackupSettings` 边界，移除 `PageStates` / `PageContracts` 窄投影、`ConfigurationFiles` / `ConfigurationTransaction` 薄包装、`AndroidTtsBridgeAdapter` 及规则 `schema 1` 兼容。
- 与 [微软离线语音包支持就近读取包内许可证](../feature/2026-12-06-pack-embedded-license.md) 同批落地：保留旧加密许可证兜底的同时支持包内 `license.txt` 自动读取。
- 将已完成或被取代的旧提案转入 `rejected/architecture/`：[架构收敛候选](../../rejected/architecture/2026-11-30-architecture-convergence.md)、[状态职责专项](../../rejected/architecture/2026-12-01-state-ownership-and-duplication.md)、[角色配置收敛](../../rejected/architecture/2026-12-03-role-configuration-convergence.md)。

## Alternatives considered

- **保留 `schema 1`、`pack.json` 与首段实验门禁不动，只清理零引用私有函数**：改动最小；但装入即无声的 `LEGACY_JSON`、双写 `voiceId` 和无人可用的 30 组配对报告门禁会持续制造死测试、误导性设置项和文档分支。
- **保留 `PageContracts` / `PageStates` 并修补漏拷字段**：能修复静默丢字段缺陷；但每次增减 UI 状态仍需在三套类型与十余个映射闭包中同步修改，维护成本高于直接共享不可变 `MainUiState`。

## Verification

- 执行 `:app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` 通过：46 个测试套件 / 348 项单元测试全部通过（0 失败、0 错误、0 跳过），包括修复并验证 `RuleWire` 对 `Arrays$ArrayList` / `SubList` 列表视图的跨进程序列化白名单。
- 执行 `npm run verify-notes` 通过目录、格式与归档封印三项门禁。
- 本轮按用户指令分批重构源码、单测与文档，未构建新 APK 或覆盖手机实装包（手机仍为 `1.2.3-beta.6`）。

## Consequences

生产代码消除了数千行不可达分支、三重状态投影样板与重复工具实现，修复了 `PageStates` 写回丢字段与 `RuleWire` 非 `ArrayList` 列表反序列化拒绝问题；单元测试与文档更聚焦且易于阅读维护。代价是早期原型遗留的规则 `schema 1`、`pack.json` 与明文转发令牌不再自动迁移（当前 `1.2.3` 用户数据与备份均已是 `schema 2` 与加密存储），后续新增 UI 字段直接在 `MainUiState` 维护而不再经过中间窄状态类。
