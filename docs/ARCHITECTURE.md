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

三入口通过 `EntryDependencies.create` 独立持有设置、仓库、注册表与合成器并负责关闭，共享进程内配置锁、`:rules` 执行进程与 `BackendScheduler`；开始朗读时冻结规则与合成设置，BGM 通过进程级 `BgmCoordinator` 在应用内与系统 TTS 播放期实时响应调节（HTTP 转发不混入）。

## 源码布局

源码位于 `app/src/main/java/app/noveltts/`：

| 包 | 职责 | 主要文件 |
| --- | --- | --- |
| （根） | 入口与路由 | `MainActivity.kt`、`NovelTtsApplication.kt` |
| `runtime` | 三入口依赖工厂与关闭 | `EntryDependencies.kt` |
| `domain` | 纯 Kotlin 文本规划、归属、偏好/性别提示与校验 | `TextPipeline.kt`、`SpeakerAttribution.kt`、`SpeakerEvidence.kt`、`SpeechCues.kt`、`DialogueSessionMemory.kt`、`SynthesisPlanBuilder.kt`、`BookRoles.kt`、`CharacterDiscovery.kt`、`Rules.kt`、`VoicePreference.kt`、`GenderHintRules.kt`、`RuleValidation.kt`、`ReplacementBudget.kt`、`Hashes.kt` |
| `rules` | 非导出 `:rules` 子进程正则执行与白名单序列化 | `RulesProcessService.kt`、`RulesProcessClient.kt`、`RuleWire.kt` |
| `engine` | 多段合成、并发调度、重试与诊断日志 | `MultiSegmentSynthesizer.kt`、`EngineManager.kt`、`BackendScheduler.kt`、`RetryPolicy.kt`、`DiagnosticsLog.kt` |
| `engine.edge` | Edge Read Aloud 与流式 MP3 解码 | `EdgeTtsEngine.kt`、`EdgeGec.kt`、`EdgeFrames.kt`、`Mp3FrameFramer.kt`、`Mp3PcmDecoder.kt` |
| `engine.online` | HTTPS/SSE 流式在线合成、连续 WAV 重采样、本地 WSOLA 变速与目录 | `OnlineEngineAdapter.kt`、`OnlineWav.kt`、`OnlineNetworkTiming.kt`、`BaiduSpeech.kt`、`MimoSpeech.kt`、`MimoStream.kt`、`PcmSpeedProcessor.kt`、`SpeakerDirectory.kt`、`DeviceAuthorization.kt` |
| `engine.microsoft` | 微软 Embedded Speech 离线后端 | `MicrosoftEmbeddedEngine.kt` |
| `engine.api` | 后端契约、24 kHz PCM/WAV/SSML 工具与预算 | `EngineApi.kt`、`PcmAudio.kt`、`ResourceBudget.kt` |
| `data` | JSON 深度/空串校验与原子写盘 | `JsonInput.kt`、`JsonStrings.kt`、`AtomicFiles.kt` |
| `data.voicepack` | 双 YAML / `online.yaml` 解析、包内许可证与注册表 | `VoicePackStore.kt`、`OriginalPackParser.kt`、`PackYaml.kt`、`OnlinePack.kt`、`PackInput.kt`、`VoiceRegistry.kt`、`VoiceOverrides.kt` |
| `data.online` / `ui.online` | 独立在线服务配置、余额/每日限额守卫与界面 | `OnlineService.kt`、`OnlineServiceStore.kt`、`OnlineUsageGuard.kt`、`OnlineServicesViewModel.kt`、`OnlineServicesPage.kt` |
| `data.config` | 规则、按书人物、BGM 歌单、替换/角色导入冲突、草稿与续读 | `RulesRepository.kt`、`RuleJsonCodec.kt`、`BookRolesRepository.kt`、`BookLibraryJson.kt`、`BgmModels.kt`、`BgmPlaylistRepository.kt`、`RuleMutations.kt`、`RulesImport.kt`、`ReplacementImport.kt`、`ReplacementConflicts.kt`、`ReadingSnapshot.kt` |
| `data.settings` | 偏好与 Keystore 加密凭据 | `SettingsStore.kt`、`SecretStore.kt` |
| `data.backup` | 应用备份（schema 2）与跨文件恢复事务 | `BackupManager.kt`、`BackupSettings.kt`、`RestoreTransaction.kt` |
| `data.cache` | 音频缓存与活动文件引用保护 | `AudioCache.kt`、`CacheManager.kt`、`ActiveAudioFiles.kt` |
| `data.update` | 手动检查 GitHub 正式版 Release 与版本比较 | `AppUpdateChecker.kt` |
| `service` | 系统 TTS 服务与前台保活服务 | `NovelTtsService.kt`、`SynthesisCallbackPump.kt`、`PlaybackForegroundService.kt`、`ForwardForegroundService.kt` |
| `forward` | 本机 HTTP/1.1 服务与 Legado 导出 | `ForwardServer.kt`、`ForwardProtocol.kt`、`TtsHttpHandler.kt`、`ForwardPcmCollector.kt`、`LegadoIntegration.kt` |
| `audio` | 应用内与系统 TTS 伴播 BGM、音频焦点与 MediaSession | `BgmPlayer.kt`、`BgmCoordinator.kt`、`BgmQueue.kt`、`BgmSafHelper.kt`、`PlaybackAudioPolicy.kt` |
| `ui` | 单一不可变 `MainUiState`、各 `*Operations`、导航与播放控制 | `MainViewModel.kt`、`MainUiState.kt`、`PageNavigation.kt`、`AppPlaybackController.kt`、`ReadingRequest.kt`、`RuleOperations.kt`、`BookOperations.kt`、`PackOperations.kt`、`DataOperations.kt`、`CacheOperations.kt` |
| `ui.workbench` / `ui.books` | 工作台、默认声音配置与按书人物管理 | `WorkbenchPage.kt`、`RoleConfigSheet.kt`、`BookRolesPage.kt`、`BookEditorSheet.kt` |
| `ui.rules` | 全局角色、替换规则、共用编辑器与性别提示弹层 | `RolesPage.kt`、`ReplacementsPage.kt`、`RuleEditorSheet.kt`（全局角色与替换共用）、`GenderHintRulesSheet.kt`、`ImportConflictSheet.kt`、`RuleGroupPickerSheet.kt` |
| `ui.packs` / `ui.settings` / `ui.common` | 语音包管理、设置详情页与公共选声/偏好组件 | `PacksPage.kt`、`PackVoicesSheet.kt`、`OnlinePackDialog.kt`、`SettingsPage.kt`、`SettingsSections.kt`、`SettingsPlaybackSections.kt`、`SettingsAboutSection.kt`、`DataManagementPage.kt`、`VoicePickerSheet.kt`、`VoicePreferenceControls.kt` |

`MainUiState` 是唯一聚合状态快照（由 `NovelTtsApplication` 持有的 `ViewModelStore` 维持，重建 Activity 不中断朗读），各 `*Operations` 与 `AppPlaybackController` 在同一 `StateFlow` 上原子更新。

## 文本管线与角色规则

`TextPipeline` 顺序：文本规范化 → 全文替换 → **按段落**识别引号（不跨段，未闭合至段尾） → 说话人归属 → 旁白/对话替换与分句 → 单段字数切分 → 旧式规则补缺 → 指定角色替换与纯标点过滤 → 生成稳定片段 ID 与最终音色解析。

### 角色配置的作用域

| 配置 | 生效范围与优先级 | 存储归属 |
| --- | --- | --- |
| 旁白 / 默认对话 | 未命中角色的对应片段；不可删除 | `SettingsStore` |
| 本书人物 / 声音池 | 当前书籍最高优先，命名证据覆盖重叠全局规则；`withRules` 映射为临时 AUTO 规则 `book:<bookId>:<charId>` | `book-roles.json`（内部 schema 1） |
| 全局角色 | 跨书生效，未选书时独立生效；「加入全局」生成独立副本 `shared:<bookId>:<charId>` | `roles.json`（schema 2） |
| 替换规则 | 全局共用；全文在归属前，旁白/对话在 AUTO 后，角色定向在归属后 | `replacements.json`（schema 2） |
| 全局性别提示规则 | 作用于本书与全局未指定偏好人物；仅作建议与首次池分配参考，不覆写 `voicePreference` 或已有绑定 | `gender-hints.json`（schema 1） |
| 阅读方案 | 切换默认音色、倍率与启用分组，不切书、不复制人物表 | `ReadingProfiles` 与偏好 |

- **测试范围差异**：工作台预览携带当前书籍；全局角色/替换编辑器的草稿测试仅基于全局规则，不带入当前书籍且不落盘。
- **说话人归属（`SpeakerAttributor` / `SpeakerEvidence` / `SpeechCues` / `DialogueSessionMemory`）**：与发现器共用中文说话线索与句内引用过滤（旁白句内短强调引号保持旁白、逗号夹引双侧共享说话人），支持相邻「职业/头衔 + 真名」同位语优先归真名、已知主体后的有界短情绪/动作谓语宽容归属、本人身心/声音所有格放行与带双守卫的 `他/她` 性别感知代词消解；优先级为「明确说话（含主语/听者/感官辨析，前后冲突放弃） > 弱动作提及（排除听者/宾语/他人所有格/否定/转述） > 带双守卫代词消解 > 纯旁白段唯一主语承接 / 沿用上一说话人（`INHERIT`，可在设置切回 `DEFAULT_VOICE`） > 旧式规则 > 默认对话」。系统 TTS 与 HTTP 转发在 `INHERIT` 模式下共用纯内存短时会话记忆（仅存角色 ID 指针与计数，90 秒 TTL，切书、改配置、`onStop()`、未知新人入场或章标题/弹幕线索即重置，预览/试听严格绕过，经 `RuleWire` 透传 `:rules`）；单次分析受 2048/512 字与 128 匹配预算保护。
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

- **多段合成与调度（`MultiSegmentSynthesizer` / `BackendScheduler`）**：统一输出 24 kHz 16-bit 单声道 PCM。三入口经 `OnlineSynthesisBatches` 合并相邻同属性在线短段（上限 `min(96, 单段上限)`）。进程共享调度器限 2 活动 + 8 等待（前台优先于预取）；单段预算 `20s + 字数×150ms`（夹在用户超时与 300s 间），各层设压缩 16 MiB / 原始 PCM 64 MiB / 归一化与临时文件 16 MiB / HTTP 总输出 32 MiB 上限。缓存键为全参数与内容版本 SHA-256，活动文件引用计数保护。
- **后端要点**：
  - **Edge**：按端点维护空闲 WebSocket 连接池（TTL 25 s / 总寿命 240 s，复用未出声前失败自动新建重试），经 `Mp3FrameFramer` 与 `Mp3PcmDecoder.Stream` 边收边解并走 `MultiSegmentSynthesizer` 增量 spool 交付（完成后照常写缓存）；握手 403 校时重试一次，401/403/429 终止常规重试。
  - **微软 Embedded**：模型位于 `microsoft/<voiceCode>`，按 `microsoft/<voiceCode>/license.txt` → `microsoft/license.txt` → `license.txt` → 全局加密许可证读取，SDK 与原生扩展库须同为 `1.37.0`。
  - **独立在线服务（MiMo）与 HTTPS 语音包**：共用 `OnlineEngineAdapter` 调度、凭据核对与脱敏 `OnlineNetworkTiming` 阶段诊断；官方 MiMo `mimo-v2.5-tts` 走 `MimoStream` SSE，其余 `mp3`（`Mp3PcmDecoder.Stream`，无临时文件）、`wav`（`OnlineWav.Stream` 跨块连续重采样）与百度多段（`BaiduSpeech.synthesizeStream`）统一串接 `PcmSpeedProcessor.Stream` 并经 `MultiSegmentSynthesizer` 增量 spool 交付（首音前失败走重试/备用音色，首音后失败不整段重放，非账号音色正常写缓存）。协议细节见 [ONLINE_SERVICES](ONLINE_SERVICES.md)。
- **音色身份与注册表（`VoiceRegistry`）**：唯一格式 `noveltts:<packId>:<engineCode>:<voiceCode>`，精确匹配，旧 `multitts:` 引用原样保留并提示失效。包内音色覆盖（`VoiceOverrides`）与独立服务 `ServiceVoice.gender` 分开持久化，互不遮蔽。`PackYaml` 按内容缓存解析，系统 TTS / HTTP 的 `VoiceCatalog` 保留 5 秒可用性快照；不可用音色不暴露给系统。格式细节见 [VOICE_PACK_FORMAT](VOICE_PACK_FORMAT.md)。
- **系统 TTS 与 HTTP 转发**：`NovelTtsService` 仅在框架合成线程按 `maxBufferSize` 回调；`CHECK_TTS_DATA` 只返回去重 ISO3 locale（不可混入音色 ID），服务声明须含 `CATEGORY_DEFAULT`。`ForwardServer` 默认关闭、绑定 `127.0.0.1`，由前台服务持有，协议见 [HTTP_API](HTTP_API.md)。

## 数据存储

| 数据 | 位置 | 约束 |
| --- | --- | --- |
| 全局角色 / 替换规则 | `files/config/roles.json`、`replacements.json` | schema 2，原子写 + `.bak`；损坏保留 `.corrupt` 拒绝覆写 |
| 全局性别提示规则 | `files/config/gender-hints.json` | schema 1（用户列表 + `builtinEnabled`），损坏隔离 |
| 按书人物与声音池 | `files/config/book-roles.json` | 内部 schema 1（限 2 MiB / 100 书 / 5000 人物 / 64 池 / 16 别名） |
| 逐音色覆盖 / 在线服务 | `files/config/voice-overrides.json`、`online-services.json` | schema 1；服务文件不含 Key |
| 加密凭据 | `noveltts.secrets`、`noveltts.online.secrets` | Keystore AES-GCM（`noveltts:v1:`），只读兼容旧 `multitts` 密文 |
| 普通偏好 / 续读 / 正文 / 筛选 | `noveltts`、`noveltts.reading`、`noveltts.text`、`noveltts.voice.filters` | 大字段分文件防抖写；`ReadingWriteQueue` 保序提交 |
| 诊断日志 | `files/diagnostics/` | 按天 JSONL，512 KB 轮转，脱敏路径/URL/凭据/正文 |

### 配置兼容与恢复细节

- `RuleJsonCodec` 统一承担存储、导入与草稿编解码；局部修改必须在配置锁内重读最新盘面并校验编辑基线（乐观并发）。
- 替换导入支持 schema 2 JSON、MultiTTS YAML 与含唯一 `replaces.yaml/yml` 的 ZIP（限 1 MiB / 5000 条，角色 JSON 限 500 条）；`ReplacementConflicts` 按查找/正则/范围/目标比较冲突，支持「保留已有」「使用本次」「全部保留」并保留来源字段。
- 应用备份仅读写 schema 2（限 4 MB），通过 `RestoreTransaction`（journal + `.bak`）全量原子还原并支持冷启动故障恢复；默认不导出凭据，系统云备份已禁用。

## 界面与播放交互契约

- **导航与页面（`NovelTtsScreen` / `PageNavigation`）**：底栏四入口为「工作台 / 角色 / 声音 / 设置」，抽屉包含替换、诊断日志与系统语音设置；`PageNavigation` 在 `MainUiState` 维护轻量来源栈（不落盘），抽屉动画期间与编辑弹层优先拦截返回键，详情页单顶栏且隐藏底栏，保留迷你播放条。
- **播放控制（`ReadingControls`）**：工作台与迷你播放条共用状态机（空闲 / 准备中 / 朗读中 / 已暂停 / 试听中 / 可恢复失败）；`stopPreview` 仅停试听不清空暂停会话；工作台全局滑块拖动更新局部草稿、松手保存，物理音量键固定调节媒体音量。
- **核心编辑与弹层**：
  - `RoleConfigSheet.kt` 仅编辑旁白/默认对话；`RuleEditorSheet.kt` 为全局角色与替换共用编辑器；`BookEditorSheet.kt` 编辑书名、声音池与人物；`GenderHintRulesSheet.kt` 管理全局性别提示与实时测试；`VoicePickerSheet.kt` 共享筛选与按有效偏好排序；底部弹层统一使用 `AppModalBottomSheet`（安全区外置测量），交互行热区 ≥ 48 dp，图标统一使用 `AppIconGlyph`。
- **设置与手动检查更新**：设置首页按「个性化 / 朗读 / 连接与声音 / 数据与高级 / 关于」分组；「关于与更新」（`SettingsDetailPage.ABOUT`）仅在用户手动点击时查询 `mrliergou/Noveltts` 最新正式版 Release（复用 OkHttp + `ETag` 304 缓存，`403/429` 限流时自动 `HEAD /releases/latest` 读取正式版标签，强制 HTTPS 与 GitHub 域白名单，零新增权限）。

## 进程、权限与关键取舍

- **双进程与服务**：主进程承载 UI/三入口/合成，`:rules` 仅执行用户正则；前台服务为 `PlaybackForegroundService`（`mediaPlayback`）与 `ForwardForegroundService`（`specialUse`）。
- **权限**：`INTERNET`、`FOREGROUND_SERVICE*`、`POST_NOTIFICATIONS`、`WAKE_LOCK`、`ACCESS/CHANGE_WIFI_STATE`；显式 `tools:node="remove"` 移除微软 SDK 合并进来的 `RECORD_AUDIO`。
- **不可破坏取舍**：无数据库（JSON 易备份恢复）、引号不跨段（网文容错）、正则子进程强隔离、主身份固定 `noveltts:`、不可用音色不暴露给系统。
