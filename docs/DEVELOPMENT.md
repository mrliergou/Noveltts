# 开发与验证手册

本文只维护开发方法和实现约束。总目标见 [ROADMAP](ROADMAP.md)，当前实现见 [ARCHITECTURE](ARCHITECTURE.md)；任务与问题台账在本机 `docs/PLAN.md`、`docs/ISSUES.md`，不随仓库分发。版本号以本地 Gradle 配置为准，实测结果只写在本机 HANDOFF 和对应报告中。

## 版本编号与发布约定

2026-11-25 确定：应用采用 `1.aa.bb` 三段版本号，表示主系列、功能迭代和维护更新。它是本项目按更新规模划分的产品版本约定，不声明严格遵循 SemVer；维护更新允许包含兼容的小功能。

| 部分 | 递增条件 | 规则 |
| --- | --- | --- |
| `1` | 当前固定为 1 系列 | 不因发布次数、时间或后两段数字变大自动升级；改变主系列须另行明确决定 |
| `aa` | 多个有实际用途的新功能组成一轮完整升级，或重要子系统重构形成可验证的能力、性能或可靠性改进 | 在相应发布中加 1，同时将 `bb` 归零；单纯改名、拆文件或代码行数增加不算 |
| `bb` | 小范围 bug 修复、小功能、局部交互或性能优化 | 在相应发布中加 1，`aa` 保持不变 |

- 两段均为不补零的非负整数，`aa` / `bb` 是占位名称，不限制为两位。`1.2.9 → 1.2.10`、`1.9.4 → 1.10.0` 均正常；达到 9 或 99 不自动向上一段进位。
- 以相对上一发布版的实际累计改动判定级别。多个细小修复不会仅因数量多而变成一轮功能升级；重要重构需要明确范围、收益及对应验证。尚未实现的计划不计入本次版本。
- 日常提交、注释/文档修改、README 配图和本地重复构建不自动改版本或创建 Release。准备分发新应用包时才确定编号；版本规则本身不构成发布授权。
- 2026-11-26 明确：版本按一批可交付改动递增，不按会话次数或每个功能分别递增。几轮会话中的小功能与修复可合并进同一个维护版本；准备交付含新实现的 APK 时先更新版本配置，不能继续作为上一个已发布版本交付。已经生成的历史验证包按其真实 Manifest 与哈希记录，不事后改称新版本。
- 应用 `versionName` 与 Release 标题统一为 `1.aa.bb`，Git 标签为 `v1.aa.bb`，APK 文件名沿用 `NovelTTS-1.aa.bb-arm64-v8a.apk`。已发布编号、标签和对应应用包不重新命名或用不同内容覆盖；后续改动使用新版本。
- Android 的 `versionCode` 独立递增，不由三段数字拼接或定宽计算。每个新分发的应用构建都使用高于此前已分发构建的整数，日常未分发的重复构建不要求递增；升级顺序依据 `versionCode`，显示版本依据 `versionName`。
- 默认保持配置、备份、HTTP 协议和稳定音色 ID 的兼容性。确需不兼容变更时，先明确影响、迁移和验证，再决定发布方式；固定 1 系列不代表可以省略迁移或隐藏不兼容变化。

例如，`1.2.0` 后发布小修复可用 `1.2.1`，再发布小功能可用 `1.2.2`；形成下一轮完整功能升级或重要重构后发布 `1.3.0`。这些是编号示例，不预定下一次发布的功能或日期。

## 环境与构建

项目是 Windows 原生 Kotlin / Jetpack Compose Android 工程。默认使用 PowerShell 7；先定位真实项目根目录，不使用历史目录名。应用只构建 `arm64-v8a`；SDK、插件及依赖版本查 `build.gradle.kts` 与 `app/build.gradle.kts`。

目前仓库分享产品源码、公开文档及不含私有资料的决策笔记与维护工具；构建配置、JVM 测试、原生库等保留在作者本机。只克隆仓库不能执行下面的 Android 构建，不应自动下载未知依赖或凭记忆重建配置。根目录 package.json 仅用于笔记维护，不能替代 Gradle 配置。

本机没有项目 Wrapper，现有入口是 `.tooling` 中的 Gradle CLI JAR。先在项目根目录执行检查：

```powershell
$ErrorActionPreference = 'Stop'
Get-Command java
$gradleCli = Join-Path (Get-Location).Path '.tooling\gradle-9.6.0\lib\gradle-gradle-cli-main-9.6.0.jar'
if (-not (Test-Path -LiteralPath $gradleCli)) { throw '缺少本机 Gradle，先核对环境与构建配置' }
& java -version
if ($LASTEXITCODE -ne 0) { throw "Java 检查失败：$LASTEXITCODE" }
```

### 日常验证与打包节奏

默认按功能批次推进，不以会话结束触发打包、安装或升版。测试及时做，APK 在需要验收或交付时生成；不固定“攒几轮”，由改动是否形成可验证的完整行为决定。

| 时机 | 默认验证 | APK 与版本 |
| --- | --- | --- |
| 调研、计划、文档修改 | 差异、链接与状态一致性 | 不构建、不升版 |
| 纯 Kotlin 规则或局部 bug 修复 | 相关 JVM 回归及必要编译；跨模块影响时扩大回归 | 不默认运行 APK 打包任务，不因会话结束升版 |
| UI、资源、Manifest、依赖、JNI 或系统入口改动 | 相关编译/构建；行为依赖 Android 时安排设备验证 | 按验证需要提前构建，不等积累多轮；安装仍依据当前授权 |
| 一批功能稳定，准备手机验收或向用户交付 | 完整 JVM、应用 APK；需要 instrumentation 或其打包兼容验证时再构建测试 APK | 按版本约定准备该批编号，保存源码与 APK 哈希；设备失败后的必要重建仍属同批工作 |
| 正式发布 | 汇总对应包的回归、设备范围、版本与签名检查 | 按用户发布请求执行，不把一次打包等同于一次 Release |

日常不默认运行 `clean`、强制重跑所有任务或反复构建未变化的测试 APK。需要新执行结果而任务复用了旧产物时，明确记录复用范围；只有验证目标要求时才定点重跑，不把 UP-TO-DATE 写成新执行。没有新改动、失败或未解决风险时，不重复已通过的同范围验证。

日常使用能感知的界面、朗读和候选问题由用户反馈触发定点检查；没有具体异常的测试组合、不方便稳定复现的历史/上游偶发与假设性边缘防御不常驻问题台账，也不为关闭原需求追加完整矩阵或层层细化子问题。取消专项与取消观察只改变工作安排，未测事实保持。后续改动仍验证直接受影响的持久化、凭据、取消和生命周期行为，具体规则见[反过度防御修复](../.agents/notes/implemented/process/2026-12-02-avoid-over-defensive-issue-fixing.md)与[按原需求收口与用户反馈](../.agents/notes/implemented/process/2026-12-01-issue-scope-and-user-feedback.md)。

阶段收敛时的完整 JVM 与应用打包入口（不是每轮会话的固定收尾）：

```powershell
& java -jar $gradleCli --console=plain :app:testDebugUnitTest :app:assembleDebug
if ($LASTEXITCODE -ne 0) { throw "Gradle 失败：$LASTEXITCODE" }
```

需要运行设备探针或核对测试 APK 的打包兼容时，在同一次 Gradle 调用追加 `:app:assembleDebugAndroidTest`；构建完成仍不代表探针已执行。

需要检查 release 配置时单独运行 `:app:assembleRelease`；它目前产生 unsigned APK，不等于正式发布。同一时间只跑一个 Gradle；不要加 `-g .gradle-home`，既有记录显示该缓存缺少所需 Android 插件。不要把 JVM 编译目标 17 当作 Gradle 运行时的唯一 Java 要求。

小范围改动可用任务的 `--tests` 选择相关测试类，例如 `app.noveltts.domain.SpeakerAttributionTest`。先确认类实际存在；失败时报告命令、关键错误、判断与下一步，不能把跳过当通过。

测试结果从 XML 汇总，不写死测试数量：

```powershell
$reports = @(Get-ChildItem -LiteralPath 'app\build\test-results\testDebugUnitTest' -Filter 'TEST-*.xml' -File)
if ($reports.Count -eq 0) { throw '没有测试结果文件' }
$rows = foreach ($report in $reports) {
    [xml]$result = Get-Content -LiteralPath $report.FullName -Raw
    [pscustomobject]@{
        Tests = [int]$result.testsuite.tests
        Failures = [int]$result.testsuite.failures
        Errors = [int]$result.testsuite.errors
        Skipped = [int]$result.testsuite.skipped
    }
}
$rows | Measure-Object -Property Tests,Failures,Errors,Skipped -Sum
```

必须同时记录构建命令的退出状态与结果文件时间，避免拿残留 XML 代表刚执行的命令。

## 按改动选择回归

测试位于本机 `app/src/test/java/app/noveltts/`；设备探针位于 `app/src/androidTest/`。以下是定位入口，不代表每次都运行全部，也不代表已有完整覆盖。

| 改动 | 首先查看的回归 |
| --- | --- |
| 文本、角色与别名 | `TextPipelineTest`、`SpeakerAttributionTest`、`RolePatternFieldTest`（符号插入、选区与中文输入）、`ResourceBudgetTest`、`LargeTextRegressionTest` |
| 已知人物归属精度与冲突 | `SpeakerPrecisionTest`、`SpeakerPrecisionInvariantTest`，同时保留原归属与阅读输入边界回归 |
| 阅读器输入边界与角色回落 | `ReaderInputBoundaryTest`、`BuiltInRoleSettingsTest`；前者刻画现有限制，不能替代真实阅读器联动验收 |
| 书籍人物、固定绑定与恢复 | `BookRolesTest`、`BookRolesRepositoryTest`、`BookBackupTest`、`BookVoiceFallbackTest`；Android 隔离探针 `BookRolesDeviceProbe` 通过 runner 的 `mode=books` 选择，构建不代表执行 |
| 按书人物候选 | `CharacterDiscoveryTest`、`CharacterCandidatesTest` 核对直接引语、去重、人工确认/忽略、旧 schema、迟到版本及绑定；设备 `mode=characterCandidates` 使用临时书籍核对三入口和当前唤醒锁开关，保留夹具供主要 UI 操作，结束必须还原本轮完整配置基线。候选准确率仍以日常反馈收敛 |
| 启动 IO 与续读队列 | `ReadingWriteQueueTest` 核对 FIFO、去重、失败隔离与排空；设备 `mode=startupIo` 区分进程冷/热、主线程调用与后台完成，`startupConsistency` 按 seed/verify/shared 核对迁移及分享正文。测试数据会改正文与快照，先备份 |
| 底部弹层、系统栏与拖动 | 所有入口复用 `AppModalBottomSheet`；在真实窗口执行下拖后快速反向上甩、短拖取消和内容滚动，松手并等待动画收敛后连续采样手柄位置，须保持非空且不再变化；补键盘/脏草稿/旋转。点击与旋转回归不能替代手势回归，JVM 通过不能证明锚点动画稳定。原因见[弹层稳定性笔记](../.agents/notes/implemented/bug-fix/2026-12-01-bottom-sheet-stability.md) |
| 书籍表单与主题交互 | `BookEditorValidationTest` 校验姓名/别名边界、去重及同书冲突，`ThemeModeTest` 校验主题值；固定操作区、选择草稿和触控语义需另做界面验收 |
| 规则保存、草稿、导入 | `RoleSaveTest`、`RuleEditorSaveTest`、`RuleMutationsTest` |
| 规则字段与备份设置转换 | `RuleCodecCompatibilityTest`、`RulesRepositoryMigrationTest`、`RulesImportTest`、`RuleDraftsTest`、`DraftBaselineTest`；`BackupSettingsCompatibilityTest`、`BackupSettingsTest`、`BackupManagerTest`、`AuditBackupTest` 核对三种解码政策、倍率、缺键/空值及排除项。设备 `ConversionDeviceProbe` 通过 runner 的 `mode=conversion`、先 `phase=seed` 再独立进程 `phase=verify` 验证 Android JSON/文件/偏好/临时 Keystore；夹具使用独立目录与偏好前缀，verify 清理，不删除 Keystore 主密钥。SAF 与设备升级另走 UI；[归属决定](../.agents/notes/implemented/architecture/2026-12-01-rule-codec-and-backup-settings.md) |
| 共享音色筛选与声音池批量操作 | `VoiceFiltersTest` 覆盖来源身份、组合条件、未知元数据、偏好兼容、目录失效和 64 项原子拒绝；连同书籍与规则保存回归。SharedPreferences、旋转、管理返回草稿与固定包隔离另做设备验收 |
| 费用说明与来源判定 | `VoiceCostsTest` 覆盖官方/自定义来源、伪后缀、端口、模型、免费/付费并存、免认证未知、离线许可与活动过期；交付前重核官方出处和日期，不能从测试推断账号额度 |
| 已保存 Key 取回 | `SavedServiceKeyTest` 使用假凭据核对元数据不解密、来源/版本/摘要隔离、缺失/解密失败、停用服务和迟到结果；复用服务/备份回归。Android Keystore、后台/旋转、敏感剪贴板及失败回滚用临时 Key 验收，禁止真实 Key 进入探针报告 |
| 系统回调与参数 | `SynthesisCallbackPumpTest`、系统 TTS 设备探针 |
| 取消、空音频、截止时间与预取 | `EmptySynthesisTest`、`SynthesisDeadlineTest`、`PrefetchSynthesisTest`、`SpoolBudgetTest` |
| 调度与音频缓存 | `BackendSchedulerTest`、`AudioCacheTest`、`CacheConcurrencyTest` |
| 压力与长锁屏 | `priorityStress` 的 engines 阶段跑真实长段/资源上限/取消，`priorityActualEntries` 用受控排队核对三个实际入口；`longPlayback` 保留生产租期、需人工锁屏。MIUI 的 `dumpsys power` 包含历史持锁记录，只读取 `Wake Locks:` 当前区段；测试范围按[分层验证决定](../.agents/notes/implemented/testing/2026-12-01-device-pressure-and-playback-boundaries.md)记录，不以采样峰值冒充瞬时峰值 |
| 在线包、服务与账号 | `OnlinePackTest`、`OnlineHttpsTest` 覆盖制包、目录、WAV、临时账号、设备码刷新和失败处理。设备 runner 的 `mode=onlineAcceptance` 用测试资产和临时书籍核对导入、取消/更新、Keystore、跨服务五组 PCM；`aispeechRecovery` 补测两档语速，`aispeechInventory` 以固定短句串行核对原版静态目录，`anonymousHttpPlayback` 验证 r3 中指定 `voiceCode` 的 HTTP 音频由 Android 播放至完成。按探针源码核对夹具与恢复范围。正式账号在目标服务上另行验收。 |
| 独立在线服务 / MiMo | `OnlineServiceTest` 覆盖默认值、URL、目录合并、稳定 ID、严格解析、保存/删除并发版本、失败保留、备份合并与损坏恢复；`MimoSpeechTest` 和 `OnlineHttpsTest` 覆盖官方请求结构、Base64/WAV、错误/空响应、目录、取消、停止重播、修改后旧响应丢弃。新页面、Keystore 保存/回滚、旋转、三入口与真实 MiMo 账号需绑定 APK 做设备验证。 |
| 百度与阅读前批测 | `BaiduPackCheckTest`、`OnlineHttpsTest`、`OnlinePackTest` 覆盖原包映射、制包往返、凭据交换、表单、GBK 分片、限流、静音、间隔、取消与复测隔离。百度正式资源和包内界面在交付 APK 上单独验证。 |
| Edge 鉴权与帧解析 | `EdgeGecTest`、`EdgeFramesTest`；真实合成另做设备验证 |
| YAML、安装与音色快照 | `PackInputTest`、`PackYamlCacheTest`、`VoiceCatalogTest`、`VoiceOverridesTest`、`CatalogInstallStateTest`（安装 ZIP 摘要与来源）、`PackUpdatePreviewTest`（已存音色引用及不可读配置）；目录切换/回滚需 Android 覆盖 |
| JSON、备份与恢复 | `JsonInputTest`、`AuditBackupTest`、`BackupManagerTest`、`RestoreDepthTest` |
| HTTP | `ForwardServerTest`、`ForwardHardeningTest`、`ForwardPcmCollectorTest`、`ForwardConnectionWatcherTest` |
| 正则 worker、系统 TTS、播放生命周期、真实音频 | `RulesProcessProbe`、`AuditDeviceProbe`、`AuditLifecycleProbe`、`SynthesisDeviceProbe` |
| 首段实验 | `FirstSegmentExperimentTest` 与同设备配对测量 |

纯文档修改检查链接、引用、状态一致性与 diff；涉及笔记时还需执行下文笔记门禁。不需要为了更新计划去构建 APK。

角色归属的现有黄金样本入口是 `SpeakerAttributionTest.sampleChapterResolvesEveryQuote`，读取本机 `app/src/test/resources/attribution/sample-yixin.txt`。不要按旧设计稿另找或新建不存在的黄金测试类；该用例的断言不能替代工作台预览、角色编辑和真实播放验收。

`SpeakerAttributionTest` 另覆盖真实片段逐段和整段的对照。核对书内全称与全局简称的不同绑定、书内别名优先、全角分隔和后置「大喝」，并保留字面量、复杂正则、否定与听者反例。

`SpeakerPrecisionTest` 读取本机 `app/src/test/resources/attribution/precision-cases.tsv`，逐例核对音色、置信、每句引语音色一致及正文保留；覆盖明确说话/听者、动作与后置证据、否定/转述、别名歧义、相邻引语旁白及原有策略。XML 中 `PRECISION` 输出含逐例期望/实际值和有序片段 ID、对话标记、正文的摘要，可用于同一批样例前后比较。它是人工编写的回归集，不能报告成未见小说准确率；应分别记录错误归属、应回落却误配、遗漏和配音覆盖，不能用覆盖率单独衡量效果。

`SpeakerPrecisionInvariantTest` 覆盖人物顺序、空匹配、超长旁白、重复提及、旧规则回落及重复规划确定性；其中 `PLANNING` 输出是本机 JVM 的诊断耗时，注明角色数、文本长度、预热和采样次数。没有修改前配对数据、Android 规划及实际播放测量时，不能据此宣称性能提升或首音等待改善。

`ReaderInputBoundaryTest` 覆盖完整段落、旁白/对白拆分、引语中途切开、重复请求、无配置角色和样本逐段输入。它不模拟 Android Binder、实际阅读器全部切分策略或播放时序；今后改变会话行为时，需要同步区分“旧无状态模式的特征断言”与“新会话模式的验收断言”，不能为保留旧损失阻止修复。

## 设备与证据

- adb 优先用 `Get-Command adb` 查找；本机 SDK 的候选路径为 `$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe`。用 `adb devices` 核对当前设备，不写死旧序列号。
- 安装、修改设备设置或执行会改变数据的探针，按当前用户任务授权范围操作。测试前备份 `files/config` 与 `shared_prefs`，测试结束还原并核对一致性。
- 真机 UI 验证默认通过无障碍节点树与文件/日志核对，零截图；优先核对已安装的 `app.noveltts.checker/.UiProbe` 当前能力，不绕过系统权限或修改手机安全设置。
- 设备 instrumentation 串行执行，不与独立系统 TTS 客户端的播放/停止测试重叠；工具可能重启应用进程。点击删除或恢复前核对当前界面的目标身份与确认内容，不能凭上次滚动位置推断。
- 二进制拉取使用文件传输或保持二进制的 `adb exec-out`，不经过可能转换换行的交互式 `adb shell cat`。
- 验证记录分两档：
  - **日常开发自测**：跑相关回归或无障碍自测并恢复设备配置即可，不必每次新建归档目录。
  - **产品里程碑 / 产品交付交接 / 发版验收**：使用新的 `.tmp/<任务>-<日期>/` 证据目录，记录源码基线、命令与退出状态、APK SHA-256；实际进行设备验收时再记录实装包哈希、设备/系统、输入参数、结果与配置恢复，不覆盖旧报告。纯文档接手整理按文档维护检查执行，不触发设备操作。
- JVM、设备探针、无障碍交互和主观听感是不同证据。构建探针不等于运行；短句不代表长段；PCM 一致不代表尾音、焦点或听感全部通过。
- 发布交接分别记录提交/发布、构建/JVM、同一实现的设备已测范围和发布包安装/升级状态。仅版本元数据变化的包，在核对源码、DEX、资源及 Manifest 差异后可引用原设备测试中适用的实现范围，但执行记录仍绑定原 APK；安装/升级和版本相关行为另列未验证。不能把“未重复安装发布包”写成“实现未测试”，也不能据此扩大全量验收结论。
- 比较合成路径时固定文本、完整音色 ID、最终 rate/pitch/volume、包/后端 revision 和缓存条件。分别记录墙钟等待、PCM 时长与播放开始，不能混用。

本机 `RulesProcessProbe` 还提供 `mode=bookRuntime`（当前书籍音源停用/恢复、注入失败回落及取消）与 `mode=edgeCancel`（真实 Edge 连接建立后取消及重试）。运行前检查其输入前提和报告目录；前者会暂时修改音色覆盖并恢复，二者都不能与用户朗读并行。`mode=synthesis` 的 `book=true` 比较当前书籍下的共用应用管线、系统 TTS 与 HTTP；`bookFixture=true` 会暂建人物方案并恢复。直接调用共用管线的 PCM 对照不能替代工作台界面/AudioTrack 播放验收。

外部路由由 `MainActivity` 定义：`open` 可定位工作台、语音包、规则或设置详情；`packUrl` / `catalog` 请求必须经过应用内确认，重建不能重放。`narrator` / `license` / `keepAwake` 调试 extras 只在 debuggable 下生效；不把许可证写到日志、示例或对话。完整包安装协议见 [VOICE_PACK_FORMAT](VOICE_PACK_FORMAT.md)。

## 修改时不能破坏的约束

### 配置与兼容

- `multitts:<packId>:<engineCode>:<voiceCode>` 是外部客户端保存的稳定身份，不是品牌文案。重命名前缀属于迁移任务；界面名称变化不得顺带修改 ID。
- 内部界面使用 `NovelTtsScreen` / `NovelTtsTheme`。命名整理保留导出服务 `app.noveltts.service.MultiTtsService`、偏好文件 `multitts` / `multitts.reading` / `multitts.text` / `multitts.secrets`、Keystore 别名 `multitts.license` 及原版语音包解析兼容；修改这些标识须有迁移与回归依据。原生库来源及参考项目说明按事实保留，不能通过改名删除来源记录或擅自替换依赖。
- 规则文件损坏与不存在必须区分。局部变更锁内读最新文件，编辑器校验打开时的基线；删除角色保留定向替换及 targetRoleId。不能拿旧 UI 副本覆盖整份配置。
- 书籍长期绑定与请求短期上下文分开；`BookRolesRepository.prepare` 只填补未绑定人物，不因停用或重排改写旧绑定。三入口均在配置锁内读取当前书籍后冻结计划，回落音色不得写回人物；编辑使用原书 ID/版本，不从当前书籍重新猜保存目标。
- 书籍主文件及 `.bak` 必须加入恢复事务；应用备份 schema 2、书库内部 schema 1 不混用。旧备份不含书库时保留本机；导入书库按 ID 整本合并，损坏和过期预览均不能无声覆盖。
- 事务入口 `ConfigurationRecovery` 与 `RestoreTransaction` 同在 `data/backup/RestoreTransaction.kt`。回滚前完整校验 journal；先保留可恢复副本，再替换。
- 包安装走临时目录、校验、备份、替换与失败恢复，不能先删除旧包。YAML 去除原类标签后用 `SafeConstructor` 解析，不能加载原 APK 的类。
- 不支持或缺模型/许可证的音色不能提供给系统。导入声明成功不等于后端已实现。

### 合成、协议与生命周期

- Edge GEC 的特殊哈希、时间分桶及 CS64 小端顺序以 `EdgeGec` 和固定向量为准；不要改为普通 SHA-256。端点、握手头及版本参数以 `SettingsStore` / `EdgeTtsEngine` 为准，不复制旧文档中的“最新浏览器版本”。
- Edge 二进制帧 payload 从 `2 + headerLength` 开始；不能按双 CRLF 搜索后再固定跳字节。
- 微软当前 SDK/JNI 组合固定为 1.37.0 的本机方案。不能混换版本，不能延续已撤销的“已补 DT_NEEDED”结论。历史建议的 embedded 依赖迁移必须另作当前证据核对。
- spool 等待超时先 `abort()` 再 `cancel()`，否则同步取消回调可能覆盖超时原因；预取失败等轮到该段才上报。停止后 AudioTrack 写入异常和迟到回调必须有界清理。
- 系统 TTS 只由框架消费线程调用回调，静音也遵守 `maxBufferSize`；失败和空输入必须有终止回调。ISO3 locale 与音色 ID 不混用，服务保留 `CATEGORY_DEFAULT`。
- 播放对象生命周期不重新绑定到 Activity 销毁；暂停试听与整篇朗读的恢复语义分开。取消只影响所属请求和会话。
- worker 超时/中断后先解绑、再终止、等待 Binder 断开后释放队列；保留中断标志，不能降级到主进程执行不可信正则。
- `PackYaml` 缓存的是完整清单内容，`VoiceCatalog` 缓存的是短期可用性；二者不等于 PCM 缓存。配置变化需失效，冷扫描仍须单独评估。
- 参数换算、系统音量、重试和空音频语义见 ARCHITECTURE；不要仅为让不同入口的耗时数字相同而修改它们。

### Compose 与交互

- `RoleConfigSheet` 的编辑基线有意固定；不要把 `state.roles` 加成会中途重置基线的 remember key。Sheet 的 `confirmValueChange` 保持稳定引用，变化值通过当前状态读取，避免重建导致反复入场。
- `BookEditorSheet` 同样固定打开时的原书 ID/版本；草稿与操作 ID 用 `rememberSaveable` 保留，异步任务仍由 ViewModel 持有。不要把新加载的书库作为重置草稿的 key；声音池绑定和手动指定音色分别保留，切换模式不能隐式清空。姓名草稿最多接收 256 字符、别名原文最多 2048 字符，超长输入保留原草稿并提示；保存时仍按书名 80、人物名/别名 60、16 个别名校验。UI 校验须与仓库的 trim、去重、同名冲突和限额一致，不能替代锁内校验。
- 书籍回归覆盖搜索/无匹配、连续多选池音色、64 项上限、失效音色保留、重排、取消确认、保存失败草稿、合并目标提示，以及 POOL → FIXED → DEFAULT → POOL 后原绑定仍在；关闭声音池只停止本面板发起且仍在播放的试听。
- 主题首页和顶栏共用 `ThemeModeSelector`，保留外观详情路由、存储值及备份兼容。主题切换、系统明暗变化和旋转后重查书籍草稿；跨页播放控制分别验证朗读、暂停续读、试听和停止试听后的恢复。
- UI 验证按实际改动面或用户反馈定点核对固定保存区、列表末尾、清空与错误提示可达；窄屏（约 360/375 dp）、横屏、系统大字号、键盘展开、系统减少动画、TalkBack、手势/三键导航栏与 Android 15+ 系统栏属于专项适配参考维度，仅在改动直接涉及对应布局/无障碍/系统栏或出现具体异常反馈时按需检查，不作为每次日常小改的强制全量矩阵。静态文本颜色对比度计算不替代实际渲染与遮罩核对，未测维度如实保留为未覆盖，不因此自动建单。
- 旁白/对话显示的可能是回落音色。用户只改倍率时用 `updateBuiltInMultipliers`，不要把回落音色写成用户主动选择。
- 保持青绿主色、少量暖橙提示、清晰阅读层级和现有 `AppIconGlyph`；不新增图标库，不整体移植网页动效。
- 控件保留文字/语义与足够触控区，不能只靠颜色表达状态。动画不延迟错误和播放控制；无后端的入口不能伪装成可用操作。
- 工作台、规则页和包页的详细状态行为见 ARCHITECTURE；UI 适配是否通过只在 ISSUES/证据中记录，不在设计规范里假定完成。

## 文档维护检查

交接和非平凡改动按[项目技能](../.agents/skills/write-notes-like-deepseek/SKILL.md)维护笔记；现有笔记先检索再更新，新方案与已实施决定分别归 proposed 和 implemented。任务队列、问题状态和原始验收日志各留在既有职责文件，不迁入笔记凑格式。笔记记录为什么选择、真实备选和后果，不能以结构通过代替事实核验。职责整理的依据见[治理笔记](../.agents/notes/implemented/process/2026-11-30-handoff-note-governance.md)。

项目笔记门禁在根目录执行，要求 Node 24 或更新版本；无需 npm install，也不增加 Android 依赖：

```powershell
$ErrorActionPreference = 'Stop'
Get-Command node, npm
npm run verify-notes
if ($LASTEXITCODE -ne 0) { throw "笔记校验失败：$LASTEXITCODE" }
```

该命令串行运行技能原有的目录/链接、格式、归档封印三个检查器，任一失败即停止。每次修改笔记后及获准提交前均需通过。归档使用 `npm run archive-agent-note -- <笔记路径> --superseded-by <新笔记路径>`（有取代者时）；取代指针写入新篇，已封印归档永久只读。当前无归档时检查零条封印，不预建空目录或 manifest。归档的 Git 基线默认 HEAD，审查未提交变更时使用实际变更前基线；不把无 Git 降级结果称为完成版本基线比对。

改动后确认当前文档相对路径和锚点可解析；检查 PLAN 引用的 `I-xxx` 存在、关闭条件有证据支撑、README 导航有效。公开文档与可分享笔记不能链接忽略目录；本机台账可引用私有证据但不随仓库分发。文档说明、JVM、构建、设备和真实服务结果分开标记，证据不得跨 APK 自动沿用。

旧文档快照归档前保存原文件及 SHA-256 清单，验证能读回；它与技能的笔记封印是两套对象，不相互替代。历史原文可保留当时路径，不作为默认入口。清退文件需有当前授权并核对绝对路径与归档哈希，不清理 `.tmp` 证据、测试代码或用户资料。文件和网络权限始终以当前会话为准，旧沙箱限制不作为永久工程规则。
