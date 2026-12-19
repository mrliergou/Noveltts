# Agent Note: 全仓代码审查缺陷修复与热路径性能优化

Status: implemented

## Problem

在完成 `1.2.5-beta.1` 的 Edge 流式解码与 `:rules` 缓存、角色识别引擎重构及通用在线流式加速管线第一阶段后，对全部 185 个生产 Kotlin 源文件（32,993 行）执行全仓深度审查，确认存在一批可复现的并发竞态、资源/超时缺陷与热路径性能瓶颈：

1. **流式、连接池与服务并发缺陷**：`MultiSegmentSynthesizer.streamGrowing` 先读 `available(offset)` 再读 `outcome`，并发结束时可能静默截断尾段 PCM；`EdgeTtsEngine` 先归还连接池再清 `activeSocket`、`onClosing` 原样回传 `1005` 保留码且握手不可取消；`OnlineEngineAdapter` 对非 MiMo 在线包未覆盖 OkHttp 默认 10 秒 `readTimeout`；`Mp3PcmDecoder.Stream` 存在 `configure`/`start` 失败泄漏原生 `MediaCodec` 与非 24 kHz 帧边界断相；`RulesProcessClient` 异常路径漏投 `idleUnbind` 与漏删临时文件；`ForwardForegroundService` 每秒巡检在端口重绑瞬间可能误杀自身；`MicrosoftEmbeddedEngine.cancel()` 与 `finally { close() }` 缺少互斥；`BackendScheduler` 遇 `Error` 永久泄漏并发槽；`DiagnosticsLogger.attachStore()` 存在双线程泄漏竞态且 `clear()`/`detachStore()` 可能挂起 `FlushCommand`。
2. **规则、预算与备份边界缺陷**：`OnlineBudgetGuard` 换 API Key 后残留旧低余额缓存且余额接口报错无退避；`ReplacementBudget.replace` 用 Unicode `isDigit()` 误吞 `$0０` 全角数字；`RuleValidation` 命名分组扫描未跳过转义/字符类；`BackupManager.parse` 对显式 JSON `null` 抛裸 `JSONException` 且漏备份 `packSpeedMultiplier`/`onlineServiceSpeedMultiplier`；`SettingsStore.commitValues` 校验失败可能泄漏 `forwardToken`；`SpeechCues.SINGLE_SURNAMES` 混入复姓拆字 `'第'`/`'五'`；`DialogueSessionMemory.rolesDigest` 漏含分组启停与 `matchMode` 且未防系统时钟回拨；`OnlineAccounts.stamp` 与 `VoicePackStore.matchesRevision` 缺少损坏容错。
3. **热路径性能与界面层问题**：`PcmSpeedProcessor.Stream` 每 10 ms（480 字节）回调写盘、`SynthesisCallbackPump` 每句尾端无条件多睡 25 ms、`SpoolAttempt.available()` 10 ms 睡眠轮询、`ReplacementBudget.replace` 对零命中规则全量拷贝 `StringBuilder`、系统 TTS/HTTP 未开启发现时仍读盘枚举规则；界面层存在 `GenderHintRulesSheet` 滑动关闭捕获过时 `dirty`、`LogPage` 缺少 Android 15 安全区边距与稳定列表键、`MainActivity` 根节点全量订阅 `MainUiState`、`MainViewModel` 重复启前台服务与主线程持配置锁写入等隐患。

## Decision

一次性分三批落地全部修复，并针对全部改动执行第二轮独立反向 Bug 复审、现场收口 6 处复审检出的新边界，保持既有存储 schema、备份格式与 `:rules` 隔离边界 100% 兼容：

### 1. 引擎、流式与服务并发修复

- **`MultiSegmentSynthesizer`**：`streamGrowing` 改为先读 `outcome` 再读 `available(offset)`（确保尾块全部排干），按 `VoicePackEvents.revision` 门控账号校验；`SpoolAttempt.available()` 改用 `ReentrantLock`/`Condition` 在 `onAudio()`/`finish()` 时即时唤醒；`onStart` 遇非法格式立即取消生产者，且所有外部 `handle.cancel()` 均移出 `@Synchronized` 持锁区；`configureCache(..., evictNow = false)` 支持同步更新 volatile 标记、异步在 `Dispatchers.IO` 执行磁盘驱逐。
- **`EdgeTtsEngine` & `Mp3PcmDecoder.Stream`**：`EdgeTtsEngine` 先 `activeSocket.compareAndSet(socket, null)` 再归还连接池，以 `returnedToPool` 防止 `shutdown()` 竞态泄漏 WebSocket，排除 `NoAudioException`/`ResourceLimitException` 避免复用连接无效重试，`onClosing` 固定回传关闭码 `1000`，握手期间登记 `pendingHandshake`/`pendingOpenLatch` 支持即时取消；`Mp3PcmDecoder.Stream` 修复 `configure`/`start` 失败释放、`releaseOutputBuffer` 放进 `try/finally`，新增连续相位跨帧重采样并在 `INFO_OUTPUT_FORMAT_CHANGED` 采样率变化时先刷尾并重置状态。
- **`OnlineEngineAdapter` & `PcmSpeedProcessor`**：对所有在线连接始终按有效超时应用 `readTimeout`/`writeTimeout`/`callTimeout`，截止时间耗尽抛 `SocketTimeoutException` 归类为超时提示；`PcmSpeedProcessor.Stream` 首块即时输出保首音，后续合并至 ~4 KiB（2048 采样）输出以减少 >90% 写入与锁竞争，同步修复 `timeStretch` 在 `speed < 1f` 时的尾部静音截断。
- **其他服务/引擎边界**：`MicrosoftEmbeddedEngine` 用 `nativeLock` 同步保护 `cancel()` 与 `finally { close() }`；`BackendScheduler` 捕获 `Throwable` 确保释放全局并发槽；`DiagnosticsLogger` 持 `storeLock` 单次初始化并在 `clear()`/`detachStore()` 排空 `FlushCommand` 倒计数；`SynthesisCallbackPump` 增加 `Event.Wake` 哨兵消除每句 25 ms 尾等；`ForwardForegroundService` 在 `commandsLock` 下检查 `!applying` 并在 `finally` 完成挂起命令；`ForwardServer` 状态字段加 `@Volatile`；`NovelTtsService` 销毁前检查 `dependenciesDelegate.isInitialized()`，且系统 TTS/HTTP 仅在 `discoverCharacters == true` 时读取发现依赖。

### 2. 规则、`:rules`、预算与数据层修复及热路径优化

- **`RulesProcessClient`**：`idleUnbind` 移入 `finally`、保护双临时文件创建失败清理、`onServiceConnected` 先检查 `dead`。
- **`OnlineBudgetGuard` & `OnlineServiceStore`**：余额缓存绑定 API Key 摘要（换 Key 立即刷新）并增加 30 秒报错退避窗口；`OnlineServiceStore` 增加内容指纹内存缓存，`RulesRepository`/`BookRolesRepository`/`OnlineServiceStore` 写入后直接刷新内存缓存，`SecretStore` 内存解密缓存上限升至 16。
- **`ReplacementBudget` & `RuleValidation` & `TextPipeline`**：`ReplacementBudget.replace` 零命中直接返回原串，分组号限定 ASCII `'0'..'9'`；`RuleValidation` 改用状态机跳过转义和字符类提取命名分组；`TextPipeline` 静态化 `normalize` 正则、按 `targetRoleId` 预索引定向替换并跳过无变更的二次分句；`SpeechCues.SINGLE_SURNAMES` 移除 `'第'`/`'五'` 与重复字；`SpeakerAttribution` 为代词消解补齐对侧 `!front.conflict`/`!back.conflict` 守卫；`DialogueSessionMemory.rolesDigest` 纳入分组启停与 `matchMode` 且 `peek` 处理时钟回拨。
- **`BackupManager` & `SettingsStore` & 包容错**：`packSpeedMultiplier`/`onlineServiceSpeedMultiplier` 纳入 `BackupSettings`、`SETTINGS_WHITELIST` 与 `commitValues` 失效通知；`BackupManager.parse` 将显式 JSON `null` 统一转为 `IllegalArgumentException`；`SettingsStore.commitValues` 先校验全部设置再改 `forwardToken`；`OnlineAccounts.stamp` 与 `VoicePackStore.matchesRevision` 增加损坏容错。

### 3. 界面层正确性、主线程解耦与重组优化

- `GenderHintRulesSheet` 用 `rememberUpdatedState` 修复滑动退出绕过丢弃确认；`LogPage` 补齐 `safeDrawingPadding()`、稳定列表 `key` 及 `exportLauncher` 异常复位；`MainActivity` 去掉重复 `ConfigurationRecovery` 且根节点仅按 `(themeMode, themeColor)` `distinctUntilChanged` 订阅。
- `MainViewModel` 将 `updateBuiltInRole`/`updateBuiltInMultipliers` 改为 `suspend fun`（`Dispatchers.IO` + `withConfigurationLock` 保持 `RoleConfigSheet` 错误捕获）、用 `Mutex` 串行化 `setKeepAwake` 并移除重复前台服务启动、`setLicense` 移至 `Dispatchers.IO`、`updatePackSpeedMultiplier`/`updateOnlineServiceSpeedMultiplier` 改调 `refreshVoices()`；`AppPlaybackController` 为 `playbackHandle` 加 `@Volatile` 并同步 `AudioTrack` 读取与 `InterruptedException` 处理；`CacheOperations.refreshCacheUsage` 移至 `Dispatchers.IO`。
- `PackOperations` 补齐 `importPack`/`refreshCatalog` 并发守卫；`PacksPage` 清除在线状态后调用 `refreshVoices()` 并按包预分组 `voices`；`RuleOperations` 补齐删角色后的 `refreshGenderHints`、`prepareReplacementImport` 加锁、`deleteGroup` 安全提示，并用 `AtomicLong` 代际号防止 `RuleEditorSheet` 防抖异步草稿写覆盖保存/放弃，关闭保留弹窗前主动 `flushPendingDraft`；`DataOperations.applyBackupRestore` 先通知 `VoicePackEvents` 再刷新；`OnlineServicesViewModel.resetDailyUsage` 加并发与异常保护；`BookRolesPage` 与 `WorkbenchPage` 将组合期状态修改移入 `LaunchedEffect`。

## Existing decisions

[流式等待与转发队列](2026-12-16-streaming-timeouts-and-forward-queue.md)补充调度任务超时取消、逻辑槽释放与提供方清理的先后顺序。

- 与[Edge 流式解码与规则缓存](../architecture/2026-12-09-edge-streaming-and-rules-ipc-cache.md)、[通用在线语音包流式加速管线](../architecture/2026-12-09-unified-online-streaming-pipeline.md)、[MiMo 增量音频交付与阶段诊断](../architecture/2026-12-05-mimo-streaming-and-stage-timing.md)、[声音参数与额度保护](../feature/2026-12-02-sound-filter-budget-and-online-params.md)、[后台加载与读盘写入隔离](../architecture/2026-12-01-background-loading-and-reading-writes.md)、[角色识别与说话人归属引擎重构](../architecture/2026-12-11-character-recognition-architecture-redesign.md)部分重叠并互链：本篇修补上述模块在全仓审查与二次反向复审中暴露的并发、超时、缓存与主线程缺陷，不改变既有架构与格式决定。
- 与同期[全仓死代码清理与低风险去冗余](../simplification/2026-12-11-dead-code-removal-and-ui-debloating.md)并行实施、职责分离。

## Alternatives considered

### 方案 A：仅修本轮 1.2.5 新引入的 3–4 处问题，其余隐患延后

改动面更小、出包更快；但 `streamGrowing` 尾音截断、非 MiMo 在线包 10 秒读超时、`OnlineBudgetGuard` 换 Key 卡死与 `ForwardForegroundService` 重绑自杀均会在真机测试在线语音包或长时听书时直接触发，集中修完并经独立反向复审后发测试包更可靠。

### 方案 B：借审查顺手引入数据库或全面重写 ViewModel

虽然可以统一存储与状态容器，但违背项目无数据库架构与[状态职责被否提案](../../rejected/architecture/2026-12-01-state-ownership-and-duplication.md)，改动风险不可控，故不采纳。

## Verification

- **全量 JVM 单元测试与 Android 仪器测试编译**：2026-12-12 运行标准 `.\gradlew.bat --console=plain :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` 全部通过（**53 套件 / 406 项：405 通过、1 项显式本机替换评估按配置跳过、0 失败、0 错误**）。
- **新增定向回归覆盖**：
  - `MultiSegmentSynthesizerTest`：10 轮快速并发 `streamGrowing` 末块写入 + `onComplete()` 验证零尾音截断；
  - `OnlineUsageGuardTest`：换 API Key 立即刷新低余额缓存，余额接口连续失败进入 30 秒退避仅发 1 次请求；
  - `BackupManagerTest`：`packSpeedMultiplier`/`onlineServiceSpeedMultiplier` 备份往返及显式 JSON `null` 严格报 `IllegalArgumentException`；
  - `TextPipelineTest`：`$0０` 保留全角数字、零命中替换直接返回原串实例、`RuleValidation` 拦截转义 `\(?<foo>` 命名分组；
  - `PcmSpeedProcessorTest`：`0.5x` 慢速尾部非零信号验证；
  - `CharacterDiscoveryTest`：复姓拆字 `'第'`/`'五'` 不误判单姓（`第五`/`五步` 为 `false`，复姓 `第五明` 为 `true`）；
  - `SpeakerAttributionTest`：`DialogueSessionMemory` 分组启停摘要变化与时钟回拨失效，及代词消解对侧冲突拦截。
- **独立反向 Bug 复审**：完成改动后另起独立只读审查遍历全部 70 个修改文件与 6 个新增文件，捕获并当场修补 6 处新引入缺陷（`Mp3PcmDecoder` 采样率切换重采样状态重置、`MainViewModel` 异步写异常与顺序、`AppPlaybackController` 异步 `configureCache` 竞态、`RuleEditorSheet` 防抖草稿丢失/复活、`EdgeTtsEngine` `shutdown` 竞态泄漏及 `NoAudio`/`ResourceLimit` 误重试、`SpeakerAttribution` 代词对侧冲突）后复跑全量单测全绿。
- **测试包构建与真机实装核验**：2026-12-12 升版构建 `1.2.5-beta.2`（`versionCode = 18`，`arm64-v8a`，`66,647,663` 字节，SHA-256 `2a3e497da4fadf29060c53f8d050ddfdde0c3ef6602a7a6de95652b647f88a3e`），经用户授权先备份手机 `files/config` 与 `shared_prefs` 后 `adb install -r` 覆盖安装至 Android 15 真机（OnePlus PJX110），核对设备 `base.apk` SHA-256 与本地包完全一致。
- **证据边界**：Android 15 真机 `LogPage` 安全区、`GenderHintRulesSheet` 手势滑动与 `MediaCodec` 硬件流式解码待 `1.2.5-beta.2` 日常实测复核。

## Consequences

- **收益**：消除流式尾音截断、非 MiMo 10 秒超时、Edge 连接池误杀/`1005` 崩溃、原生 `MediaCodec`/JNI 竞态、换 Key 余额卡死与主线程磁盘卡顿；系统 TTS 每句去掉 25 ms 尾等，变速流式减少 >90% 写盘调用，741 条替换规则零命中零拷贝。
- **代价与边界**：`OnlineEngineAdapter.openStreamSink` 为保证账号撤销即时生效，仍会在每个 ~4 KiB 合并块上校验 `accountCurrent()`（经 `OnlineServiceStore` 内存指纹缓存后开销极低）；`PcmSpeedProcessor.Stream` 合并 ~4 KiB 仅在首块之后的续块生效，以兼顾首音延迟与低系统调用；`OnlineBudgetGuard` 30 秒退避期间若余额接口瞬断后立即恢复，会在退避结束后的下一次合成再刷新。
