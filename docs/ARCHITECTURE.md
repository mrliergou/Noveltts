# 架构与行为约定

本文维护源码地图、核心数据流与不可破坏的行为红线；具体设计取舍见 `.agents/notes/`（按模块关键词按需检索）。功能概览见 [README](../README.md)，产品边界见 [路线图](ROADMAP.md)，构建与回归见 [开发手册](DEVELOPMENT.md)。

## 设计目标

- **自己发声**：语音包仅声明音色，由本应用后端直接合成，不转发给其他 TTS 引擎。
- **三入口一致**：应用内朗读、Android 系统 TTS 与 HTTP 转发共用规划、规则、注册表与合成器。
- **可解释的多角色朗读**：本书人物优先、全局角色跨书参与，纯本地规则发现人物与推断性别提示，回落音色不覆写长期绑定。
- **不丢用户数据**：配置写入原子可回滚；文件损坏暴露错误，不静默用空配置覆盖。

## 技术栈

| 项目 | 取值 |
| --- | --- |
| 语言与界面 | Kotlin、Jetpack Compose（Material 3），单 Activity（`app.noveltts`） |
| SDK 与 ABI | `minSdk 26`、`targetSdk 35`、`compileSdk 37`，JVM 17，仅 `arm64-v8a` |
| 在线 / 离线后端 | OkHttp 4.12（WebSocket / HTTPS / SSE）、MediaCodec MP3 解码、微软 Speech `client-sdk` 1.37.0 |
| 解析与存储 | SnakeYAML 2.3（`SafeConstructor`）、JSON 文件 + SharedPreferences（无数据库） |

## 整体结构

```mermaid
flowchart TD
    subgraph 入口
        UI[应用内朗读<br/>AppPlaybackController]
        SYS[系统 TTS<br/>NovelTtsService]
        HTTP[HTTP 转发<br/>ForwardServer]
    end
    subgraph 文本规划
        PLAN[SynthesisPlanBuilder]
        PIPE[TextPipeline]
        ATTR[SpeakerAttributor]
        RULES[":rules 子进程<br/>正则执行"]
    end
    subgraph 合成
        MSS[MultiSegmentSynthesizer]
        CACHE[(AudioCache)]
        SCHED[BackendScheduler]
        EDGE[EdgeTtsEngine]
        MS[MicrosoftEmbeddedEngine]
        ONLINE[OnlineEngineAdapter]
    end
    subgraph 数据
        REPO[RulesRepository]
        BOOK[BookRolesRepository]
        SET[SettingsStore]
        REG[VoiceRegistry]
        STORE[VoicePackStore]
    end
    UI --> PLAN
    SYS --> PLAN
    HTTP --> PLAN
    PLAN --> PIPE --> ATTR
    PIPE -.正则.-> RULES
    PLAN --> MSS
    MSS --> CACHE
    MSS --> SCHED --> EDGE
    SCHED --> MS
    SCHED --> ONLINE
    REPO --> PLAN
    BOOK --> PLAN
    SET --> PLAN
    REG --> PLAN
    STORE --> REG
```

三入口通过 `EntryDependencies.create` 独立持有设置、仓库、注册表与合成器并负责关闭，共享进程内配置锁、`:rules` 执行进程与 `BackendScheduler`。开始朗读时冻结规则与合成设置。进程级 `BgmCoordinator` 让独立播放、试听和应用内及系统 TTS 伴播共用一个播放器。独立播放接管歌单，暂停仍持有播放权，退出后恢复原伴播策略。HTTP 不混入音乐，合成请求不控制配乐。

## 源码布局

源码位于 `app/src/main/java/app/noveltts/`：

| 包 | 职责 | 主要文件 |
| --- | --- | --- |
| （根） | 入口与路由 | `MainActivity.kt`、`NovelTtsApplication.kt` |
| `runtime` | 三入口依赖工厂与关闭 | `EntryDependencies.kt` |
| `domain` | 纯 Kotlin 文本规划、归属、偏好/性别提示与校验 | `TextPipeline.kt`、`SpeakerAttribution.kt`、`SpeakerEvidence.kt`、`SpeechCues.kt`、`SpeakerCues.kt`、`DialogueSessionMemory.kt`、`SynthesisPlanBuilder.kt`、`BookRoles.kt`、`CharacterDiscovery.kt`、`Rules.kt`、`VoicePreference.kt`、`GenderHintRules.kt`、`RuleValidation.kt`、`ReplacementBudget.kt`、`Hashes.kt` |
| `rules` | 非导出 `:rules` 子进程正则执行与白名单序列化 | `RulesProcessService.kt`、`RulesProcessClient.kt`、`RuleWire.kt` |
| `engine` | 多段合成、并发调度、重试与诊断日志 | `MultiSegmentSynthesizer.kt`、`EngineManager.kt`、`BackendScheduler.kt`、`RetryPolicy.kt`、`DiagnosticsLog.kt` |
| `engine.edge` | Edge Read Aloud 与流式 MP3 解码 | `EdgeTtsEngine.kt`、`EdgeGec.kt`、`EdgeFrames.kt`、`Mp3FrameFramer.kt`、`Mp3PcmDecoder.kt` |
| `engine.online` | HTTPS/SSE 流式在线合成、连续 WAV 重采样、本地 WSOLA 变速与目录 | `OnlineEngineAdapter.kt`、`OnlineWav.kt`、`OnlineNetworkTiming.kt`、`BaiduSpeech.kt`、`HuoshanSpeech.kt`、`MimoSpeech.kt`、`MimoStream.kt`、`PcmSpeedProcessor.kt`、`SpeakerDirectory.kt`、`DeviceAuthorization.kt` |
| `engine.microsoft` | 微软 Embedded Speech 离线后端 | `MicrosoftEmbeddedEngine.kt` |
| `engine.api` | 后端契约、24 kHz PCM/WAV/SSML 工具与预算 | `EngineApi.kt`、`PcmAudio.kt`、`ResourceBudget.kt` |
| `data` | JSON 深度/空串校验与原子写盘 | `JsonInput.kt`、`JsonStrings.kt`、`AtomicFiles.kt` |
| `data.voicepack` | 双 YAML / `online.yaml` 解析、60 s 目录快照、包内许可证、注册表与跨来源整理 | `VoicePackStore.kt`、`VoiceCatalog.kt`、`OriginalPackParser.kt`、`PackYaml.kt`、`OnlinePack.kt`、`PackInput.kt`、`VoiceRegistry.kt`、`VoiceOverrides.kt`、`VoiceCurationRepository.kt` |
| `data.online` / `ui.online` | 独立在线服务配置、模型分类、多 Key 调度、双层余额/日限守卫与界面 | `OnlineService.kt`、`OnlineServiceStore.kt`、`OnlineUsageGuard.kt`、`ServiceKeyScheduler.kt`、`SavedServiceKey.kt`、`OnlineServicesViewModel.kt`、`OnlineServicesPage.kt`、`SavedKeyControls.kt` |
| `data.config` | 规则与按书人物（2 s `racy-clean` 元信息短路缓存）、BGM 歌单、导入冲突、草稿与续读 | `RulesRepository.kt`、`RuleJsonCodec.kt`、`BookRolesRepository.kt`、`BookLibraryJson.kt`、`BgmModels.kt`、`BgmPlaylistRepository.kt`、`RuleMutations.kt`、`RulesImport.kt`、`ReplacementImport.kt`、`ReplacementConflicts.kt`、`ReadingSnapshot.kt` |
| `data.settings` | 偏好与 Keystore 加密凭据 | `SettingsStore.kt`、`SecretStore.kt` |
| `data.backup` | 应用备份（schema 2）与跨文件恢复事务 | `BackupManager.kt`、`BackupSettings.kt`、`RestoreTransaction.kt` |
| `data.cache` | 音频缓存（85% 低水位批量驱逐与活动文件引用保护） | `AudioCache.kt`、`CacheManager.kt`、`ActiveAudioFiles.kt` |
| `data.update` | 手动检查 GitHub 正式版 Release 与版本比较 | `AppUpdateChecker.kt` |
| `service` | 系统 TTS 服务与事件驱动前台保活服务（灭屏通知抑制 + 亮屏补刷） | `NovelTtsService.kt`、`SynthesisCallbackPump.kt`、`PlaybackForegroundService.kt`、`ForwardForegroundService.kt`、`ForwardFreezeGuard.kt` |
| `forward` | 本机 HTTP/1.1 服务与 Legado 导出 | `ForwardServer.kt`、`ForwardProtocol.kt`、`TtsHttpHandler.kt`、`ForwardPcmCollector.kt`、`LegadoIntegration.kt` |
| `audio` | 独立播放与自动伴播、音频焦点与 MediaSession | `BgmPlayer.kt`、`BgmCoordinator.kt`、`IndependentBgm.kt`、`BgmQueue.kt`、`BgmSafHelper.kt`、`PlaybackAudioPolicy.kt` |
| `ui` | 单一不可变 `MainUiState`、各 `*Operations`、导航与播放控制 | `MainViewModel.kt`、`MainUiState.kt`、`PageNavigation.kt`、`AppPlaybackController.kt`、`ReadingRequest.kt`、`RuleOperations.kt`、`BookOperations.kt`、`PackOperations.kt`、`DataOperations.kt`、`CacheOperations.kt` |
| `ui.workbench` / `ui.books` | 朗读页、默认声音配置与跨书配音规则、声音池/忽略池/识别词表推送页 | `WorkbenchPage.kt`、`RoleConfigSheet.kt`、`BookRolesPage.kt`、`BookEditorSheet.kt`、`VoicePoolPage.kt`、`IgnoredNamesPage.kt`、`SpeakerCuesPage.kt` |
| `ui.rules` | 全局角色、替换规则、共用编辑器与性别提示弹层 | `RolesPage.kt`、`ReplacementsPage.kt`、`RuleEditorSheet.kt`（全局角色与替换共用）、`GenderHintRulesSheet.kt`、`ImportConflictSheet.kt`、`RuleGroupPickerSheet.kt` |
| `ui.online` / `ui.packs` / `ui.settings` / `ui.common` / `ui.theme` | 在线服务运维、跨来源音色整理页、设置详情、纸墨主题与零依赖玻璃底座 | `OnlineServicesPage.kt`、`OnlineServicesViewModel.kt`、`PackVoicesSheet.kt`（`SourceVoicesPage` / `VoiceCheckPanel`）、`PacksPage.kt`、`OnlinePackDialog.kt`、`SettingsPage.kt`、`SettingsSections.kt`、`SettingsPlaybackSections.kt`、`SettingsAboutSection.kt`、`DataManagementPage.kt`、`VoicePickerSheet.kt`、`VoicePreferenceControls.kt`、`SurfacePrimitives.kt`、`GlassChrome.kt`、`FluidMotion.kt`、`Typography.kt` |

`MainUiState` 是唯一聚合状态快照（由 `NovelTtsApplication` 持有的 `ViewModelStore` 维持，重建 Activity 不中断朗读），各 `*Operations` 与 `AppPlaybackController` 在同一 `StateFlow` 上原子更新。

## 文本管线与角色规则

`TextPipeline` 顺序：文本规范化 → 全文替换 → **按段落**识别引号（不跨段，未闭合至段尾） → 说话人归属 → 旁白/对话替换与分句 → 单段字数切分 → 旧式规则补缺 → 指定角色替换与纯标点过滤 → 生成稳定片段 ID 与最终音色解析。

### 角色配置的作用域

| 配置 | 生效范围与优先级 | 存储归属 |
| --- | --- | --- |
| 旁白 / 默认对话 | 未命中角色的对应片段；不可删除 | `SettingsStore` |
| 本书人物 / 声音池 | 当前书籍最高优先，命名证据覆盖重叠全局规则；`withRules` 映射为临时 AUTO 规则 `book:<bookId>:<charId>` | `book-roles.json`（内部 schema 1） |
| 全局角色 | 跨书生效，未选书时独立生效；「加入全局」生成独立副本 `shared:<bookId>:<charId>` | `roles.json`（schema 2） |
| 替换规则 | 全局共用；全文在归属前，旁白/对话在 AUTO 后，角色定向在归属后，列表显示原文、朗读结果与范围，定向目标仅限全局角色 | `replacements.json`（schema 2） |
| 全局性别提示规则 | 作用于本书与全局未指定偏好人物；仅作建议与首次池分配参考，不覆写 `voicePreference` 或已有绑定 | `gender-hints.json`（schema 1） |
| 说话人识别词表 | 全局共享当前只读/用户方案，五组字面词通过每次规划快照传给识别器与候选发现器；句法、否定、听者及冲突守卫仍由识别引擎控制 | `book-roles.json` 顶层可选 `speakerCues`（schema 1 兼容） |
| 阅读方案 | 切换默认音色、倍率与启用分组，不切书、不复制人物表 | `ReadingProfiles` 与偏好 |

- **测试范围差异**：工作台预览携带当前书籍；全局角色/替换编辑器的草稿测试仅基于全局规则，不带入当前书籍且不落盘。
- **说话人归属（`SpeakerAttributor` / `SpeakerEvidence` / `SpeechCues` / `SpeakerCues` / `DialogueSessionMemory`）**：与发现器共用仓库内置五类中文说话线索与句内引用过滤（旁白句内短强调引号保持旁白、逗号夹引双侧共享说话人），支持相邻「职业/头衔 + 真名」同位语优先归真名、已知主体后的有界短情绪/动作谓语宽容归属、本人身心/声音所有格放行、同段前句唯一具名主语承接，以及带词界/繁简体复数/合说/相反代词/近邻未指定主语防劫持守卫的 `他/她` 性别感知代词消解。用户可在角色页基于仓库内置基座创建最多 20 套轻量增量叠层方案（`CueGroupPatch`：说话动词 / 动作修饰 / 本人身心声音 / 称谓头衔 / 群像场景，不开放正则，随 `book-roles.json` 顶层可选 `speakerCues` 与单套 JSON 备份，经 `RuleWire` 传入 `:rules` 子进程并带实时试测沙盒，见[可编辑说话人识别词表](../.agents/notes/implemented/feature/2026-12-13-editable-speaker-cues.md)与[代词归属收紧](../.agents/notes/implemented/architecture/2026-12-13-chinese-pronoun-attribution-and-voice-hints.md)）。优先级为「明确说话（含主语/听者/感官辨析，前后冲突放弃） > 弱动作提及（排除听者/宾语/他人所有格/否定/转述） > 带守卫代词消解 > 纯旁白段唯一主语承接 / 沿用上一说话人（`INHERIT`，可在设置切回 `DEFAULT_VOICE`） > 旧式规则 > 默认对话」。系统 TTS 与 HTTP 转发在 `INHERIT` 模式下共用纯内存短时会话记忆（仅存角色 ID 指针与计数，90 秒 TTL，切书、角色配置或识别方案变化、`onStop()`、未知新人入场或章标题/弹幕线索即重置，预览/试听严格绕过）；单次分析受 2048/512 字与 128 匹配预算保护。
- **按书人物、声音池与候选发现**：
  - 仅对未绑定的 `POOL` 人物分配声音：有效偏好（`人工偏好 > 用户启用性别提示规则 > 内置显性称谓与去姓氏强名部用字兜底 > 未指定`）优先匹配池内同类，缺同类仍在可用池内按最少占用与池序分配；修改偏好/规则/分类、重启或调整池均不重绑已有音色，仅显式重配保存后变更。
  - `CharacterDiscovery` 仅扫描单次输入前 100,000 字内单行完整直接引语（跳过句内短引用），先以本书与已启用全局 `AUTO` 角色做已知实体锚定（避免 `陆野硬气道` 等分裂新人物），再剥离同位语、叠词/数量词/副词与复合说话词，在整篇完成/系统交付/HTTP 合成成功后经 `recordCompletedCandidates` 先入 `candidates` 累计证据；开启自动加入时按分级门槛转正（常见单复姓/具名称谓/亲属与昵称 1 次明确说话转正，非姓氏译名与泛职业累计 ≥ 2 次独立引语转正，下一次新计划生效），试听/预览/失败/取消不写入。
- **规则执行隔离与缓存（`:rules`）**：`RulesRepository` 与 `BookRolesRepository` 按文件内容指纹（长度、修改时间、CRC32）做进程内只读缓存，任何写入或外部改动立即失效。用户正则（角色/替换/性别提示）始终在非导出 `:rules` 子进程编译执行（`RuleWire` 白名单序列化），`RulesProcessClient` 复用常驻连接（空闲 60 s 自动解绑）并在同一 worker 内缓存已编译替换快照（缓存未命中自动重发全量），预览/校验 2 s、正式规划 10 s 超时，超时先解绑再终止进程，绝不回落主进程执行；另有输入长度、单次替换与累计展开预算。

## 合成链路与音色注册表

### 参数

最终请求参数 = 入口基础倍率 × 注册表音色默认倍率（已折入分来源语速） × 角色倍率，限幅至语速 `0.25–4`、音调 `0.25–2`、音量 `0–1`（非有限值回落 `1`）。

| 入口 | 旁白解析顺序（取可用项） | 基础倍率来源 |
| --- | --- | --- |
| 工作台 | 已选旁白 → 首个可用音色 | 工作台滑块（`SynthesisParameters` 换算；音量由媒体音量与合成音量分开控制） |
| 系统 TTS | 已选旁白 → `request.voiceName` → `systemVoice` → 可用中文 → 首个可用 | 请求语速/音调；请求音量由 Android 框架处理 |
| HTTP | 显式 `voice`（无效返回 400）→ 已选旁白 → 可用中文 → 首个可用 | HTTP `rate` / `pitch` / `volume`（默认 `1`） |

默认对话不可用时跟随本次旁白；运行期临时回落不覆写人物绑定。

- **多段合成与调度（`MultiSegmentSynthesizer` / `BackendScheduler`）**：统一输出 24 kHz 16-bit 单声道 PCM。三入口经 `OnlineSynthesisBatches` 合并相邻同属性在线短段（上限 `min(96, 单段上限)`）。进程共享调度器限 2 活动 + 8 等待（前台优先于预取），活动、等待与取消清理总计不超过 10 个；单段预算 `20s + 字数×150ms`（夹在用户超时与 300s 间），全链路截止时间与诊断耗时经 `ElapsedClock` 统一到含休眠单调时钟（`CLOCK_BOOTTIME`），各层设压缩 16 MiB / 原始 PCM 64 MiB / 归一化与临时文件 16 MiB / HTTP 总输出 32 MiB 上限。首块和断流等待独立核对同一截止时间，HTTP 总预算还包括排队与重试；外层重试（`attempt > 1`）通过 `SynthesisRequest.preferFreshConnection` 要求引擎跳过复用池。三入口在途合成期间通过 `SynthesisWakeGuard` 持有引用计数有界 6 分钟 `PARTIAL_WAKE_LOCK`（归零即释，不改变 `keepAwake` 会话锁语义）。超时后释放调度槽并异步清理上游，见[等待上限修复](../.agents/notes/implemented/bug-fix/2026-12-16-streaming-timeouts-and-forward-queue.md)与[锁屏防挂起与连接池收敛](../.agents/notes/implemented/bug-fix/2026-12-19-lockscreen-suspend-wakelock-and-edge-pool.md)。增量交付后不整段重放；无账号 Edge 兼容音色在首批 PCM 后遇到可重试流错误时，按已交付 PCM 字节偏移用 fresh connection 同音色续传，续传段跳过缓存，取消、超时与 401/403 仍统一终止。缓存键为全参数与内容版本 SHA-256，活动文件引用计数保护。
- **后端要点**：
  - **Edge**：按端点维护双槽空闲 WebSocket 连接池（上限 2 条 / 空闲 TTL 15 s / 总寿命 240 s，复用未出声前失败自动新建重试，外层重试经 `preferFreshConnection` 跳过复用池），SSML 发出后复用连接等首帧最多 3.5 秒、新连接最多 10 秒（HTTP 和系统 TTS 的免账号 Edge 兼容音色在本段尚未交付 PCM 且仍可同音色重试时，新连接试用 6 秒，续传和末次尝试保留 10 秒），首帧后帧间停顿上限 8 秒（`EdgeStreamStall`），均受单次剩余预算限制。原版 `mstrans` 与 `clipchamp` 语音包在保持原 `engineCode` 身份前提下经 `EngineManager.adapterFor` 路由至 Edge 后端并共享增量 spool、缓存修订与健康统计。应用内与系统 TTS 经 `Mp3FrameFramer` 与 `Mp3PcmDecoder.Stream` 边收边解并走 `MultiSegmentSynthesizer` 增量 spool 交付（正常完成后写缓存，发生首批 PCM 后续传则保守跳过缓存）；HTTP 转发传入 `incrementalDelivery = false`，在整句 WAV 响应写出前保留中途断流换新连重试与备用音色回退能力；握手 403 校时重试一次，401/403/429 终止常规重试。
  - **微软 Embedded**：模型位于 `microsoft/<voiceCode>`，按 `microsoft/<voiceCode>/license.txt` → `microsoft/license.txt` → `license.txt` → 全局加密许可证读取，SDK 与原生扩展库须同为 `1.37.0`（打包时排除未使用的 4 个 SR/KWS 原生库）。
  - **独立在线服务（MiMo）与在线语音包**：共用 `OnlineEngineAdapter` 调度、凭据核对与脱敏 `OnlineNetworkTiming` 阶段诊断；`http-audio` 对公网强制 HTTPS、对本机/私有局域网允许明文 HTTP，并支持 `GET query`、`POST json`、`POST form` 及单遍内联占位符模板；原版双 YAML 按引擎独立绑定内置安全连接（不求值 YAML 模板），`bdotts` 自动提取数字 `per`。独立服务支持解耦保存与只读「测试连接」、`/models` 开放式检索（`OnlineModelAdvisor` 仅做推荐置顶与温和提示，不锁死新模型或多厂商命名）、运行期 HTTP 200 纯文本先记账再抛不可重试 `SynthesisError.MODEL_MISMATCH` 立即急停，以及单服务最多 10 个加密 Key 的三入口共用多 Key 调度（`ServiceKeyScheduler`：轮询/顺序备用/固定、单 Key 独立 429 冷却、仅对确定前置拒绝 401/402/429 有界安全切换、双层日限与内存 `inFlightChars` 防超发）。官方 MiMo `mimo-v2.5-tts` 走 `MimoStream` SSE，其余 `mp3`（`Mp3PcmDecoder.Stream`，无临时文件）、`wav`（`OnlineWav.Stream` 跨块连续重采样）与百度多段（`BaiduSpeech.synthesizeStream`）统一串接 `PcmSpeedProcessor.Stream`。`MultiSegmentSynthesizer` 向应用内朗读与系统 TTS 增量交付，已交付部分音频后不整段重放。HTTP 转发收齐整句后返回 WAV。合成器不自动重试需账号的音色。认证音色的缓存通过 `cacheRevisionFor` 指纹隔离，命中前及回放中核对凭据。草稿试听与音色校验绕过缓存。协议细节见 [ONLINE_SERVICES](ONLINE_SERVICES.md)、[语音包入库放宽笔记](../.agents/notes/implemented/feature/2026-12-19-relax-voicepack-import-and-http-audio-rules.md) 与 [认证在线音色受控持久缓存](../.agents/notes/implemented/architecture/2026-12-19-authenticated-online-audio-cache.md)。
- **音色身份、注册与整理（`VoiceRegistry` / `VoiceCurationRepository`）**：唯一格式 `noveltts:<packId>:<engineCode>:<voiceCode>`，精确匹配，旧 `multitts:` 引用原样保留并提示失效。`VoiceRegistry` 对原版多引擎包按 `engineCode` 独立解析连接、账号与试听证据状态。`VoiceOverrides` 是语音包整理数据源，`OnlineServiceStore` 是在线服务音色的启用、收藏与分类数据源；来源无关的 `VoiceCurationRepository` 将整理操作分流写回对应数据源，`SourceVoicesPage` 是两类来源共用的管理界面。服务启停与单音色隐藏保持不同状态。`PackYaml` 按内容缓存解析，系统 TTS / HTTP 的 `VoiceCatalog` 保留 5 秒可用性快照；不可用音色不暴露给系统。格式细节见 [VOICE_PACK_FORMAT](VOICE_PACK_FORMAT.md) 与[统一整理实施笔记](../.agents/notes/implemented/architecture/2026-12-13-unified-voice-curation-across-sources.md)。
- **系统 TTS**。`NovelTtsService` 仅在框架合成线程按 `maxBufferSize` 回调。`SynthesisCallbackPump` 在刷出尾块和查询平台完成状态后复核停止与错误。平台停止不补发完成，通知停止丢弃剩余音频并报告错误。调用 `done()` 前或确认平台已完成时原子关闭请求，迟到的停止不再取消合成或记录终止。详细日志在请求结束时保留最长和最后一次音频调用的耗时与返回值。`CHECK_TTS_DATA` 只返回去重 ISO3 locale（不可混入音色 ID），服务声明须含 `CATEGORY_DEFAULT`。
- **HTTP 转发**。`ForwardServer` 默认关闭、绑定 `127.0.0.1`，由前台服务持有，协议见 [HTTP_API](HTTP_API.md)。`SettingsStore` 在创建监听前初始化进程内共享的超时值，普通设置和备份恢复写入时同步更新。接入线程在 `accept()` 返回后直接读取该值并固定本次总预算，无需等待配置锁。工作线程读取合成配置时的等待仍计入预算。详细日志用监听端口和本机源端口关联同期队列。新监听不接管旧监听的连接。`ForwardRequestContext` 在同一临界区确定唯一结果并移交取消句柄。规则客户端按异常类型区分超时、进程不可用和输入超限。响应开始后不再尝试错误响应。
- **HTTP 缓存与顺序** — 同一配置下的重叠请求可以在入口独享的预取线程读取整笔已就绪的缓存，最多同时持有 8 个批次的租约。切章标题、人物发现、权限或配置变化及部分命中均按原计划线程串行处理。上游调用继续在串行计划中复查缓存。`ForwardDialogueOrder` 按计划提交顺序应用角色继承状态。只有完整刷新 WAV 且请求成功结束，才能更新或清空该状态。前序写回失败时仍释放已成功的后序状态。详见[停声修复与边界](../.agents/notes/implemented/bug-fix/2026-12-29-i025-staged-playback-recovery.md)。

## 数据存储

| 数据 | 位置 | 约束 |
| --- | --- | --- |
| 全局角色 / 替换规则 | `files/config/roles.json`、`replacements.json` | schema 2，原子写 + `.bak`；损坏保留 `.corrupt` 拒绝覆写 |
| 全局性别提示规则 | `files/config/gender-hints.json` | schema 1（用户列表 + `builtinEnabled`），损坏隔离 |
| 按书人物与声音池 | `files/config/book-roles.json` | 内部 schema 1（限 2 MiB / 100 书 / 5000 人物 / 64 池 / 16 别名） |
| 逐音色覆盖 / 在线服务 | `files/config/voice-overrides.json`、`online-services.json` | schema 1；服务文件不含 Key |
| 加密凭据 | `noveltts.secrets`、`noveltts.online.secrets` | Keystore AES-GCM（`noveltts:v1:`），只读兼容旧 `multitts` 密文 |
| 普通偏好 / 续读 / 正文 / 筛选 | `noveltts`、`noveltts.reading`、`noveltts.text`、`noveltts.voice.filters` | 大字段分文件防抖写；`ReadingWriteQueue` 保序提交 |
| 诊断日志 | `files/diagnostics/` | 每日 JSONL，跨日期按总字节数淘汰最旧分片，默认 2 MiB。单片为总容量的 1/16，基础最多 256 KiB，详细最多 1 MiB。实时窗口按写入顺序发布，日志页倒序展示，历史按快照每页最多 500 条匹配记录 |

详细模式下，接收、取消、超时和关键计时独立于普通日志的每秒额度。系统 TTS 区分首次音频和首次正文交付，并记录 `PlaybackForegroundService` 启动、保温调度/复用/到期、停止请求与实际释放锁；HTTP 区分首块合成音频、完整响应写出、监听启停、当前阶段和 `response-bytes-written`；Edge 通过 `edge-turn` 关联尝试序号、连接、发送时剩余预算和首帧及首 PCM 耗时，另记录连接年龄、淘汰原因及首批 PCM 后 `edge-resume-start/success/fail/cache-skip`。指标边界见[停声诊断](../.agents/notes/implemented/bug-fix/2026-12-17-playback-diagnostic-timeline.md)与[关键观测点决策](../.agents/notes/implemented/bug-fix/2026-12-26-edge-resume-fgs-and-forwarding-observability.md)。

### 配置兼容与恢复细节

- `RuleJsonCodec` 统一承担存储、导入与草稿编解码；局部修改必须在配置锁内重读最新盘面并校验编辑基线（乐观并发）。
- 替换导入支持 schema 2 JSON、MultiTTS YAML 与含唯一 `replaces.yaml/yml` 的 ZIP（限 1 MiB / 5000 条，角色 JSON 限 500 条）；`ReplacementConflicts` 按查找/正则/范围/目标比较冲突，支持「保留已有」「使用本次」「全部保留」并保留来源字段。
- 应用备份仅读写 schema 2（限 4 MB），通过 `RestoreTransaction`（journal + `.bak`）全量原子还原并支持冷启动故障恢复；默认不导出凭据，系统云备份已禁用。

## 界面与播放交互契约

- **声音来源与联网方式**。「语音包 / 在线服务」区分管理入口。已安装语音包独立分组，按注册音色的 `VoiceDescriptor.isOnline` 显示离线、在线或混合，格式和引擎信息放在详情。未注册声明只在「全部」可见，隐藏、可用性与费用条件独立显示。选声与声音池共用 `voiceSourceHeader` 吸顶标题与 `VoiceSourceSection`，按 `sourceKey` 统计当前筛选结果。朗读工作台显示所选音色的联网方式与来源。导入按包 ID、内容版本和安装时间定位，当前会话的覆盖导入保留包顺序。详情见[语音包分组](../.agents/notes/implemented/feature/2026-12-15-voice-pack-grouping-and-availability.md)和[共享筛选](../.agents/notes/implemented/feature/2026-12-01-shared-voice-filters.md)。

- **主题与分层材质（`NovelTtsTheme` / `GlassChrome` / `SurfacePrimitives`）**：浅色宣纸画布（`#F7F5F0`）、深色暖夜墨底（`#111110`）与可选纯黑 OLED 深色（`pureBlackDark` 随 schema 2 备份迁移），默认主色为低饱和「书墨青」，接入 `NovelTtsTypography`（中文 1.6× 阅读行高与 `tnum` 等宽数字）及 `enableEdgeToEdge()`。全仓统一使用无外描边的 `InsetGroupedSection` 与平面阅读面；顶栏与底部播控/导航坞采用零依赖 `GlassChrome`（Android 12+ 小区域 `GraphicsLayer` + `RenderEffect` 后景模糊，低版本与减少透明/省电自动降级为半透明羽化），底部轻弹层保留 `AppModalBottomSheet` 顶部安全区外置不变量并在 API 31+ 启用 `FLAG_BLUR_BEHIND`。
- **四层导航宪法（`NovelTtsScreen` / `PageNavigation`）**：底栏四入口为「朗读 / 角色 / 声音 / 设置」（无左侧汉堡抽屉，重选当前 Tab 平滑回顶）；朗读页首位是「旁白」和「默认对话」两个独立入口，窄屏或大字上下排列，显示音色及来源，点击进入原声部设置。配音规则、管理角色与全局调节排在下方，仅默认折叠调节滑块；角色页顶部分为「配音规则 / 全局角色 / 替换规则」三段（内置不可删除的跨书「默认规则」`BookRoleProfile.DEFAULT_ID`，满 100 套旧书库升级无损；配音规则首页提供花名册人数直达、待确认候选和音色待处理筛选，保留高频「声音池 / 发现候选 / 忽略池」，低频全局的「说话人词表」与「性别提示」拆除原大抽屉并统一进 L2 推送页 `AdvancedRecognitionPage`，从 `⋯` 菜单及「设置 → 朗读行为」直达）；跨来源音色管理（`SourceVoicesPage`）、在线批量测试（`VoiceCheckPanel` / `voiceCheckFilter`）、在线服务与音色编辑器（`OnlineEditor`）、声音池（`VoicePoolPage` 与 `VoicePickerSheet` 共用按来源分组的无胶囊 `VoiceSelectRow`）、防误触忽略池、合并后的「氛围与音效」（切章音效置顶且支持 `0–200%` 增益）及诊断日志统一纳入单顶栏推送栈并保留悬浮迷你播控。`OnlineServicesPage` 只保留精简服务卡片（含真实 Key 计数与策略简称）；草稿音色试听与模型试听验证均以 `draftPreview = true` 调用既有合成器，不更新注册目录、`OnlineVoiceAccess` 或持久音频缓存，只按实际请求记录服务与单 Key 用量。顶栏「主题」、规则切换、来源筛选与模型选择（`ModelPickerSheet`）采用就地轻弹层，不破坏返回栈。
- **播放控制（`ReadingControls`）**：朗读页与迷你播放条共用状态机（空闲 / 准备中 / 朗读中 / 已暂停 / 试听中 / 可恢复失败）；`stopPreview` 仅停试听不清空暂停会话；全局滑块拖动更新局部草稿、松手保存，物理音量键固定调节媒体音量；清空正文、移出单首 BGM 与移出单条忽略称呼均支持就地撤销。
- **设置与手动检查更新**：设置首页按「朗读与听感 / 外观 / 接入其他应用 / 合成与维护 / 关于」5 组无重复呈现（移除重复「在线服务」，收拢「诊断日志」，合并 BGM 与切章音效至「氛围与音效」且在朗读页顶栏提供直达）。备用音色归入系统语音，最近文本和缓存管理归入备份与缓存。切章控制可展开，歌单与单曲增益分别设置，清空只移除歌单与文件夹记录。「关于与更新」（`SettingsDetailPage.ABOUT`）仅在用户手动点击时查询 `mrliergou/Noveltts` 最新正式版 Release（复用 OkHttp + `ETag` 304 缓存，`403/429` 限流时自动 `HEAD /releases/latest` 读取正式版标签，强制 HTTPS 与 GitHub 域白名单，零新增权限）。

- **诊断日志设置与分享**。设置首页和日志页共用 `MainUiState.logVerbosity`、`logDiskMiB`，由 `MainViewModel` 同步偏好与日志器。记录模式控制新事件，查看筛选只控制当次结果。基础、详细共用容量，关闭保留历史。实时复制和导出使用当前筛选结果。历史复制限本页，跨页导出前确认，导出沿用打开历史时的快照和当前筛选。剪贴板标为敏感，复制与导出经过同一旧归属明细隔离。见[日志设置与分享范围](../.agents/notes/implemented/feature/2026-12-28-log-settings-discoverability-and-capacity-label.md)。
- **音频来源与阅读器状态**：诊断日志列表从既有「已输出」记录的 detail 显示「NovelTTS 缓存 / 合成」，不增加采集或持久化字段，复制和导出保留该事件的原始记录。HTTP 转发待机通知保留一行监听信息，最近 120 秒内可附上次角色和音色。独立音乐共享通知时，展开可见转发信息。当前接口没有阅读器播放回报，待机通知不推断缓存播放状态，也不附停声处理步骤。通知与日志的具体边界见[动态通知](../.agents/notes/implemented/feature/2026-12-14-stateful-icon-cues-and-live-notifications.md)及[日志分级](../.agents/notes/implemented/feature/2026-12-12-diagnostics-log-verbosity-tiers.md)。

## 进程、权限与关键取舍

- **双进程与服务**。主进程承载 UI、三入口和合成，`:rules` 仅执行用户正则。`PlaybackForegroundService` 承载朗读；系统 TTS 最后一个 lease 关闭后保留 30 秒保温窗口，窗口内新 lease 复用服务，仅 `SYSTEM_TTS` 来源保温，到期停止并释放 WakeLock/WiFiLock，旧实例销毁保留待重启的保温截止时间与通知快照。`ForwardForegroundService` 按需承载转发（`specialUse`）和独立音乐（`mediaPlayback`），共用一张通知；当用户开启可选 `forwardFreezeGuard` 且转发处于活跃窗口时，`ForwardFreezeGuard` 按需运行 8 kHz 单声道全零 `MODE_STATIC` 循环 `AudioTrack`（永不申请音频焦点、连续 5 分钟无请求自动停用、独立音乐播放时自动让位）并同步补齐 `mediaPlayback` 前台服务类型。单独播放不启动监听。成功关闭正在运行的转发后按 `bgmStopWithForward`（默认开启）结束独立播放。继续播放默认从当前曲目开头开始，开启 `bgmRememberPosition` 才在本次会话内保留同曲进度，备份仅包含偏好。
- **权限**：`INTERNET`、`FOREGROUND_SERVICE*`、`POST_NOTIFICATIONS`、`WAKE_LOCK`、`ACCESS/CHANGE_WIFI_STATE`；显式 `tools:node="remove"` 移除微软 SDK 合并进来的 `RECORD_AUDIO`。
- **不可破坏取舍**：无数据库（JSON 易备份恢复）、引号不跨段（网文容错）、正则子进程强隔离、主身份固定 `noveltts:`、不可用音色不暴露给系统。
