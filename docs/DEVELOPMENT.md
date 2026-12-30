# 开发与验证手册

本文维护版本规则、标准构建命令、回归入口与修改红线。产品边界见 [ROADMAP](ROADMAP.md)，源码地图与契约见 [ARCHITECTURE](ARCHITECTURE.md)。

## 版本编号与发布约定

目标版本采用 `1.aa.bb` 三段非负整数（不补零，如 `1.2.9 → 1.2.10`），测试包附加 `-beta.N`（详见 [测试包标识笔记](../.agents/notes/implemented/process/2026-12-04-test-build-version-labels.md)）：

- `1`：主系列号；`aa`：多个完整功能或重要子系统升级时加 1 并归零 `bb`；`bb`：维护修复或局部增强时加 1。
- `versionCode` 单调递增，测试包与正式包共用同一序列；每次交付不同内容 APK 时递增，日常提交不升版。
- 命名示例：测试包 `1.2.4-beta.1` → `NovelTTS-1.2.4-beta.1-arm64-v8a.apk`；正式包 `1.2.4` → `NovelTTS-1.2.4-arm64-v8a.apk`，Git 标签 `v1.2.4`。

## 环境与构建

工程为 Android Kotlin / Jetpack Compose 项目（JVM 17，仅构建 `arm64-v8a`），使用标准 **Gradle Wrapper 9.6.0**，克隆仓库并配置 Android SDK（`local.properties` 或 `ANDROID_HOME`）后即可直接构建与运行测试；**同一时间只运行一个 Gradle 进程**。

```powershell
# Windows (PowerShell 7)
.\gradlew.bat --console=plain :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin

# macOS / Linux
./gradlew --console=plain :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin
```

- `:app:assembleDebug` 用于日常开发。`:app:assembleBeta` 采用 debug 签名，可用 `adb run-as` 取证。`:app:assembleRelease` 生成不可调试的发布构建。beta 和 release 都启用 R8 与资源收缩，使用 `app/proguard-rules.pro`。4 个微软 SR/KWS 原生库在模块打包配置中统一排除。
- `:app:assembleDebugAndroidTest` 生成的仪器探针配套 debug 宿主。不要直接在 R8 beta 上运行该探针，宿主裁剪 Kotlin 符号后可能触发 `NoClassDefFoundError` 或 `NoSuchMethodError`。beta 可用外部 `app.noveltts.checker/.UiProbe` 和真实朗读请求核对界面、进程及诊断。详见[瘦身验证记录](../.agents/notes/implemented/process/2026-12-20-r8-shrinking-and-native-lib-trimming.md)。
- 定点单测：附加 `--tests <类名>`（如 `--tests app.noveltts.domain.SpeakerAttributionTest`）。
- **离线微软音色可选原生库**：仓库不分发微软专有 `.so`，无 `app/src/main/jniLibs/` 时仍可正常编译打包并运行全部在线音源；如需微软 Embedded 离线合成，请将版本配对（`1.37.0`）的 `arm64-v8a` 原生库自行放入被忽略的 `app/src/main/jniLibs/arm64-v8a/`。
- **签名保护与 CI**：`*.jks`、`*.keystore` 与 `signing.properties` 已加入 `.gitignore`，严禁提交；GitHub Actions（[ci.yml](../.github/workflows/ci.yml)）在 `push`（`main`）与 PR 时自动执行 `npm run verify-notes` 及 `./gradlew :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleDebug`。

## 按改动选择回归

单元测试位于 `app/src/test/java/app/noveltts/`，仪器探针位于 `app/src/androidTest/java/app/noveltts/rules/`。

| 改动领域 | 对应测试套件 |
| --- | --- |
| 文本分段、替换、内置角色倍率与拖拽 | `TextPipelineTest`、`RolePatternFieldTest`、`RuleDragControllerTest` |
| 说话人归属、多风格原创样章与精度矩阵 | `SpeakerAttributionTest`、`SpeakerPrecisionTest`（读取 `precision-cases.tsv` 与 `samples/` 原创样本） |
| 按书人物、声音池、候选发现与校验 | `BookRolesTest`、`BookRolesRepositoryTest`、`CharacterDiscoveryTest`、`BookEditorValidationTest` |
| 配音偏好、性别提示规则与分类覆盖 | `VoicePreferenceTest`、`GenderHintRulesTest`，并回归 `RulesRepositoryTest`、`VoiceFiltersAndOverridesTest` |
| 规则编解码、并发修改、导入与草稿 | `RulesRepositoryTest`、`RulesImportTest`、`ReplacementImportTest`、`RuleDraftsTest` |
| `:rules` 子进程序列化与超时隔离 | `RuleWireTest`、真机探针 `RulesProcessProbe` |
| 语音包解析、包内 `license.txt` 与筛选 | `VoicePackParserTest`、`VoiceFiltersAndOverridesTest`、`VoiceCatalogTest`、`OnlinePackTest` |
| 在线服务、MiMo 流式、本地变速与限额 | `OnlineServiceTest`、`SavedServiceKeyTest`、`OnlineUsageGuardTest`、`MimoSpeechTest`、`MimoStreamTest`、`PcmSpeedProcessorTest`、`BaiduPackCheckTest`、`OnlineHttpsTest` |
| 多段合成、预取合并、调度重试与缓存 | `MultiSegmentSynthesizerTest`、`SynthesizerPrefetchAndBatchTest`、`BackendSchedulerAndRetryTest`、`AudioCacheTest` |
| 系统 TTS 回调与 HTTP 转发 | `SynthesisCallbackPumpTest`、`OnlineSystemPrefetchTest`、`TtsLanguageProtocolTest`、`ForwardProtocolTest`、`ForwardServerTest`、`ForwardFreezeGuardTest`、真机探针 `AuditDeviceProbe` |
| 备份恢复、身份边界、续读与日志脱敏 | `BackupManagerTest`、`RestoreTransactionTest`、`VoiceIdentityBoundaryTest`、`IdentityPreferencesTest`、`ReadingSnapshotTest`、`JsonInputTest`、`DiagnosticsLogTest` |
| 日志设置、历史分页与分享范围 | `DiagnosticsLogVerbosityTest`、`DiagnosticsLogTest`、`LogMessageTest`、`UiStateAndNavigationTest` |
| 页面状态、导航、主题、更新检查与 Edge | `UiStateAndNavigationTest`、`ImportConflictPresentationTest`、`ThemeTest`、`BgmVolumeTest`、`AppUpdateCheckerTest`、`EdgeGecTest`、`EdgeFramesTest` |

- **本机可选样本评估**：`OnlinePackTest` 中读取本机旧包的两项用例与 `ReplacementFixtureAssessmentTest`（需设置 `NOVELTTS_FIXTURE_ASSESSMENT=1`）均带条件跳过；缺少本机 `test-fixtures/` 目录时常规单测全部自动通过。
- **真机验证规范**：获明确授权后再安装或运行探针；操作前备份 `files/config` 与 `shared_prefs`，完成后完整还原并校验 SHA-256；默认采用无障碍节点采集（零截图），不改系统安全设置。
- **单独验证 HTTP 接入**。Debug 宿主及配套仪器包使用 `RulesProcessProbe` 的 `-e mode forward-admission`。探针在持有配置锁时保持第一条连接不发请求，第二条连接访问未定义路径须在 2 秒内返回 404，停止监听后第一条连接须在解锁前关闭。成功返回 `forwardAdmissionPassed=true`。此模式无需语音包，不启动系统 TTS，也不改超时设置。`-e mode audit` 仍先做相同检查，再运行语音审计。

### I-025 停声现场采集

Windows PowerShell 7.4 及以上从仓库根目录运行。先用 [Test-I025.ps1](../tools/Test-I025.ps1) 检查工具。它用本机 .NET Framework 的 `csc.exe` 编译模拟 ADB，所有设备指令均发往模拟程序。

```powershell
.\tools\Test-I025.ps1
```

获授权后用 [Collect-I025.ps1](../tools/Collect-I025.ps1) 做两轮独立对照。先让阅读保持前台，再在游戏前台等阅读已有音频自然用完。使用非敏感编号段，核对原有日志设置，先记下设备时间。多台设备同时连接时指定 `-Serial`。端口、阅读包名、ADB 路径可用 `-Port`、`-ReaderPackage`、`-AdbPath` 指定。

```powershell
# 第一轮结束后再开始第二轮
.\tools\Collect-I025.ps1 -Mode Watch -Label reader -DurationSeconds 4500 -SampleQueues
.\tools\Collect-I025.ps1 -Mode Watch -Label game -DurationSeconds 4500 -SampleQueues
```

**停声时先留在原应用。** 即使没有触发提示，也在第二个 PowerShell 窗口运行下面第一条命令，标签中的 042 换成最后听清的编号。快照完成后再尝试恢复，记下操作、时间及实际听到的第一段，运行第二条命令。需要提前结束时，在第二个窗口执行监视器启动时打印的 `New-Item` 命令，等待清单写完。

```powershell
.\tools\Collect-I025.ps1 -Mode Snapshot -Label before-042
.\tools\Collect-I025.ps1 -Mode Snapshot -Label after-043
```

`Watch` 默认录制 3600 秒，实时日志上限 512 MiB，自动快照最多 8 份，同类事件间隔 10 秒。按需设置 `-MaxLogMiB`、`-MaxSnapshots`、`-CooldownSeconds`。快照和可选采样另占空间。采集只读设备，不清空日志、不发 HTTP 探针、不启动应用。USB 连接可能影响复现。日志与系统快照可能含正文、设备信息和其他应用活动，仅保存在本机 `.tmp`，不要直接外发。

游戏对照在切入游戏前启动，等到恢复首段后再结束。可选 `-SampleQueues` 在两轮都开启时便于对比。每次采样后等两秒，再取两端 PID、进程组 `frozen` 与 `netstat -tane` 目标端口行。即使 logcat 没有触发快照，`queues.jsonl` 仍保留设备起止时间、状态和最多 32 行连接。命令超过三秒、缺字段、读取受限、进程更换或截断时按不完整样本处理。PID 变化后重新开始一轮才能绑定新进程组。此选项增加设备查询，勿用于非插电耗电测量。

先用监听行与客户端行的 UID 确认归属。将同一时段的监听端口、客户端源端口与详细日志「接入连接」的 `listen-port`、`loopback-port` 对齐，再按请求 ID 核对「开始处理」「收到合成请求」和最终写回。旧版缺少接入事件，端口可能复用，队列变空也可能是连接关闭。分别记录打开 NovelTTS、阅读恢复或跳转、首次听清编号，不能把恢复后的新请求当成积压请求补读。

- 查看 `events.jsonl` 的设备时间、原始行号与触发结果，再按标签查 `verification.json` 的 `snapshots`。`partial` 或 `interrupted` 时检查每条命令的退出码、标准错误、时间与文件哈希。无触发只能说明未匹配到对应日志。
- 快照中 `targets` 的 `groups` 区分实际冻结与冻结请求。`lastHansUpdate` 仅代表留存日志里该 UID 最近一次更新。`sockets.rows` 保留目标端口两侧的原始行，按 `source` 解释队列字段。空行或读取受限不能证明监听已退出。工具无法读取正式阅读包的内部下载任务、播放器队列或实听位置，仍需对照阅读错误导出和编号记录。详见[取证依据](../.agents/notes/implemented/testing/2026-12-28-beta16-reader-restart-and-idle-release.md#现场采集顺序与验证边界)。

## 修改时不能破坏的约束

- **身份与存储**：主音色 ID 为 `noveltts:<packId>:<engineCode>:<voiceCode>`，旧 `multitts:` 引用原样保留；保留原版双 YAML 解析与 `multitts` 加密凭据只读兼容；离线包优先就近读 `license.txt` 再回退全局许可证。规则/备份仅读写 `schema 2`，书库保持内部 `schema 1`；文件损坏与不存在严格区分，局部修改须在配置锁内重读最新文件。
- **克制防错**：外部边界（文件 I/O、配置/包解析、网络、IPC、Keystore/AudioTrack）保留显式校验与可读中文错误；模块内部不堆砌冗余判空、重复 `coerceIn` 或静默吞错（见 [反过度防御原则](../.agents/notes/implemented/process/2026-12-02-avoid-over-defensive-issue-fixing.md)）。
- **合成与隔离**：Edge GEC 遵循固定测试向量；微软 SDK 与扩展库须同为 `1.37.0`；MiMo 增量流一旦交付音频不再整段重放；系统 TTS 仅在框架线程回调且 `CHECK_TTS_DATA` 只返回去重 ISO3 locale；用户正则始终在 `:rules` 子进程执行，超时先解绑再终止。

### Compose 与交互

- 朗读页与迷你播放条共用 `ReadingControls`；`stopPreview` 不清除暂停的整篇朗读会话。
- 全局调节与分来源语速滑块拖动更新局部草稿、松手持久化；「撤销清空」仅留当前页面内存。
- 详情返回栈由 `PageNavigation` 在 `MainUiState` 统一维护（无左侧抽屉）；语音包音色、声音池、忽略池与诊断日志均走单顶栏推送页，普通跨页状态由 `SaveableStateProvider` 与 `rememberSaveable` 保持。在线服务和音色编辑当前由 `OnlineServicesViewModel` 草稿驱动，回归需单独检查页内返回。Key 明文不进入可保存状态。
- 底部轻弹层统一使用 `AppModalBottomSheet`（保留顶部/水平安全区外置测量不变量）；沿用 `InsetGroupedSection`、`AppIconGlyph` 线性图标与 ≥ 48 dp 触控热区。

## 文档与决策笔记检查

非平凡改动按 [笔记技能](../.agents/skills/write-notes-like-deepseek/SKILL.md) 维护 `.agents/notes/`，并在根目录执行 Node 24 门禁校验：

```powershell
npm run verify-notes
```

公开文档与 `.agents/notes/` 不得包含凭据，也不得链接 `.gitignore` 忽略的本机目录（`AGENTS.md`、`HANDOFF.md`、`docs/PLAN.md`、`docs/ISSUES.md`、`docs/archive/`、`.tmp/`、`test-fixtures/`、`.tooling/`）。
