# Agent Note: R8 代码资源收缩、原生库裁剪与可调试瘦身测试变体

Status: implemented

## Problem

在完成实录切章音效与近期并发稳定性改动后，现有可调试安装包体积达 `67.91 MB`，其中微软离线 SDK 原生库占用 `51.60 MB`（76%）、未收缩 DEX 占用 `15.00 MB`（22%）：

1. **打包了 4 个应用完全未使用的离线识别与唤醒库**：NovelTTS 仅调用微软嵌入式 TTS 合成，但 `jniLibs` 中默认携带了语音识别（`extension.embedded.sr` / `extension.embedded.sr.runtime`）与关键词唤醒（`extension.kws` / `extension.kws.ort`），白白增加约 `15.3 MB` 固定体积。
2. **`release` 构建未启用 R8 收缩与资源裁剪**：`app/build.gradle.kts` 长期关闭 `isMinifyEnabled`，使 DEX 保持在 `10–15 MB` 区间；同时 `:rules` 子进程的 [RuleWire.kt](../../../../app/src/main/java/app/noveltts/rules/RuleWire.kt) 强校验类名反序列化、微软 SDK 依赖 JNI 回调，需要经核验的保留规则。
3. **测试期同签名覆盖与日志取证冲突**：若真机实测直接安装 `isDebuggable = false` 的纯 `release` 包，将无法继续通过 `adb run-as` 拉取原始 JSONL 诊断日志与做安装前配置 SHA-256 备份还原，不利于同步验证后台冻结、连接池与 R8 运行态。

## Decision

先行落地 [Android 安装包体积与 16 KB 内存页兼容性](../../proposed/process/2026-12-16-android-apk-size-and-16kb.md) 提案的**阶段 1–3（`1.37.0` 稳健瘦身路线）**，沿用微软离线 SDK `1.37.0`，降低旧模型与许可证的兼容风险，并将 `client-sdk-embedded:1.53.1` 与 16 KB 大页全兼容留作下一独立阶段：

### 1. R8 代码与资源收缩（[proguard-rules.pro](../../../../app/proguard-rules.pro)、[build.gradle.kts](../../../../app/build.gradle.kts)）

- `release` 开启 `isMinifyEnabled = true`、`isShrinkResources = true`，加载 `proguard-android-optimize.txt` 与模块规则 [proguard-rules.pro](../../../../app/proguard-rules.pro)。
- 首轮规则启用 `-dontobfuscate`（保留清晰崩溃堆栈且几乎不增加体积），并精确保留三类运行期反射/序列化/JNI 边界：
  - `app.noveltts.domain.**`（`RuleWire.resolveClass` 强校验 `app.noveltts.domain.` 类名反序列化）；
  - `app.noveltts.rules.**`（`:rules` 子进程 IPC 与 `RuleWire` 契约）；
  - `com.microsoft.cognitiveservices.speech.**`（微软 SDK JNI 绑定与 `PushAudioOutputStreamCallback`）。

### 2. 原生库精确裁剪与不压缩策略（[build.gradle.kts](../../../../app/build.gradle.kts)）

- 在 `packaging.jniLibs.excludes` 中明确排除 4 个语音识别与唤醒 `.so`（合计减少约 `15.3 MB`）：
  - `**/libMicrosoft.CognitiveServices.Speech.extension.embedded.sr.so`
  - `**/libMicrosoft.CognitiveServices.Speech.extension.embedded.sr.runtime.so`
  - `**/libMicrosoft.CognitiveServices.Speech.extension.kws.so`
  - `**/libMicrosoft.CognitiveServices.Speech.extension.kws.ort.so`
- 将 `packaging.jniLibs.pickFirsts` 中原先的通配项 `**/libMicrosoft.CognitiveServices.Speech.extension.*.so` 收窄为 8 个明确保留的扩展库白名单（加 `core`、`java.bindings`、`libc++_shared`），防止通配 `pickFirsts` 将已被 `excludes` 排除的 4 个 SR/KWS 库重新拉回 APK；保留 `extension.onnxruntime.so` 供 `embedded.tts.runtime.so` 直接依赖。
- 维持默认 `useLegacyPackaging = false`（原生库不压缩），保持现代 Android 直接 `mmap` 加载且不在安装后额外解压占用存储。

### 3. 新增 `beta` 可调试瘦身测试构建类型（[build.gradle.kts](../../../../app/build.gradle.kts)）

- `release` 保持 `isDebuggable = false`，面向最终发布包构建；
- 新增 `beta` 构建类型：`initWith(getByName("release"))`，共享 R8 裁剪、资源收缩与 4 库原生裁剪配置，仅设置 `isDebuggable = true`、`signingConfig = signingConfigs.getByName("debug")` 与 `matchingFallbacks += listOf("release", "debug")`。由此在测试阶段既可真机验证 R8 与原生库裁剪，又延续现有测试签名无损覆盖升级并保留 `adb run-as` 拉取 JSONL 日志与配置备份能力。

## Existing decisions

- **分阶段落实并互链**：[Android 安装包体积与 16 KB 内存页兼容性](../../proposed/process/2026-12-16-android-apk-size-and-16kb.md)。本篇落实其阶段 1–3（`1.37.0` 稳健路线：R8 + 资源收缩 + 4 个 SR/KWS 原生库裁剪 + 不压缩）；阶段 4（升级 `client-sdk-embedded:1.53.1` 与 16 KB 大页全兼容）仍保留在原提案中待旧离线模型授权实测后独立推进。
- **沿用并互链**：[开源构建体系接入与文档瘦身](2026-12-08-open-source-build-and-doc-slimming.md)。延续公开仓库不提交专有 `jniLibs/`、不硬编码正式发布签名密钥的边界。
- **沿用并互链**：[Edge TTS 流式解码、连接复用与规则规划缓存](../architecture/2026-12-09-edge-streaming-and-rules-ipc-cache.md)。R8 保留规则显式守住 `:rules` 子进程 `RuleWire` 序列化类名白名单不变量。

## Alternatives considered

### 1. 本轮直接一步升级 `client-sdk-embedded:1.53.1`（44.60 MB，16 KB 全兼容）

- **最强理由**：一次解决 Android 15/16 的 16 KB 内存页对齐并去掉本机手工维护 `jniLibs/` 的成本。
- **未采纳原因**：微软 1.40+ 加强了离线模型许可证校验，现有旧离线包兼容性尚未真机核实；本轮同时携带防后台冻结静音保活、Edge 8s 断流、HTTP 整句重试、2 槽连接池与认证在线缓存等多项运行时改动，应避免把第三方离线 SDK 大版本授权风险混入同一批排障，留待下一独立步骤单测并可随时回退。

### 2. 直接安装 `isDebuggable = false` 的纯 `release` 包进行本轮实测

- **最强理由**：与最终发布态 100% 一致（含 R8 全部激进优化），无需维护额外 `beta` 构建类型。
- **未采纳原因**：`isDebuggable = false` 会令 `adb run-as` 失效，无法在真机长测后直接导出原始 JSONL 诊断日志做量化复盘，也无法在安装前执行自动配置备份与 SHA-256 核对；先用 `beta` 变体完成本轮长测，正式发版再构建 `release`。

### 3. 开启 `useLegacyPackaging = true` 压缩原生库（APK 约 17.7 MB）

- **最强理由**：APK 下载体积可进一步腰斩。
- **未采纳原因**：安装时系统会另解压 `36.33 MB` 原生库到设备存储，反而使手机实际占用高于不压缩的 `39.63 MB` 方案且丧失直接 `mmap` 加载优势，维持不压缩。

## Verification

- **构建与单测**。12 月 20 日的 `:app:testDebugUnitTest` 报告共 515 项，514 通过，1 项可选样本评估跳过。升版前验证了 `:app:compileDebugAndroidTestKotlin`、`:app:assembleBeta` 与 `:app:assembleRelease`。升版后重新构建 `:app:assembleBeta` 和 `:app:assembleDebugAndroidTest`。
- **静态核验**。两包均含 12 个未压缩原生库（36,329,592 B），不含 4 个 SR/KWS 库。四份实录 WAV 的 SHA-256 均与源码一致。`zipalign -c -P 16 4` 通过仅说明 ZIP 对齐符合要求，ELF 加载段仍有兼容缺口。
  - `app-beta.apk` 为 1.3.1-beta.11（30），44,045,917 B，两个 DEX 压缩后合计 6,836,947 B。可调试，签名证书与一加 beta.10 一致。
  - `app-release-unsigned.apk` 是升版前的 1.3.1-beta.10（29）未签名样包，39,631,219 B，单个 DEX 压缩后 2,421,314 B。仅用于静态对照。
- **小米 M2102J2SC，Android 13**。beta.7 覆盖升级至 beta.11 后，24 份配置与偏好 SHA-256 一致。外部 UiProbe 读取主页，`app.noveltts:rules` 进程运行。微软离线云希 116 次引擎尝试均返回 `code 0`，耗时 211–707 ms。15:22 起的正常使用窗口未查到 NovelTTS 崩溃。
- **探针限制**。15:22 前，debug 仪器探针在 R8 beta 宿主中因缺少 `kotlin.ExceptionsKt` 和 `Intrinsics.checkNotNullExpressionValue` 退出。该项未通过。按[开发手册](../../../../docs/DEVELOPMENT.md)匹配构建变体，beta 使用外部检查器和真实请求验证。
- **一加 PJX110，Android 17（API 37）**。beta.10 覆盖升级至 beta.11（30）后 20 份配置与偏好 SHA-256 一致；2026-12-22–23 连续 87.8 分钟真机听书（233 次系统 TTS + 557 次 HTTP 转发，`:rules` 子进程正常工作）无崩溃或 R8 反射/裁剪异常。
- **待验**。一加 PJX110 仍需补测前台游戏下 HTTP 转发防冻结；正式发布前还需用对应版本的签名 release 包验证覆盖升级、规则进程和三入口朗读。

## Consequences

- **收益**。相对 beta.10 调试包的 67.91 MB，beta.11 测试包为 44.05 MB，减少约 35.1%，保留调试签名及 `adb run-as` 取证能力。未签名 release 样包为 39.63 MB，最终大小以正式签名包为准。
- **代价与后续边界**：
  - `1.37.0` 路线仍有 11 个原生库为 4 KB ELF 对齐，Android 16 KB 内存页全兼容留待后续在原提案阶段 4 独立验证 `client-sdk-embedded:1.53.1` 与旧离线包许可证；
  - `beta` 构建类型在 AGP 中会打印一条关于 `debuggable + isMinifyEnabled` 禁用代码激进优化的标准提示，属预期行为；若未来需要验证 `release` 的全量激进内联优化，可在发版前单独用 `release` 做一次手测冒烟。
