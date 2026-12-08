# Agent Note: 架构收敛与标识迁移候选

Status: rejected — 核心目标已由职责拆分与身份精简笔记落地，剩余抽取由 2026-12-06 仓库精简笔记接管

## Problem

原有入口存在重复对象组装、冷启动同步 IO 与 MainViewModel 职责集中问题；历史类是否仍被调用需要逐个核对。内部 multitts 标识与 NovelTTS 产品名并存，但旧规则、备份、凭据和系统服务选择依赖这些身份，直接更名存在升级丢失引用的风险。

本篇在 2026-11-30 从既有长期计划迁入。D-05 的职责拆分、旧入口裁剪与主身份调整已交付；本篇只为尚未启动的 PCM、spool/cache、日志存储等可选抽取保留 proposed，进入实施前按实际需求重新核对源码、调用关系和验证范围。交接职责的取舍见[治理笔记](../../implemented/process/2026-11-30-handoff-note-governance.md)。

2026-12-01 的[状态职责与重复实现专项](2026-12-01-state-ownership-and-duplication.md)保留原扫描依据、分节约束与可选抽取细节。两篇提案均不构成已交付 D-05 的未完成标记；身份范围以实施笔记为准，没有同条件测量就不宣称性能收益。

启动 IO 与续读顺序已由[后台加载与写入边界](../../implemented/architecture/2026-12-01-background-loading-and-reading-writes.md)独立实施，保留原批次同设备冷/热测量。A/B 已由[页面、操作与播放所有权](../../implemented/architecture/2026-12-05-page-operations-and-playback-ownership.md)实施。用户随后明确选择 NovelTTS 主体身份，C 由[主身份与旧身份兼容](../../implemented/architecture/2026-12-05-noveltts-identity-and-legacy-compatibility.md)承接，再由[取消旧应用自动迁移](../../implemented/simplification/2026-12-05-remove-legacy-app-migration.md)收窄兼容范围。beta.4 已完成限定范围的身份、凭据和核心播放真机验证；未测的完整生命周期、外部重新选择和性能配对保留为证据边界，不恢复为验收队列。

## Proposal

A/B/C 的具体决定与证据归上述实施笔记，下列阶段只说明已落实的边界。剩余候选是在独立测试或维护需求出现时，抽取已证明等价的 PCM 算法、spool/cache 或日志存储；保留现有接口和依赖，不按文件行数启动重构。版本编号继续遵循现有发布规则，本提案不预定 1.3.x 或 2.0.0。

### 阶段 A：核对并清理不可达实现

已删除无消费者的 SpeechController、SpeechVoice、SystemProxyEngine、旧 SynthesisEngine/VoiceProfile 声明和 Main 两个整表保存入口。AndroidTtsBridgeAdapter 仍由 EngineManager 引用，且依赖 proxy 目录的 WavAudio，继续保留；原版 config.yaml / engines.yaml 兼容解析不变。清理依据与验证范围归实施笔记，不把内部历史命名等同于无用代码。

### 阶段 B：统一对象组装与拆分职责

EntryDependencies 统一仓库、注册表、引擎与合成器创建，实例和关闭按入口隔离。Main 迁出五类非播放操作与 AppPlaybackController，页面接收窄状态，ReadingRequest 冻结朗读输入，保留原草稿、取消和事务约定。beta.4 已验证核心应用内播放及系统 TTS/HTTP 短句，完整 Android 生命周期未测；不因抽出类或统一工厂就认定性能改善。

### 阶段 C：NovelTTS 主身份及兼容范围（已交付）

- 主音色为 `noveltts:`；按[取消旧应用自动迁移](../../implemented/simplification/2026-12-05-remove-legacy-app-migration.md)移除旧 ID 映射与别名合并，旧引用原样保留并提示缺失，由用户重选。原版语音包解析独立保留。
- 主偏好使用 noveltts 命名，普通旧设置、正文和续读不自动迁入；仅旧凭据密文复制并保存独立回执。新密文使用新密钥和 envelope，旧密文只读、不在读取时重加密。
- NovelTtsService 为唯一系统入口，旧组件已移除。beta.4 已验证本机升级、普通旧状态不迁入、两代密文重启读取及唯一新服务；外部阅读器重新选择未测，探针不代表全部迁移场景。

## Alternatives considered

2026-11-30 仅迁入已有候选，没有重新选型，不补造当时未记录的对手方案。A/B/C 后续设计的真实备选由上述实施笔记保存；剩余可选抽取尚未选型，出现具体需求时再比较，不把原方案顺序当作必须继续实施的决定。

## Acceptance criteria

- 剩余抽取先明确维护问题、调用方与资源所有者；目标不是减少行数，不引入全局共享合成器或另一套可写页面状态。
- 只抽取已证明等价的算法或存储边界，保留音频格式、舍入、预算、取消与恢复契约。行为改变需单独决定，不能混入等价整理。
- 按实际改动面运行相关 JVM；涉及 Android/native、持久化或取消边界时补对应设备验证。结论绑定实际源码和 APK，未覆盖仍如实记录。
- 原 A/B/C 的源码任务已由实施笔记承接；原 C 的全量旧应用状态迁移要求被用户批准的精简决定取代。按[收口规则](../../implemented/process/2026-12-01-issue-scope-and-user-feedback.md)，原冷/热对照和完整矩阵不再作为 D-05 关闭条件；只有报告性能收益时才需要同条件测量。

## Risks

死代码判断可能遗漏系统、反射或清单入口；共享实例可能改变生命周期；音频抽取可能改变舍入和取消行为。当前 D-05 交付不证明这些未来抽取安全，也没有性能配对结论；本篇只保留可选方向，不因未测组合重新打开已完成任务。
