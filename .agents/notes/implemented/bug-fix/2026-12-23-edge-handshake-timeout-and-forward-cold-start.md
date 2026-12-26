# Agent Note: Edge 建连握手短超时与冷启动 HTTP 转发优先就绪

Status: implemented

## Problem

在 2026-12-23 一加 PJX110（`1.3.1-beta.11 / code 30`）二次实测（17:31–23:14，5 轮 HTTP 转发、1,002 笔 `/tts` 请求）中，[HTTP 转发防冻结静音保活与断流恢复](2026-12-20-forward-freeze-protection-and-edge-stall-recovery.md) 已将亮屏游戏与灭屏锁屏下的冻结清零，但暴露出两处与启动时机及建连长尾相关的缺陷：

1. **Edge 建连握手阶段缺少独立短超时**：S9 请求 `1d556f8e` 在 `edge-opening` 阶段卡住 **`33,964 ms`**（`preSend=33281ms upgrade=680ms`），连带后续重复请求 `c6aae45f` 排队 `14.2 s`，总耗时达到 `36.7 s`。原因在于 [EdgeTtsEngine.kt](../../../../app/src/main/java/app/noveltts/engine/edge/EdgeTtsEngine.kt) 中 `OkHttpClient.connectTimeout` 为 20 秒且 `opened.await(...)` 直接使用整段剩余总预算（约 60 秒）；在代理或多地址回退链路上发生握手卡顿时，单次 `openSocket` 可跨越数十秒才返回，未能像首帧（3.5 s / 10 s）与首帧后帧间停顿（8 s）一样快速止损并触发外层重试。统计 12 月 22–23 日全部 237 次 Edge 新建握手，P50 为 `1,294 ms`、P95 为 `4,014 ms`、P98 为 `5,812 ms`、P99 为 `9,456 ms`，超过 10 秒的仅有 2 笔异常长尾（`15,944 ms` 与 `33,964 ms`）。
2. **冷启动时 HTTP 转发监听被配置全量扫描阻塞数秒**：设备空闲后系统 `o-kill(4013)` 清理了进程；17:30:36 用户先在「阅读」启动朗读连 8888 失败，17:30:56 打开 NovelTTS 后，[MainViewModel.kt](../../../../app/src/main/java/app/noveltts/ui/MainViewModel.kt) 的 `refreshConfiguration` 立即获取 `CONFIGURATION_LOCK` 串行扫描全部语音包、规则与书库，直到完成整轮加载后才在第 739 行调用 `refreshForwardServer()`，耗时约 **6 秒**（17:31:02.916）才真正绑定 `127.0.0.1:8888`。用户在第 3 秒（17:30:59）切回桌面/阅读器时端口尚未监听，造成首连继续拒连、阅读侧停滞且需要重新开关阅读才恢复。

## Decision

针对上述两处瓶颈实施最小必要修补，保持三入口统一规划与既有配置锁边界不变：

1. **Edge 建连握手短超时 `10_000 ms`**：
   - 在 [EdgeTtsEngine.kt](../../../../app/src/main/java/app/noveltts/engine/edge/EdgeTtsEngine.kt) 的 `EdgeConnectionPolicy` 新增常量 `HANDSHAKE_TIMEOUT_MS = 10_000L` 与纯函数 `handshakeWaitMs(remainingBudgetMs)`（取 `min(remainingBudgetMs.coerceAtLeast(0L), HANDSHAKE_TIMEOUT_MS)`），并将 `OkHttpClient.Builder.connectTimeout` 同步收紧至 `10_000 ms`。
   - `openSocket` 等待 `opened.await(waitMillis, MILLISECONDS)` 时改用 `handshakeWaitMs(remainingMillis)`；超时时立即调用 `holder.get()?.closeNow() ?: ws.cancel()` 释放半开连接，若尚未耗尽整段剩余预算则记录 `edge-handshake-timeout · limit=10000ms` 诊断事件并抛出可重试的 `IOException("Edge 建立连接超时")`，交由外层 `MultiSegmentSynthesizer` 立即换新连接重试或回退备用音色。
2. **冷启动优先启动 HTTP 转发监听，消除 `CONFIGURATION_LOCK` 阻塞**：
   - 在 [ForwardController.kt](../../../../app/src/main/java/app/noveltts/forward/ForwardController.kt) 新增挂起函数 `ensureConfiguredStarted(context, timeoutMs = 2_000L)`：若持久化配置启用了转发且当前未运行/未应用中，则立即投递启动命令并限时等待（最多 2 秒）前台服务完成端口绑定与 `onCreate` 初始化，避免随后进入 `CONFIGURATION_LOCK` 的语音包全量扫描卡住 `ForwardForegroundService.onCreate` 的 `ConfigurationRecovery.recover` / `attachDiagnostics`。
   - 在 [MainViewModel.kt](../../../../app/src/main/java/app/noveltts/ui/MainViewModel.kt) 的 `refreshConfiguration` 后台协程入口处，对全量刷新先调用 `ForwardController.ensureConfiguredStarted(getApplication())`，再进入 `withConfigurationLock` 扫描语音包、规则与书库；锁外结束后仍保留一次幂等 `refreshForwardServer()` 兜底（覆盖备份还原后刚写入 `forwardEnabled = true` 的场景）。
   - 在 [ForwardForegroundService.kt](../../../../app/src/main/java/app/noveltts/service/ForwardForegroundService.kt) 启动成功路径中，仅当 `wasRunning && !command.config.enabled && command.persist`（真正持久化关闭运行中的转发）时才读取 `SettingsStore.bgmStopWithForward`，消除启动路径不必要的配置锁争用。

## Existing decisions

[HTTP 转发弱网恢复](2026-12-25-http-edge-weak-network-recovery.md)单独讨论免账号 Edge 仍有同音色重试机会时的新连接首帧等待与断连退避。

按 `EdgeConnectionPolicy`、`openSocket`、`handshake`、`ForwardController`、`startConfigured` 与 `CONFIGURATION_LOCK` 检索活跃笔记，当场审计结论如下：

- **部分重叠并互链**：[HTTP 转发防冻结静音保活、Edge 中途停顿恢复与连接池槽位回调](2026-12-20-forward-freeze-protection-and-edge-stall-recovery.md)。承接其 2026-12-23 一加复测发现的两项遗留缺口，在既有首帧（3.5 s / 10 s）与首帧后帧间停顿（8 s）超时之外补齐建连握手阶段（10 s）止损，并缩短冷启动监听就绪耗时。
- **部分重叠并互链**：[流式合成等待上限与转发队列过期处理](2026-12-16-streaming-timeouts-and-forward-queue.md)。沿用其统一绝对截止时间契约，握手等待上限仍受单段剩余总预算约束。
- **部分重叠并互链**：[HTTP 转发即时启停与「阅读」导入](../feature/2026-12-14-http-forward-toggle-and-reader-import.md)。保留前台服务独占监听套接字与串行应用语义，仅提前冷启动拉起时机。
- **部分重叠并互链**：[锁屏深睡防挂起、含休眠计时与 Edge 连接池收敛](2026-12-19-lockscreen-suspend-wakelock-and-edge-pool.md)。沿用其 `ElapsedClock` 与连接池 15 s 空闲过期、重试强制新连护栏，不改变连接池槽位与寿命策略。

## Alternatives considered

### 1. 在 `NovelTtsApplication.onCreate` 中无条件拉起 `ForwardForegroundService`

- **最强理由**：无论从桌面、系统 TTS 绑定还是分享入口唤醒进程，只要配置开启转发就会第一时间监听端口。
- **未采纳原因**：Android 12+ 严禁从后台进程启动前台服务（`ForegroundServiceStartNotAllowedException`）。当系统因系统 TTS 绑定或后台广播拉起 `Application` 时，应用并未处于前台，强行调用 `startForegroundService` 会触发系统拒绝甚至干扰正常状态显示；在 `MainActivity` → `MainViewModel` 处于前台进入冷启动时优先执行 `ensureConfiguredStarted`，既符合 Android 前台服务限制，又把端口就绪时间从 ~6 秒压到毫秒级。

### 2. 将 `EdgeConnectionPolicy.HANDSHAKE_TIMEOUT_MS` 设为 5 秒或仅缩小 `OkHttpClient.connectTimeout`

- **最强理由**：5 秒能更激进地拦截慢握手；单改 `OkHttpClient.connectTimeout` 代码改动只有一行。
- **未采纳原因**：实测 237 次新连接中 P98 已达 `5,812 ms`、P99 为 `9,456 ms`，5 秒会误杀 ~3% 实际可成功返回的跨区/代理握手；且 `OkHttpClient.connectTimeout` 仅限制单次 TCP 连接建立，无法兜住多 IP 回退、DNS 卡顿或 TLS/WS 升级阶段的叠加耗时，必须同时在 `opened.await(...)` 施加 `10_000 ms` 端到端握手上限并在超时后主动 `cancel()`。

## Verification

- **定向单测**（[EdgeFramesTest.kt](../../../../app/src/test/java/app/noveltts/engine/edge/EdgeFramesTest.kt)）：验证 `EdgeConnectionPolicy.HANDSHAKE_TIMEOUT_MS == 10_000L` 及 `handshakeWaitMs` 在剩余预算大于、等于、小于 10 秒以及归零/负数边界下的钳位结果。
- **全量 JVM 回归与测试编译**：在改动后运行 `.\\gradlew.bat --console=plain :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` 与 `npm run verify-notes`，确认全量单测与笔记门禁通过。
- **真机实测闭环（`1.3.1-beta.12 (31)` & `1.3.1-beta.13 (32)`，一加 PJX110 / Android 17，2026-12-24–25）**：连续三轮 HTTP 转发长测（110.3 min + 113.7 min + 100.4 min，累计 3,090 笔 `200`）中，Edge 新建握手最大分别为 `7,056 ms` 与 `5,486 ms`（0 次 ≥10 s 长尾），冷启动监听优先就绪正常、0 次冻结与 `late-ms`；详测见[beta.12–13 真机长测复盘与高耗电分项审计](../testing/2026-12-25-beta13-soak-and-battery-power-audit.md)。

## Consequences

- **收益**：
  - Edge 全链路（建连 10 s → 首帧 3.5 s / 10 s → 帧间停顿 8 s → 总预算）均具备独立短超时与快速重试止损，消除 30 秒级单次握手长尾卡顿；
  - 冷启动开启 NovelTTS 时 HTTP 转发监听先于语音包与规则全量扫描绑定端口，大幅降低用户快速切回「阅读」时因端口未就绪导致的拒连停声。
- **代价与限制**：
  - 受限于 Android 后台限制，若进程已被系统清理且用户**未先打开 NovelTTS** 就直接在阅读器点击朗读，外部环回 HTTP 请求仍无法凭空唤醒已死进程，需先启动 NovelTTS 或在系统电池/自启动管理中保活；
  - 极端弱网下若单次 Edge TLS/WS 握手耗时略超 10 秒会被提前中止并交由外层重试（若后续实测在普通移动网络出现频繁误伤，再按分布重访该阈值）。
