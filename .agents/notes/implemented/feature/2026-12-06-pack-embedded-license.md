# Agent Note: 微软离线语音包支持就近读取包内许可证

Status: implemented

## Problem

不同微软 Embedded Speech 离线语音包可能携带各自独立的许可证字符串，而原有实现只从应用全局加密设置读取唯一一份许可证。导入多个需要不同许可证的离线包时无法并存使用，带许可证的自制离线包也必须在导入后额外手动粘贴激活。

## Decision

在保留全局设置兜底许可证（兼容不含许可证文件的原版双 YAML 离线包及既有 `multitts` 只读加密凭据）的前提下，离线语音包按就近优先级自动读取包内 UTF-8 `license.txt`（上限 64 KB）：

1. 音色模型目录：`microsoft/<voiceCode>/license.txt`
2. 语音包引擎目录：`microsoft/license.txt`
3. 语音包根目录：`license.txt`
4. 全局兜底：`SettingsStore.license()`

`PackInput` 中的 `embeddedLicenseFile` 校验候选文件的规范路径必须位于语音包目录内部、文件非空且不超过 64 KB；`VoiceDescriptor` 仅保存已校验的 `licenseFile: File?` 引用，不在内存模型中持有许可证明文字符串。存在有效包内 `license.txt` 或全局许可证时该离线音色即标为可用；合成时由 `MicrosoftEmbeddedEngine` 实时读取包内文件，缺失时再回退读取 `SettingsStore.license()`。包内许可证不写入诊断日志，也不进入应用备份。

## Alternatives considered

- **导入语音包时将包内许可证写入全局设置**：实现简单；但后续导入另一个带不同许可证的语音包会覆盖前一个包的许可证，无法支持多包异证并存。
- **在 `VoiceDescriptor` 中直接缓存许可证字符串明文**：合成时少一次小文件读取；但数据类 `toString()` 或调试输出存在意外打印凭据的风险。保留 `File` 引用并在合成线程按需读取更安全。

## Verification

- 执行 `:app:testDebugUnitTest :app:compileDebugAndroidTestKotlin`，46 套件 / 348 项单元测试全部通过（0 失败）。
- `VoicePackParserTest.embeddedLicenseFollowsPrioritySkipsBlankOrOversizedAndStaysInsidePack` 覆盖三级目录就近优先级、空白/超限文件跳过回退、以及包目录外越界路径拒绝。
- 本轮未重新打包安装手机，真机原版离线包与包内 `license.txt` 合成待下次测试包交付时按需核对。

## Consequences

微软许可证查找顺序继续由本篇维护；[1.4.0 独立引擎扩展提案](../../rejected/architecture/2026-12-16-independent-engine-adapters.md)已否决，其他离线模型不再新增适配。

[Android 安装包体积与 16 KB 提案](../../proposed/process/2026-12-16-android-apk-size-and-16kb.md)将旧模型和现有许可证的实际合成列为 SDK 升级验收项。

带独立 `license.txt` 的离线语音包导入后即可直接使用，多包不同许可证互不覆盖；无 `license.txt` 的原版离线包继续沿用全局设置中的加密许可证。代价是扫描已安装离线音色与启动离线合成时增加一次轻量本地文件检查；若用户在应用外直接替换私有目录文件而不重新导入，仍沿用重导同 ID 包刷新修订的既有约定。
