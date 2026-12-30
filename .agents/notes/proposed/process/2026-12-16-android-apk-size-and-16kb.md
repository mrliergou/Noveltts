# Agent Note: Android 安装包体积与 16 KB 内存页兼容性

Status: proposed

## Problem

1.2.4 到 1.3.1-beta.6 的 APK 从 66.55 MB 增至 67.32 MB，其中 DEX 增加 0.76 MB，原生库持续占用 51.60 MB。两包的清单均标记为可调试。加入四款实录音效后的本地调试包为 67.91 MB，其中原生库占 76%，DEX 占 15.00 MB，四份 WAV 占 0.54 MB。体积最大的固定成本来自微软离线引擎，近期增量主要来自代码和音频。

裁剪前的对照构建通过 APK 的 ZIP 对齐检查，16 个 arm64 库中仅 AndroidX 图形库的 ELF 加载段满足 16 KB 对齐。其余 15 个库的最小对齐为 4096 字节。应用要同时保留已有离线音色、支持大页设备、减少下载与安装占用，需要分别确认 SDK 兼容性和构建收益。

## Proposal

1.3.1-beta.11 起已采用[阶段 1–3 的构建方案](../../implemented/process/2026-12-20-r8-shrinking-and-native-lib-trimming.md)（`beta.14` 测试包体积稳定在 ~42.0 MiB），保留离线 SDK 1.37.0。小米已测试可调试的 beta 包，正式签名 release 随 1.3.1 发布验收。

后续小版本（待 `1.3.1` 稳定发布并按 `1.3.x` 路线推进时）按大页设备与 SDK 升级条件择机推进阶段 4：验证新版微软 Embedded SDK、旧模型授权和 16 KB 内存页兼容性（现有 `microsoft` 离线包继续支持；新增离线引擎与现成离线包适配已于 2026-12-21 放弃，见[被否提案](../../rejected/architecture/2026-12-16-independent-engine-adapters.md)）。优先维护一个含离线合成的 arm64 完整包，按相同变体跟踪体积。以下样包仅供实验对照。

### 对照实验

基于 d140aa7 加四款实录音效的主源码，使用 Gradle 9.6.0、AGP 9.5.0、arm64-v8a 和相同资源。除现有调试包外，均为隔离目录下的未签名 release 实验。MB 按 1,000,000 字节计。DEX、原生库均取 APK 内实际存储字节，余量包括资源、音效、元数据和对齐开销。末列为通过 ELF 加载段检查的库数与总数。

| 组合 | APK（MB） | 原生库（MB） | DEX（MB） | ELF 16 KB |
| --- | ---: | ---: | ---: | ---: |
| 现有调试包，1.37.0 | 67.91 | 51.60 | 15.00 | 1/16 |
| 现有 release 配置，1.37.0 | 62.97 | 51.60 | 10.11 | 1/16 |
| 1.37.0 全库，R8 与资源收缩 | 54.90 | 51.60 | 2.40 | 1/16 |
| 1.37.0 裁剪识别与唤醒，R8 | 39.60 | 36.33 | 2.40 | 1/12 |
| 1.53.1 全库 | 67.55 | 54.53 | 11.76 | 14/14 |
| 1.53.1 全库，R8 | 57.83 | 54.53 | 2.39 | 14/14 |
| 1.53.1 裁剪识别与唤醒，R8 | 44.60 | 41.35 | 2.39 | 10/10 |
| 同上，额外压缩原生库 | 17.73 | 14.55 | 2.39 | 10/10 |
| 仅在线，移除离线 SDK 和适配器，R8 | 3.11 | 0.01 | 2.32 | 1/1 |

实验均通过 Build Tools 36.1.0 的 `zipalign -c -P 16 -v 4` 检查。另逐库解析 ELF64 的每个 PT_LOAD，检查 p_align 至少 16384 且文件偏移与虚拟地址对 16384 同余。四款 WAV 的解包摘要与源码资源一致。DEX 可定位应用入口、系统 TTS、播放与转发服务、规则子进程及 RuleWire。运行期验证留到设备阶段。[Android 内存页指南](https://developer.android.com/guide/practices/page-sizes)

### 分阶段验证与回退

1. **建立可覆盖升级的发布构建。** 本机 1.2.4、beta.6 与当前调试包通过签名验证，证书摘要一致。先确认签名链可延续，以原 applicationId、兼容签名和更高 versionCode 验证升级。现有包带调试标志，先备份配置并确认恢复路径，切换到不可调试版本后须另外验证诊断与备份能力。开发期保留调试构建。签名配置留在本机。
2. **只处理代码和资源。** release 启用 isMinifyEnabled、isShrinkResources 和 proguard-android-optimize.txt。首轮用 -dontobfuscate，完整保留 app.noveltts.domain、app.noveltts.rules、com.microsoft.cognitiveservices.speech 三个包及子包的类与成员。[RuleWire](../../../../app/src/main/java/app/noveltts/rules/RuleWire.kt) 按类名限制反序列化，保留规则必须覆盖对象图和 JNI 回调。验证通过后才逐步收窄。失败时回到相同 SDK 的普通 release，保留规则校验。[Android R8 指南](https://developer.android.com/topic/performance/app-optimization/enable-app-optimization)
3. **单独裁剪原生库。** 对同一 SDK 精确排除 extension.embedded.sr、extension.embedded.sr.runtime、extension.kws、extension.kws.ort 四个 .so。核对最终 APK 清单，实验中保留通配 pickFirsts 时四库仍被打入。1.37.0 仍需处理 AAR 与本地同名库，限制 pickFirsts 到具体保留项。先用同一旧模型比较全库和裁剪包，加载异常时按组恢复。1.53.1 的 embedded.tts.runtime 直接依赖 onnxruntime，必须保留这份 18.28 MB 库。动态加载还需实测。
4. **验证新版离线引擎。** 在独立候选构建单用 [client-sdk-embedded 1.53.1](https://repo.maven.apache.org/maven2/com/microsoft/cognitiveservices/speech/client-sdk-embedded/1.53.1/)，隔离旧 jniLibs 和同名优先规则。先测全库，再测裁剪。核对 [MicrosoftEmbeddedEngine](../../../../app/src/main/java/app/noveltts/engine/microsoft/MicrosoftEmbeddedEngine.kt) 对 c++_shared 的预加载、新版 Java 回调和模型授权，并同步 [EngineManager.cacheRevision](../../../../app/src/main/java/app/noveltts/engine/EngineManager.kt) 中的 SDK 版本，验证冷缓存真实合成。微软从 1.40 起要求模型许可证，1.44 起支持 Android 16 KB。旧包能读取 license.txt 仅说明应用找到了字符串，仍须核实模型和授权可被新版接受。若旧包失败，保留已验收的 1.37.0 方案并单列大页兼容缺口。[微软版本记录](https://learn.microsoft.com/en-us/azure/ai-services/speech-service/releasenotes) · [Embedded Speech Android 接入](https://learn.microsoft.com/en-us/azure/ai-services/speech-service/embedded-speech)
5. **跟踪后续增长。** 用同一变体、ABI 和签名方式按版本记录 APK 总字节、DEX、原生库清单、资源与实录音效、签名摘要及两种对齐结果。新增原生库或体积跳增时附上来源与实测收益。代码维护独立评估。当前主源码 207 个 Kotlin 文件、44,682 行（含空行与注释）。优先在相关需求中拆分 MainViewModel 中的歌单与语音包操作、OnlineServicesPage 中的服务编辑和模型选择，保留状态所有者和取消语义。以回归范围和职责为依据评估拆分，体积收益由相同配置构建复测。

### 相关决策

阶段 1–3（`1.37.0` 稳健路线：R8 代码与资源收缩、精确排除 4 个 SR/KWS 原生库、不压缩原生库及 `beta` 可调试瘦身测试变体）已于 2026-12-20 实施，见[R8 代码资源收缩、原生库裁剪与可调试瘦身测试变体](../../implemented/process/2026-12-20-r8-shrinking-and-native-lib-trimming.md)；本提案剩余推进范围为阶段 4（升级 `client-sdk-embedded:1.53.1` 并验证旧离线模型授权与 Android 16 KB 内存页全兼容）。

与[开源构建边界](../../implemented/process/2026-12-08-open-source-build-and-doc-slimming.md)、[就近许可证](../../implemented/feature/2026-12-06-pack-embedded-license.md)和[规则进程缓存](../../implemented/architecture/2026-12-09-edge-streaming-and-rules-ipc-cache.md)部分重叠，沿用公开仓库隔离专有二进制、许可证查找顺序与进程通信契约。音效、角色识别、UI、旧迁移清理和更新入口笔记只涉及各自的体积取舍。自动配音提案独立保留。现有决定均继续有效。

## Alternatives considered

- **压缩原生库。** 17.73 MB 适合下载带宽受限的场景。清单标记 extractNativeLibs=true，安装时另解出 41.35 MB，APK 加解压库约 59.08 MB，实际占用还受文件系统和运行时编译影响。日常完整包优先直接加载未压缩库。
- **单独发布在线版。** 3.11 MB 样包保留在线引擎、规则与界面，体积优势最大。样包仅用于估算，仍需处理离线音色入口、已有绑定、版本间切换与升级提示，且双版本增加回归成本。待有独立需求再考虑。
- **只升级 SDK。** 1.53.1 全库能满足静态对齐要求，但相同 release 基础配置增加约 4.58 MB，还涉及模型授权变化。先量化独立改动再组合。

## Acceptance criteria

- 在干净源码和含旧本地库的工作区分别构建，核对每个目标包的 ABI、库名、来源版本、ELF、ZIP、清单权限、签名与四份 WAV。R8 对 ContextAccessor 和 BlockHoundIntegration 的服务描述符警告需定位依赖并验证可达性。保留构建映射和对照报告。
- 执行 :app:testDebugUnitTest、:app:compileDebugAndroidTestKotlin、:app:assembleRelease，重点覆盖 RuleWireTest、VoicePackParserTest、OnlinePackTest、BackupManagerTest 和 ChapterSfxTest。另在实际收缩包验证规则进程冷启动、缓存复用、超时重连、旧备份、语音包扫描与音效试听。
- 获设备授权后先备份配置，在 arm64 的 4 KB 与 16 KB 环境确认实际页大小，分别覆盖升级、冷启动与连续播放，核实大页环境原生运行。应用内、系统 TTS、HTTP 各验证离线包本地许可证与全局回退、在线合成、切换音色和取消，比较首音、连续朗读、内存峰值与安装占用。测试后还原配置。
- 任一阶段出现旧模型失效、规则进程错误、合成回调失效或绑定丢失，退回最近通过的构建配置，修复后重测。已安装环境通过同签名更高版本的修复包恢复。

## Risks

目前证据覆盖构建与静态包检查。旧版 39.60 MB 路线仍有 11 个 4 KB 库。新版 44.60 MB 路线的模型授权、运行时动态加载和大页真机表现待验证。R8 可能影响反射、序列化及回调。实验所用保留规则偏宽，后续收窄需单独测量与回归。
