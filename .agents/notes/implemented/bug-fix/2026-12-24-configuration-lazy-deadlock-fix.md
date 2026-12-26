# Agent Note: 统一配置相关懒加载锁至 CONFIGURATION_LOCK 消除冷启动 AB-BA 死锁

Status: implemented

## Problem

2026-12-24 在一加 PJX110（Android 17 / `1.3.1-beta.12 (31)`）实测中，应用偶发无法打开、长时间停留在系统 `Splash Screen`，同时联动阅读器等待系统 TTS 超时触发 ANR。通过 `jdb` 实时抓取卡死进程（`PID 21838`）全部线程堆栈，确认存在一条典型的三线程 AB-BA 死锁链（历史潜伏缺陷）：

1. 进程由系统 TTS 绑定冷启动 `NovelTtsService` 后，`NovelTtsService.onCreate` 在 `catalogScope` 中异步预热 `settings.attachDiagnostics()`；该协程（`DefaultDispatcher-worker-1`）进入 [EntryDependencies.kt](../../../../app/src/main/java/app/noveltts/runtime/EntryDependencies.kt) 的 `settings by lazy`，**持有 `settings` 自身的 `SynchronizedLazyImpl` 锁（锁 A）**，随后构造 `SettingsStore` → `SecretStore` → [AppPreferences.kt](../../../../app/src/main/java/app/noveltts/data/settings/AppPreferences.kt) `open()` 并**等待 `CONFIGURATION_LOCK`（锁 B）**。
2. 同一时刻，系统/阅读器发起 TTS 音色查询（`binder:21838_3`），经 `NovelTtsService.onIsLanguageAvailable` → `refreshVoices()` → [VoiceCatalog.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/VoiceCatalog.kt) `voices()` **先持有 `CONFIGURATION_LOCK`（锁 B）**，再在 `load()` 中执行 `registry.voices(settings.hasLicense())` 首次读取 `settings`，**等待 `settings` 的 `SynchronizedLazyImpl` 锁（锁 A）**。
3. 两条后台线程永久互锁，导致 `CONFIGURATION_LOCK` 永不释放；后续主线程（`main`）在 `NovelTtsService.onCreate` 调用 [RestoreTransaction.kt](../../../../app/src/main/java/app/noveltts/data/backup/RestoreTransaction.kt) `ConfigurationRecovery.recover(this)` 获取 `CONFIGURATION_LOCK` 时被永久卡死，进而阻塞所有 `MainActivity` 启动消息，用户点击桌面图标后永远停留在启动页。

全仓审计 `by lazy` 发现，除 `EntryDependencies` 之外，`NovelTtsService.dependenciesDelegate`、`EngineManager.onlineAccounts`、`MainViewModel` 与 `AppPlaybackController` 中多个包裹 `AppPreferences.open(...)` 或配置仓库的 `lazy` 属性均存在同类「独立 `SynchronizedLazyImpl` 锁与 `CONFIGURATION_LOCK` 反向嵌套」风险。

## Decision

建立并强制执行一条全局锁序不变量：**任何初始化过程中直接或间接获取 `CONFIGURATION_LOCK`、或可能在持有 `CONFIGURATION_LOCK` 时被首次访问的懒加载属性，禁止使用默认独立 `SynchronizedLazyImpl` 锁，必须共享 `CONFIGURATION_LOCK` 作为懒加载锁。**

具体落地如下：

1. 在 [RulesRepository.kt](../../../../app/src/main/java/app/noveltts/data/config/RulesRepository.kt) 中提供包内共享辅助函数 `configurationLazy(initializer)`，委托 Kotlin 标准库 `lazy(CONFIGURATION_LOCK, initializer)`，使懒加载初始化与配置访问共用同一把可重入监视器锁，彻底消除锁序交叉：
   - 线程 A 先持 `CONFIGURATION_LOCK` 再触发 `configurationLazy` 初始化：同一线程可重入，不会等待其他锁；
   - 线程 B 先触发 `configurationLazy` 初始化再进入 `AppPreferences.open` / 仓库方法：本身已持 `CONFIGURATION_LOCK`，不会与线程 A 形成环路。
2. 统一迁移全部涉配置锁的懒加载属性至 `configurationLazy`：
   - [EntryDependencies.kt](../../../../app/src/main/java/app/noveltts/runtime/EntryDependencies.kt)：`settings`、`packs`、`registry`、`rules`、`books`、`overrides`、`enginesDelegate`、`synthesizerDelegate`、`catalog`；
   - [NovelTtsService.kt](../../../../app/src/main/java/app/noveltts/service/NovelTtsService.kt)：`dependenciesDelegate`；
   - [EngineManager.kt](../../../../app/src/main/java/app/noveltts/engine/EngineManager.kt)：`onlineAccounts`；
   - [MainViewModel.kt](../../../../app/src/main/java/app/noveltts/ui/MainViewModel.kt)：`preferences`、`readingPreferences`、`textPreferences`、`bgmRepository`、`configurationTransaction`、`ruleOperations`、`bookOperations`、`packOperationsDelegate`、`dataOperations`；
   - [AppPlaybackController.kt](../../../../app/src/main/java/app/noveltts/ui/AppPlaybackController.kt)：`preferences`、`readingPreferences`。
3. 保留延迟构造与 `:rules` 子进程零初始化的原有约束，不改变任何模块的所有权或关闭语义。

## Existing decisions

按 `EntryDependencies`、`CONFIGURATION_LOCK`、`VoiceCatalog`、`NovelTtsService` 与死锁检索活跃笔记，当场审计结论如下：

- **部分重叠并互链**：[页面操作、播放会话与入口依赖的所有权](../architecture/2026-12-05-page-operations-and-playback-ownership.md)。保留其 `EntryDependencies` 按入口隔离与懒加载设计，补充所有配置相关 `lazy` 与 `CONFIGURATION_LOCK` 共享锁的并发不变量，并已双向互链。
- **部分重叠并互链**：[BGM 多曲目与双入口伴播](../feature/2026-12-12-bgm-playlist-and-system-tts-companion.md)。与该篇「`BgmCoordinator` 内部锁外读配置、避免与 `CONFIGURATION_LOCK` 死锁」属于同一锁序治理原则的延续。
- **部分重叠并互链**：[Edge 建连握手短超时与冷启动 HTTP 转发优先就绪](2026-12-23-edge-handshake-timeout-and-forward-cold-start.md)。共同收口冷启动与系统 TTS 绑定并发场景下的阻塞问题，互不取代。

## Alternatives considered

### 1. 在 `EntryDependencies` 构造函数内提前急切初始化 `settings` 等所有依赖

- **最强理由**：彻底不用 `lazy`，不存在 `SynchronizedLazyImpl` 锁。
- **未采纳原因**：`EntryDependencies` 同时由应用内、系统 TTS、HTTP 转发三入口构造，部分场景（如仅查询音色、尚未开始合成或测试替身）不需要提前初始化 `EngineManager`、`MultiSegmentSynthesizer` 或所有仓库；而且 `MainViewModel` 与 `AppPlaybackController` 仍存在独立 `lazy { AppPreferences.open(...) }`，单改急切初始化无法形成跨文件统一约束。

### 2. 使用 `LazyThreadSafetyMode.PUBLICATION`（无锁并发构造 + CAS 发布）

- **最强理由**：不持有任何监视器锁，绝不会与 `CONFIGURATION_LOCK` 构成死锁。
- **未采纳原因**：并发首访时会重复执行初始化块并丢弃多余实例。对于 `EngineManager`（创建 `OkHttpClient` 线程池）、`MultiSegmentSynthesizer`（创建 `noveltts-plan` 与 `noveltts-spool-deadline` 后台线程）以及 `PackOperations`，重复构造会导致线程与句柄泄漏；使用 `lazy(CONFIGURATION_LOCK, ...)` 既保证单次初始化，又完全避免双锁死锁。

### 3. 在 `VoiceCatalog.voices()` 中缩小 `CONFIGURATION_LOCK` 范围，把 `load()` 移出锁外

- **最强理由**：不让 `VoiceCatalog` 在 `CONFIGURATION_LOCK` 内调用 `settings` 或扫描磁盘，可顺带降低锁持有时长。
- **未采纳原因**：`VoiceCatalog.voices()` 持有 `CONFIGURATION_LOCK` 的原意是避免音色目录扫描与配置事务/恢复/覆盖写入交叉读到半套状态；即便移出 `VoiceCatalog`，`NovelTtsService.prepareRequest`、`MainViewModel.refreshConfiguration` 等仍会在 `withConfigurationLock` 内首次访问懒加载属性，AB-BA 死锁仍可由其他入口触发。根治必须从统一懒加载锁入手。

## Verification

- **新增并发回归单测**（[VoiceCatalogTest.kt](../../../../app/src/test/java/app/noveltts/data/VoiceCatalogTest.kt) `configurationLazyAndVoiceCatalogDoNotDeadlockUnderConcurrentColdStart`）：在双线程门控下连续 64 轮并发执行「线程 A 经 `VoiceCatalog.voices()` 持有 `CONFIGURATION_LOCK` 后首次触发 `configurationLazy`」与「线程 B 直接触发该 `configurationLazy` 并在其内部获取 `CONFIGURATION_LOCK`」，严格限时 5 秒完成且断言初始化仅执行 1 次。
- **全量 JVM 回归与测试编译**：运行 `.\\gradlew.bat --console=plain :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` 与 `npm run verify-notes`。
- **真机待验（`1.3.1-beta.13 / code 32`）**：覆盖安装后（自动清理原死锁进程）反复触发系统 TTS 绑定冷启动与桌面打开 `MainActivity`，确认不再出现 `Splash Screen` 卡死或阅读器等待 TTS ANR。

## Consequences

- **收益**：彻底消除 `NovelTtsService` 冷启动与全仓所有涉配置 `lazy` 的 AB-BA 死锁，解决偶发无法打开应用与连带触发阅读器 ANR 的 P1 级故障，同时保留懒加载与单次初始化语义。
- **代价与约束**：
  - 凡使用 `configurationLazy` 的属性首次初始化期间会短暂持有 `CONFIGURATION_LOCK`（与原先内部进入 `AppPreferences.open` 或仓库加载时的互斥范围一致），因此不得在 `configurationLazy` 初始化块内阻塞等待外部网络或跨线程同步回调；
  - 后续若新增会在初始化阶段触碰偏好/配置/密钥、或可能在配置锁内首次访问的懒加载属性，必须一律使用 `configurationLazy` 而非裸 `lazy`。
