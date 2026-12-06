# 开发与验证手册

本文只维护开发方法和实现约束。总目标见 [ROADMAP](ROADMAP.md)，当前实现见 [ARCHITECTURE](ARCHITECTURE.md)；任务与问题台账在本机 `docs/PLAN.md`、`docs/ISSUES.md`，不随仓库分发。版本号以本地 Gradle 配置为准，实测结果只写在本机 HANDOFF 和对应报告中。

## 版本编号与发布约定

应用的目标版本采用 `1.aa.bb` 三段号，表示主系列、功能迭代和维护更新；交付测试包时附加下文的测试标识。它是本项目按更新规模划分的产品版本约定，不声明严格遵循 SemVer；维护更新允许包含兼容的小功能。Android 的 `versionName` 允许使用显示字符串，不要求严格 SemVer，因此原三段号与内部编号独立递增的原则符合平台要求，补充的是测试阶段与正式发布的区分。平台依据为 [Android 版本管理文档](https://developer.android.com/studio/publish/versioning)，取舍见[测试包标识与内部升级编号](../.agents/notes/implemented/process/2026-12-04-test-build-version-labels.md)。

| 部分 | 递增条件 | 规则 |
| --- | --- | --- |
| `1` | 当前固定为 1 系列 | 不因发布次数、时间或后两段数字变大自动升级；改变主系列须另行明确决定 |
| `aa` | 多个有实际用途的新功能组成一轮完整升级，或重要子系统重构形成可验证的能力、性能或可靠性改进 | 在相应发布中加 1，同时将 `bb` 归零；单纯改名、拆文件或代码行数增加不算 |
| `bb` | 小范围 bug 修复、小功能、局部交互或性能优化 | 在相应发布中加 1，`aa` 保持不变 |

- 两段均为不补零的非负整数，`aa` / `bb` 是占位名称，不限制为两位。`1.2.9 → 1.2.10`、`1.9.4 → 1.10.0` 均正常；达到 9 或 99 不自动向上一段进位。
- 以相对上一发布版的实际累计改动判定级别。多个细小修复不会仅因数量多而变成一轮功能升级；重要重构需要明确范围、收益及对应验证。尚未实现的计划不计入本次版本。
- 日常提交、注释/文档修改、README 配图和未交付的重复构建不自动推进产品版本或测试序号，也不创建 Release。准备新的测试安装或分发时才确定该包编号；版本规则本身不构成安装或发布授权。
- 产品版本按一批可交付改动递增，不按会话次数或每个功能分别递增。几轮会话中的小功能与修复可合并进同一个维护版本；同一目标版本内继续修正只推进测试序号，不因测试次数把 `1.2.3` 改成 `1.2.4`。新实现不能继续冒用上一正式发布版的显示版本。
- 默认保持配置、备份、HTTP 协议和稳定音色 ID 的兼容性。确需不兼容变更时，先明确影响、迁移和验证，再决定发布方式；固定 1 系列不代表可以省略迁移或隐藏不兼容变化。

例如，`1.2.0` 后发布小修复可用 `1.2.1`，再发布小功能可用 `1.2.2`；形成下一轮完整功能升级或重要重构后发布 `1.3.0`。这些是编号示例，不预定下一次发布的功能或日期。

### 测试包与正式包的显示名称

| 阶段 | `versionName` 示例 | APK 文件名示例 |
| --- | --- | --- |
| 同一目标版本的首份测试包 | `1.2.3-beta.1` | `NovelTTS-1.2.3-beta.1-arm64-v8a.apk` |
| 同一目标版本的下一份测试包 | `1.2.3-beta.2` | `NovelTTS-1.2.3-beta.2-arm64-v8a.apk` |
| 准备正式发布的包 | `1.2.3` | `NovelTTS-1.2.3-arm64-v8a.apk` |

- `beta.N` 是本项目的测试阶段约定，Android 不强制使用该词；默认只维护测试版与正式版两种名称，不另加 alpha/rc 流程。`N` 是正整数，按该目标版本实际交付的不同测试包递增；更换目标版本后重新从 1 开始。仅安装到本人手机验收也属于测试交付。
- 每份新测试包在构建前同步设置 `versionName`，应用内显示、对外 APK 文件名和用户汇报保持一致。相同 APK（SHA-256 相同）重新安装或再次提供不算新包；已交付包的名称不复用给不同内容。
- 日常汇报使用“已安装 `1.2.3-beta.1`（测试包，未发布 GitHub）”等明确阶段的表述。测试通过只说明所列范围通过，不自动使包成为正式发布版；正式包上传前仍称“待发布”。
- 正式 Release 的标题与 `versionName` 一致，Git 标签在前面加 `v`。只有明确获准公开测试版时才创建对应 beta 标签及 GitHub 预发布条目；本机测试默认不建标签或 Release。已发布的编号、标签、附件不重新命名，也不用不同内容覆盖。

### 内部升级编号与本机记录

- `versionCode` 是写入 APK Manifest 的正整数，用于 Android 升级顺序；`versionName` 用于展示，不决定安装包的新旧。用户所说“内部编号留在本机记录”符合职责划分，但不能从 APK 中省略该字段。
- 同一应用身份下，测试与正式包共用一条递增序列；新的安装或分发包使用大于此前已交付包的编号，不随产品版本或 beta 序号重置，也不由三段号拼接。项目默认取上一已交付最大值加 1；构建失败或未交付的重复构建不额外推进，原包重装沿用原编号。
- 编号维护在本机构建配置和验收记录中，不放进常规用户汇报、Release 标题或 APK 文件名；用户主动询问升级问题时再解释。它是内部使用字段，随 APK 可被读取，不是秘密信息。
- 实际交付记录须能定位目标版本、完整 `versionName`、`versionCode`、测试/待发布/已发布状态、源码基线及工作区差异、APK SHA-256、验收范围；执行设备验收时另记实装哈希。沿用本机 HANDOFF 与对应证据，不另建公开构建编号台账。

### 转正式版与既有包的处理

- 只有明确准备正式发布时才移除 beta 后缀，并使用更大的 `versionCode` 重新构建；仅修改 APK 文件名不能改变 Manifest。构建完成仍不等于已创建 GitHub Release，发布继续遵守授权规则。
- 转正式版核对最终 Manifest、签名与 APK 哈希；复用既有 JVM 或功能验证时明确其源码范围与旧包身份，新包所需构建/设备验证按实际差异安排，不把旧实装哈希写成新包验证。
- 旧无后缀测试包保留真实 Manifest、文件名、哈希与验收记录，在当前交接状态中标明“测试包，未发布”，不事后改称 beta。若同一目标版本继续交付测试包，序号接续该版本已交付的测试次数，并在本机交接中写清过渡；不为补标识重打包或重新操作手机。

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
| 一批功能稳定，准备手机验收或交付测试包 | 完整 JVM、应用 APK；需要 instrumentation 或其打包兼容验证时再构建测试 APK | 按同一目标版本准备 `beta.N` 和内部编号，保存源码与 APK 哈希；修正后交付新包推进测试序号，仍属同批功能 |
| 正式发布 | 汇总对应包的回归、设备范围、版本与签名检查 | 按用户发布请求准备无测试后缀的最终包和更大的内部编号，完成相应验证后发布；不把一次打包等同于一次 Release |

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

MiMo 流式播放回归入口：`MimoStreamTest`（SSE 终态/限额、连续 WSOLA 块边界/长度/音高）、`OnlineHttpsTest`（真实本机 TLS 首音先于响应结束、阶段停顿、账号/取消）、`GrowingSpoolTest`（当前及下一批取消、部分播放失败不重放、首音前备用、生产截止与消费背压）。它们使用受控服务数据，不代表官方 MiMo 或 Android 听感验收。

测试位于本机 `app/src/test/java/app/noveltts/`；设备探针位于 `app/src/androidTest/`。以下是定位入口，不代表每次都运行全部，也不代表已有完整覆盖。

| 改动 | 首先查看的回归 |
| --- | --- |
| 文本、角色与别名 | `TextPipelineTest`、`SpeakerAttributionTest`、`RolePatternFieldTest`（符号插入、选区与中文输入）、`ResourceBudgetTest`、`LargeTextRegressionTest` |
| 已知人物归属精度与冲突 | `SpeakerPrecisionTest`、`SpeakerPrecisionInvariantTest`，同时保留原归属与阅读输入边界回归 |
| 阅读器输入边界与角色回落 | `ReaderInputBoundaryTest`、`BuiltInRoleSettingsTest`；前者刻画现有限制，不能替代真实阅读器联动验收 |
| 书籍人物、固定绑定与恢复 | `BookRolesTest`、`BookRolesRepositoryTest`、`BookBackupTest`、`BookVoiceFallbackTest`；Android 隔离探针 `BookRolesDeviceProbe` 通过 runner 的 `mode=books` 选择，构建不代表执行 |
| 按书人物候选 | `CharacterDiscoveryTest`、`CharacterCandidatesTest` 核对直接引语、去重、人工确认/忽略、旧 schema、迟到版本及绑定；设备 `mode=characterCandidates` 使用临时书籍核对三入口和当前唤醒锁开关，保留夹具供主要 UI 操作，结束必须还原本轮完整配置基线。候选准确率仍以日常反馈收敛 |
| 启动 IO 与续读队列 | `ReadingWriteQueueTest` 核对 FIFO、去重、失败隔离与排空；设备 `mode=startupIo` 区分进程冷/热、主线程调用与后台完成，`startupConsistency` 按 seed/verify/shared 核对独立文件读写、重启续读及分享正文。测试数据会改正文与快照，先备份 |
| 页面状态与职责边界 | `PageOwnershipTest` 核对跨域原子更新、导航后操作结果、ReadingRequest 冻结、回落不改绑定及书库错误；结合规则/书籍/恢复、续读和取消回归。Android 本机探针通过 `PlaybackProbeAccess` 定位 AppPlaybackController / EntryDependencies，避免把旧 Main 私有字段当作固定接口；探针编译不等于实际执行 |
| 主身份与兼容范围 | `VoiceIdentityBoundaryTest`、`IdentityPreferencesTest` 覆盖引用不转换、人物重选、缺失映射、凭据失败提交与清除不复活，`BookBackupTest` 覆盖旧备份拒绝；Android `mode=identityMigration` 按 seed → 重启进程 → verify → cleanup 核对普通偏好不迁移、旧文件保留、两代密文读取、唯一新服务及旧组件不存在，要求设备已有升级密钥。运行仍需设备授权及备份；不创建/删除旧生产密钥，编译不能替代执行 |
| 底部弹层、系统栏与拖动 | 所有入口复用 `AppModalBottomSheet`；在真实窗口执行下拖后快速反向上甩、短拖取消和内容滚动，松手并等待动画收敛后连续采样手柄位置，须保持非空且不再变化；补键盘/脏草稿/旋转。点击与旋转回归不能替代手势回归，JVM 通过不能证明锚点动画稳定。原因见[弹层稳定性笔记](../.agents/notes/implemented/bug-fix/2026-12-01-bottom-sheet-stability.md) |
| 书籍表单与主题交互 | `BookEditorValidationTest` 校验姓名/别名边界、去重及同书冲突；`ThemeModeTest`、`ThemeColorTest` 校验主题值、静态配色关键文字对比度与旧系统回落，`BackupSettingsCompatibilityTest`、`PageOwnershipTest` 覆盖颜色备份与状态投影。Android `mode=theme` 的 `ThemeDeviceProbe` 按 seed → verify → finish 分进程核对隔离偏好持久化、真实备份 codec、默认恢复及动态配色 API，finish 清理主偏好、凭据和回执夹具；页面选择、播放保持和触控语义另按改动面核对，API 成功不等同像素验收 |
| 规则保存、草稿、导入 | `RoleSaveTest`、`RuleEditorSaveTest`、`RuleMutationsTest` |
| 规则字段与备份设置转换 | `RuleCodecCompatibilityTest`、`RulesRepositoryMigrationTest`、`RulesImportTest`、`RuleDraftsTest`、`DraftBaselineTest`；`BackupSettingsCompatibilityTest`、`BackupSettingsTest`、`BackupManagerTest`、`AuditBackupTest` 核对三种解码政策、倍率、缺键/空值及排除项。设备 `ConversionDeviceProbe` 通过 runner 的 `mode=conversion`、先 `phase=seed` 再独立进程 `phase=verify` 验证 Android JSON/文件/偏好/临时 Keystore；夹具使用独立目录与偏好前缀，verify 清理，不删除 Keystore 主密钥。SAF 与设备升级另走 UI；[归属决定](../.agents/notes/implemented/architecture/2026-12-01-rule-codec-and-backup-settings.md) |
| 共享音色筛选与声音池批量操作 | `VoiceFiltersTest` 覆盖来源身份、组合条件、未知元数据、偏好兼容、目录失效和 64 项原子拒绝；连同书籍与规则保存回归。SharedPreferences、旋转、管理返回草稿与固定包隔离另做设备验收 |
| 费用说明与来源判定 | `VoiceCostsTest` 覆盖官方/自定义来源、伪后缀、端口、模型、免费/付费并存、免认证未知、离线许可与活动过期；交付前重核官方出处和日期，不能从测试推断账号额度 |
| 已保存 Key 取回 | `SavedServiceKeyTest` 使用假凭据核对元数据不解密、来源/版本/摘要隔离、缺失/解密失败、停用服务和迟到结果；复用服务/备份回归。Android Keystore、后台/旋转、敏感剪贴板及失败回滚用临时 Key 验收，禁止真实 Key 进入探针报告 |
| 系统回调与参数 | `SynthesisCallbackPumpTest`、系统 TTS 设备探针 |
| 在线短段合并与系统预取 | `OnlineSynthesisBatchesTest` 覆盖真实规划到受控合成的请求数、角色/参数/版本/备用边界和原索引恢复；`OnlineSystemPrefetchTest` 覆盖 spool/pump 背压、预取上限、线程、停止恢复和失败尾部交付。`SynthesisCallbackPumpTest` 区分有序合成错误与立即 stop/fail；JVM 字节/时序不代表 Android 实际听感或 MiMo 延迟，设备配对方法见[实施笔记](../.agents/notes/implemented/architecture/2026-12-04-online-speech-latency.md) |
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

### 本机在线延迟模拟

本机测试工具 `app/src/test/tools/Run-MimoSimulation.ps1` 通过独立 Gradle init 脚本运行 `MimoLatencySimulation`，不构建 APK、不安装手机、不请求 MiMo，也不在常规 JVM 回归中自动执行。使用真实规划、批次、spool、系统回调 pump、MiMo JSON/WAV 解码与 PCM 参数处理，但服务时延、音频和消费时钟由夹具模拟；当前倍率为 1，不能据此判断非 1 倍 WSOLA 性能。无 Android Binder、音频设备、账号额度或共享调度竞争。

```powershell
# 五种策略、两种耗时假设、两个样本，各重复三次。
& .\app\src\test\tools\Run-MimoSimulation.ps1
# 仅实验候选：保留首句，剩余同声短句合并预取，与串行基线对照。
& .\app\src\test\tools\Run-MimoSimulation.ps1 -FirstShort
```

结果写入新的 `.tmp/mimo-simulation-<时间>/`，包含逐次 `verification.json`、中位数 `summary.md` 和源码摘要。只使用 `status=completed` 的结果；首轮无效计时数据保留作废标记。模拟采用 0.1 时间比例，墙钟除以该比例仅用于假设内比较，CPU/GC/调度误差也会被放大；记录所有重复值，不从三次样本报告 P95 或真实服务改善比例。`first_short_prefetch` 只存在于测试工具，不能误认为产品已经启用；生产调整仍参考真实服务与设备证据。

### 手机验证与证据范围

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

- `noveltts:<packId>:<engineCode>:<voiceCode>` 是唯一生成和解析的音色身份。配置中的音色引用是不透明值，按原文读写，缺失时保留给用户重选；不转换旧前缀、不合并新旧键，不替换正文、正则、指令、URL 或密文。原版语音包读取独立保留，新导入原包直接生成 NovelTTS 音色。
- 系统服务只保留 `NovelTtsService`，HTTP 旧 ID 按未知音色报错。普通设置、正文与续读直接使用 `noveltts*` 文件，不复制旧文件、不搬移旧内容键。仅旧凭据密文复制到 `noveltts.secrets`，目标优先，提交后保存独立回执，防止清除后复活。新密文使用 `noveltts:v1:` envelope 和 `noveltts.credentials.v1` 密钥，旧密文用原 `multitts.license` 读取；读取不得重加密、创建缺失旧密钥或改变账号 stamp。取舍见[取消旧应用自动迁移](../.agents/notes/implemented/simplification/2026-12-05-remove-legacy-app-migration.md)。
- 规则文件损坏与不存在必须区分。局部变更锁内读最新文件，编辑器校验打开时的基线；删除角色保留定向替换及 targetRoleId。不能拿旧 UI 副本覆盖整份配置。
- 书籍长期绑定与请求短期上下文分开；`BookRolesRepository.prepare` 只填补未绑定人物，不因停用或重排改写旧绑定。三入口均在配置锁内读取当前书籍后冻结计划，回落音色不得写回人物；编辑使用原书 ID/版本，不从当前书籍重新猜保存目标。
- 书籍主文件及 `.bak` 必须加入恢复事务；应用备份仅接受 schema 2，其他版本明确拒绝，书库内部 schema 1 不受影响。当前格式备份不含书库时保留本机；导入书库按 ID 整本合并，损坏和过期预览均不能无声覆盖。
- 事务入口 `ConfigurationRecovery` 与 `RestoreTransaction` 同在 `data/backup/RestoreTransaction.kt`。回滚前完整校验 journal；先保留可恢复副本，再替换。
- 包安装走临时目录、校验、备份、替换与失败恢复，不能先删除旧包。YAML 去除原类标签后用 `SafeConstructor` 解析，不能加载原 APK 的类。
- 不支持或缺模型/许可证的音色不能提供给系统。导入声明成功不等于后端已实现。

### 合成、协议与生命周期

- Edge GEC 的特殊哈希、时间分桶及 CS64 小端顺序以 `EdgeGec` 和固定向量为准；不要改为普通 SHA-256。端点、握手头及版本参数以 `SettingsStore` / `EdgeTtsEngine` 为准，不复制旧文档中的“最新浏览器版本”。
- Edge 二进制帧 payload 从 `2 + headerLength` 开始；不能按双 CRLF 搜索后再固定跳字节。
- 微软当前 SDK/JNI 组合固定为 1.37.0 的本机方案。不能混换版本，不能延续已撤销的“已补 DT_NEEDED”结论。历史建议的 embedded 依赖迁移必须另作当前证据核对。
- spool 超时先保存阶段快照与超时终态，再取消该尝试的句柄，避免同步取消回调覆盖原因；每次尝试独立持有截止定时器和句柄，当前批及一批预取一并取消。官方 MiMo 增量 spool 已交付音频后不得整段重试或换声。生产完成撤销截止，正常播放背压不算网络超时；预取失败等轮到该段才上报。停止后 AudioTrack 写入异常和迟到回调必须有界清理。
- 系统 TTS 只由框架消费线程调用回调，静音也遵守 `maxBufferSize`；失败和空输入必须有终止回调。ISO3 locale 与音色 ID 不混用，服务保留 `CATEGORY_DEFAULT`。
- 播放对象生命周期不重新绑定到 Activity 销毁；暂停试听与整篇朗读的恢复语义分开。取消只影响所属请求和会话。
- worker 超时/中断后先解绑、再终止、等待 Binder 断开后释放队列；保留中断标志，不能降级到主进程执行不可信正则。
- `PackYaml` 缓存的是完整清单内容，`VoiceCatalog` 缓存的是短期可用性；二者不等于 PCM 缓存。配置变化需失效，冷扫描仍须单独评估。
- 参数换算、系统音量、重试和空音频语义见 ARCHITECTURE；不要仅为让不同入口的耗时数字相同而修改它们。

### Compose 与交互

当前页面与按钮行为只维护在 [ARCHITECTURE 的界面契约](ARCHITECTURE.md#界面与播放交互契约)。本节维护修改约束，不复制页面清单；[apple-design](../.agents/skills/apple-design/SKILL.md)用于可预测操作、即时反馈和信息层级评估，按 Android 原生组件落地，不照搬网页样式。

- 工作台和迷你播放条共用 `ReadingControls`；停止试听必须调用 `stopPreview`，不能清除原朗读。准备计划以 `currentSegmentIndex = -1` 表达，不从状态文案推断可暂停性。相关状态判定用 `ReadingControlsTest`，领域写入隔离用 `PageOwnershipTest` 回归；仍不等于实际音频或触摸验收。
- 全局滑块的显示和有效区间复用 `SynthesisParameters`，不另造参数换算或迁移旧值。全局及来源语速拖动只改页面草稿，松手保存；加减按当前整数精度提交，边界禁用，重置回到实际默认值。区分下一请求的合成音量与当前媒体音量，不把偏好更新描述成实时重合成。清空撤销只存当前页面内存，不能把长正文副本放入 `rememberSaveable`。
- 页面来源和详情由 `PageNavigation` 与 MainUiState 维护，配置/播放投影不能覆盖导航字段；主导航重置分支，声音内部切分保留调用来源。使用 `PageNavigationTest` 覆盖来源、循环去重及投影隔离；Android 返回优先级仍需设备核对。抽屉处理返回须覆盖 targetValue 为 Open 及动画进行中，不能只检查 isOpen。
- 设置首页和详情标题共用 `SettingsDetailPage`，外壳负责唯一导航标题，内容不另造返回状态。页面保存状态只存轻量筛选/滚动，敏感凭据与长正文副本不进入保存状态。自定义可点击行至少 48 dp，滑块和加减/重置提供名称与实际值语义；保留系统字号与 Material 的默认反馈。平台行为参考 [Compose 无障碍默认行为](https://developer.android.com/develop/ui/compose/accessibility/api-defaults)。

- `RoleConfigSheet` 的编辑基线有意固定；不要把 `state.roles` 加成会中途重置基线的 remember key。Sheet 的 `confirmValueChange` 保持稳定引用，变化值通过当前状态读取，避免重建导致反复入场。
- `BookEditorSheet` 同样固定打开时的原书 ID/版本；草稿与操作 ID 用 `rememberSaveable` 保留，异步任务仍由 ViewModel 持有。不要把新加载的书库作为重置草稿的 key；声音池绑定和手动指定音色分别保留，切换模式不能隐式清空。姓名草稿最多接收 256 字符、别名原文最多 2048 字符，超长输入保留原草稿并提示；保存时仍按书名 80、人物名/别名 60、16 个别名校验。UI 校验须与仓库的 trim、去重、同名冲突和限额一致，不能替代锁内校验。
- 书籍回归覆盖搜索/无匹配、连续多选池音色、64 项上限、失效音色保留、重排、取消确认、保存失败草稿、合并目标提示，以及 POOL → FIXED → DEFAULT → POOL 后原绑定仍在；关闭声音池只停止本面板发起且仍在播放的试听。
- 外观详情与顶栏共用 `AppearanceSelector`，其中明暗选择复用 `ThemeModeSelector`。新增配色时同时维护成对的主色/文字/容器和静态对比度测试；默认青绿、暖橙告警与红色错误语义保留。`themeColor` 必须同步 SettingsStore、状态投影及备份白名单；旧系统仅显示回落，不改写系统取色偏好。选择和恢复默认沿用 SharedPreferences.apply，立即更新内存，不能宣称等同于耐久落盘。相关 Android 验证按实际改动核对主题切换、系统取色、重启保存及当前草稿/播放保持。
- UI 验证按实际改动面或用户反馈定点核对固定保存区、列表末尾、清空与错误提示可达；窄屏（约 360/375 dp）、横屏、系统大字号、键盘展开、系统减少动画、TalkBack、手势/三键导航栏与 Android 15+ 系统栏属于专项适配参考维度，仅在改动直接涉及对应布局/无障碍/系统栏或出现具体异常反馈时按需检查，不作为每次日常小改的强制全量矩阵。静态文本颜色对比度计算不替代实际渲染与遮罩核对，未测维度如实保留为未覆盖，不因此自动建单。
- 旁白/对话显示的可能是回落音色。用户只改倍率时用 `updateBuiltInMultipliers`，不要把回落音色写成用户主动选择。
- 保持默认青绿主色、少量暖橙提示、清晰阅读层级和现有 `AppIconGlyph`；主题颜色通过统一 ColorScheme 选择，不在业务组件写死新配色，不新增图标库或整体移植网页动效。
- 控件保留文字/语义与足够触控区，不能只靠颜色表达状态。动画不延迟错误和播放控制；无后端的入口不能伪装成可用操作。
- UI 适配是否通过只在对应证据记录，不在设计规范里假定完成；具体异常进入本机问题台账，无故障的未测维度不自动建单。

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
