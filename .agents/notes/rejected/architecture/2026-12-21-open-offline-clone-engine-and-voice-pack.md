# Agent Note: 开源离线克隆引擎与 NovelTTS 自有音色包（ZipVoice 试点）

Status: rejected — ZipVoice-Distill int8 试听完全不可听且有明显电子音（参考音为 SAPI 合成音、叠加 int8 量化）；同时放弃 Android 端内置克隆引擎，改为在独立目录 `voice-clone/` 提供流程由用户在 PC 自制语音包。

## Problem

离线语音包来源正在枯竭，而 NovelTTS 的自有音色供给为零：

1. MultiTTS 停更后，现成离线包大多绑定原应用的 appid 或包名。微软官方离线包需用户自备离线许可证并能直接迁移；BDeTTS 番茄畅听、MscTTS 讯飞、思必驰离线等商业 SDK 需要按装机量与发音人逐项购买，资源与授权绑定包名、SHA256，专有库与模型又不能进入公开仓库；其它来源多为闭源提取物或非商用模型，无法合法接入。
2. 没有自有音色来源，用户不能把「自己的声音或已获授权的声音」变成 NovelTTS 可用的音色。语音包稀缺直接限制了新用户首次出声与老用户迁移，也让「多角色听书」的差异化缺少内容供给。
3. 现有两种包格式都只声明既有后端的音色：原版双 YAML 对应 MultiTTS 引擎代码，`online.yaml` 对应在线服务或声明式 HTTP；它们都无法承载「参考音频 + 逐字文本」这种零样本克隆定义，也没有配套的离线克隆引擎。

需要一个技术可行、许可证可查、能在手机上离线运行、并且包体不随模型膨胀的通用引擎与自有包格式作为下一阶段目标。

## Proposal

选定 **sherpa-onnx 2.x（Apache-2.0，GPL-free，官方提供 Kotlin/Java 离线 TTS API）+ ZipVoice-Distill ONNX（代码 Apache-2.0，预训练权重 CC-BY-NC）+ Vocos 24 kHz 声码器（MIT）** 作为首个开源离线引擎试点，并定义 NovelTTS 自有离线克隆音色包格式。按「先 PC 验证链路，再手机试点，通过后列为未来正式目标」推进。

### 选型依据

| 候选 | 克隆 | 许可证（代码 / 权重） | 规模与端侧可行性 | 结论 |
| --- | --- | --- | --- | --- |
| **ZipVoice-Distill**（k2-fsa） | 零样本，1–3 秒参考音频 + 逐字文本 | Apache-2.0 / **CC-BY-NC**（Emilia 训练数据约束） | 123M 参数；sherpa-onnx 官方提供 `sherpa-onnx-zipvoice-distill-int8-zh-en-emilia`（约 186 MB int8）+ `vocos_24khz.onnx`（54 MB）；中英 | **选定为克隆试点**；非商用限制必须在产品中明示 |
| Kokoro-82M v1.1-zh | 否（固定音色风格向量） | Apache-2.0 / Apache-2.0 | 82M，端侧成熟，中英 | 保留为非克隆的固定音色备选 |
| MeloTTS zh_en | 否（固定说话人） | MIT / MIT | int8 约 60 MB，中英混读 | 保留为最轻的固定音色备选 |
| CosyVoice2 / CosyVoice2-0.5B、VoxCPM2 | 是 | Apache-2.0 / Apache-2.0 | 0.5B 级，手机 CPU 不现实 | 仅适合 PC 端生成或未来重引擎 |
| IndexTTS 1.5/2.x | 是 | 1.5 Apache-2.0；2.x 为 bilibili Model Use License | 0.8B 级 | 许可证与体积均不适合作手机内置引擎 |
| F5-TTS、XTTS-v2、Spark-TTS | 是 | CC-BY-NC / CPML / CC-BY-NC-SA | 非商用 | 排除 |
| GPT-SoVITS | 少样本克隆 | 代码 MIT，权重另核 | 1B 级、依赖重 | 排除出端侧，必要时作 PC 端对照 |
| CloneTTS（现成 App） | 是 | 仓库无源码且**无 LICENSE** | 仅 APK 与文档 | 不可复用其代码/资源，仅作参照 |

关键限制：ZipVoice 的**预训练权重是 CC-BY-NC**，只能用于非商业用途；NovelTTS 源码为 Apache-2.0 且当前完全免费、无广告、无付费功能，因此试点阶段可用，但须在文档与应用内署名并明示非商业许可，且不得把权重提交到仓库或 Release。若未来引入商业化（收费、赞助、付费服务），必须改用可商用权重或取得 k2-fsa 授权；这条写进决策底线。

### 自有离线克隆包格式草案（`noveltts-clone`）

ZIP 根目录只放一份清单与音色目录，**不含模型、不含引擎二进制、不含可执行文件**：

```text
my-voices.zip
├── pack.json                      # schemaVersion=1、revision、packId、engine="zipvoice"、
│                                  # model="zipvoice-distill-int8-zh-en-emilia"、numSteps=4
└── voices/<code>/
    ├── reference.wav              # 参考音频：建议 1–3 秒、单说话人清晰单句、无背景音
    └── meta.json                  # code、name、locale、gender、referenceText（逐字文本）、
                                   # voiceRights（self-recorded / generated / authorized）、授权说明
```

- **音色身份**沿用 `noveltts:<packId>:zipvoice:<voiceCode>`；`packId` 由作者显式填写（与 `online.yaml` 一致，最长 64 个 ASCII 字符），修订递增即更新包，已有角色绑定与声音池引用不失效。
- **包内仅存参考音频与文本**，单个音色包通常为几十到几百 KB；模型由应用按需下载或侧载，版本固定并校验 SHA-256，符合「公开仓库不分发模型与专有库」边界。
- 复用现有安装器的路径越界、大小、条目数、空间前置与覆盖升级流程；清单新增声音权利声明字段，缺省不允许导入为可用音色，仅作待确认项展示。
- 引擎未安装时音色可见但不可用，原因提示为「克隆引擎模型未安装」；不暴露给系统 TTS，与离线模型缺失的现有语义一致。

### 引擎接入路线

- **阶段 1（本机 PC，已完成初步验证）**：`pip install sherpa-onnx`，使用官方 ZipVoice-Distill 模型与 `OfflineTts` Kotlin/Python API 的等价 Python 流程，传入参考音频、参考文本与 `numSteps=4` 合成中文/英文样例 WAV，验证 24 kHz 输出、可懂度、耗时与实时率。仅用于验证链路；参考音使用模型包自带样例，不对外分发。
- **阶段 2（包生成与导入）**：用脚本把参考音频、逐字文本与许可/权利声明打包为 `noveltts-clone` ZIP；在应用侧新增该格式解析器与最小校验，仅做单测（解析、越界拒绝、缺字段/缺权利声明提示、稳定 `packId`）。
- **阶段 3（Android 试点，通过前两项后再启动）**：sherpa-onnx 的官方 Android AAR（仅 arm64-v8a）或源码构建接入，新增 `ZipVoiceEngine : EngineAdapter`：串行合成、`GenerationConfig` 传入参考音频/文本、回调里支持取消、统一重采样与输出 24 kHz PCM16 单声道、错误码映射（缺模型→`NOT_READY`、参考音频缺失→`BAD_REQUEST`、解码/推理失败→`SYNTHESIS_FAILED`、缺失授权声明禁止导入）。`EngineManager.defaultEngineAdapters` 注册，缓存修订纳入模型版本 + 参考音频/文本哈希；模型作为按需组件/下载，不进主 APK。包格式解析与引擎状态分离，引擎模型未下载时不影响其它包。
- **阶段 4（决定是否列入 1.4.0 目标）**：以 PC 端听感/耗时与 Android 端 RTF、首音、内存、连续长听、锁屏稳定性作为 go/no-go 依据；通过后写入路线图并把「自有离线克隆音色包」列为后续正式目标。

### 初步验证（2026-12-21，PC）

- **环境**：Windows，Python 3.11，`sherpa-onnx==2.0.4`（PyPI），CPU 12 线程、`num_threads=4`，未用 GPU。
- **模型**：`zuimengqm/zipvoice-distill-zh-en-emilia` 的 `zv-int8.zip`（186,115,221 B，SHA-256 `fc24e202c2d2cda84dcb86d307ebf88853a86a2560c0a38e7b486de1aac5558a`），平铺含 `decoder.onnx`（124,657,100 B）、`encoder.onnx`（5,570,211 B）、`tokens.txt`（2,570 B）、`lexicon.txt`（1,727,147 B）、`vocos_24khz.onnx`（54,157,409 B），无 `espeak-ng-data`，与 sherpa-onnx 2.x 词典前端一致。上游模型卡确认代码 Apache-2.0、权重 CC-BY-NC。
- **参考音频**：Windows SAPI `Microsoft Huihui Desktop` 合成的 22,050 Hz 单声道 16-bit WAV（3.96 s），逐字文本「夜色渐深，窗边还亮着一盏灯。」；标记为 `generated`，仅本机功能验证，不进入公开产物。
- **合成结果**：模型加载 2.12 s；12 字文本两次输出 2.45 s / 2.40 s，耗时 1.54 s / 1.70 s，RTF 0.63 / 0.71；28 字文本输出 6.13 s / 5.74 s，耗时 4.22 s / 4.38 s，RTF 0.69 / 0.76；均为 24,000 Hz 单声道 16-bit PCM，非静音（RMS 0.06–0.10），主观可懂度尚未人工听测。
- **样包**：按本提案结构生成 `clone-poc-huihui.zip`（106,641 B，含 `pack.json`、`voices/huihui-01/meta.json`、`voices/huihui-01/reference.wav`），结构校验脚本通过；缺失 `voiceRights` 与混入 `.onnx` 的反例均被拒绝。
- **试听结论（2026-12-21）**：用户试听判定音色完全不可听，存在明显电子音，本路线停止，不再推进 Android 端 `ZipVoiceEngine` 与 `noveltts-clone` 包格式。参考音由 Windows SAPI 合成（本身机械音）且使用 int8 量化模型，不能区分两者各自影响，但不再在此路线继续试错。
- **结果边界**：上述数据只证明 sherpa-onnx ZipVoice 链路可运行、24 kHz 输出非静音，不代表音质可用；样包结构仅作冻结留档。后续克隆工作统一收拢到仓库根目录的 `voice-clone/`，方向改为提供流程与工具让用户在 PC 自行制作语音包，不再在 Android 端内置克隆引擎。

### Existing decisions

- 部分重叠并承接：[1.4.0 独立引擎扩展体系与现成语音包适配](../../rejected/architecture/2026-12-16-independent-engine-adapters.md)（已否决）。该篇曾确立新增离线引擎的适配边界与按需组件方向；本篇是其中一个具体开源引擎与自有包格式的试点；两条路线均已放弃。
- 部分重叠：[放宽原版在线语音包入库限制与 http-audio 声明式规则](../../implemented/feature/2026-12-19-relax-voicepack-import-and-http-audio-rules.md)。该篇解决现成在线包的入库瓶颈；本篇解决没有现成包可用时的自有离线供给。
- 沿用约束：[开源构建与文档瘦身](../../implemented/process/2026-12-08-open-source-build-and-doc-slimming.md)的「公开仓库不提交专有原生库、模型与许可证」与[离线许可证](../../implemented/feature/2026-12-06-pack-embedded-license.md)的授权读取边界。音色权利声明与逐字文本校验属于本格式新增约束。

## Alternatives considered

### 方案 A：直接桥接 CloneTTS 等现成闭源 App 的 HTTP 服务

最强理由：零引擎开发，CloneTTS 已提供本地 `/api/tts` 与 OpenAI 兼容 `/v1/audio/speech`，PC 端还有 IndexTTS/CosyVoice 服务端，能用 `http-audio` 迅速体验克隆音色。

未采纳为主方案的原因：CloneTTS 仓库无源码、无 LICENSE，无法复用其代码或打包；依赖外部 App 常驻与自建服务违反「应用自己发声、独立于其它 TTS 应用」的定位；无法控制版本、取消与三入口一致性。仅作为用户自行配置的过渡手段保留说明，不入主产品。

### 方案 B：只做非克隆的开源固定音色包（Kokoro / MeloTTS）

最强理由：许可证最干净（Apache-2.0 / MIT），体积小、端侧成熟、无需处理 CC-BY-NC 与声音授权。

未采纳的原因：无法满足「用自己的或已授权的声音生成音色包」这一核心诉求；固定音色的数量与个性化上限低，仍然解决不了用户从 MultiTTS 迁移时「我的音色没了」的痛点。保留为对照与退路。

### 方案 C：接入商业离线克隆/通用引擎（讯飞、百度 BDeTTS、思必驰）

最强理由：音色成熟、中文效果好、有官方文档与售后。

未采纳的原因：按装机量与发音人收费、APIKey/授权绑定包名与签名，个人开源项目无法承担；现有 MultiTTS 包内资源不能跨应用复用；商业条款通常不允许多机型免费分发。

### 方案 D：选 CosyVoice2/VoxCPM2 等可商用大模型做离线克隆引擎

最强理由：权重可商用，中文效果更强，有较活跃社区。

未采纳的原因：0.5B 级模型对手机 CPU 实时率过低、内存与包体过大，与 1.4.0 的体积目标冲突；可作为 PC 端生成工具的备选，不进入手机端试点。

## Acceptance criteria

1. **PC 链路**：按固定版本（sherpa-onnx 2.0.4、ZipVoice-Distill int8、vocos_24khz）在干净环境中产出 24 kHz 可听 WAV，记录命令、耗时、RTF 与音质主观结论；任一外网依赖不可达时记录缺口而不跳过。
2. **包格式可验证**：样包 ZIP 符合本提案结构，校验脚本与解析器单测覆盖：正确音色列表、稳定 `packId`、缺 `reference.wav`/`referenceText`/权利声明的可读错误、路径越界与超限拒绝、模型/二进制文件被拒绝。
3. **隔离与不破坏**：不改变原版双 YAML 与 `online.yaml` 的解析结果；不自动把旧 `multitts:` 引用转为新 ID；引擎未下载时包仍可导入但音色不可用并说明原因；不出现在系统 TTS 可用列表中。
4. **手机门槛（阶段 3 前必须满足）**：在小米 M2102J2SC 与一加 PJX110 实测单句合成 RTF、首音延迟、内存峰值与连续 30 分钟稳定性；RTF > 1、频繁 OOM 或被杀则不得合入主包，改为 PC 工具或独立扩展 APK。
5. **合规**：包内及界面展示 CC-BY-NC 与声音授权声明；仓库、Release 与测试产物不分发模型权重和未授权参考音频。

## Risks

- **许可证**：ZipVoice 权重 CC-BY-NC 限制商业化；若未来接受赞助或推出付费功能，需替换为可商用引擎或取得授权，当前功能不能宣传为「可商用」。
- **性能**：手机 CPU 上 186 MB int8 模型的 RTF 可能接近或大于 1，且骁龙 870 / 8+ Gen 1 无 NPU 路径；若真机不达标，只能降级为「PC 生成参考、手机仅播放」，或转向 MeloTTS/Kokoro 固定音色。
- **体积与下载**：sherpa-onnx AAR、模型与词典/espeak 资源可能达数百 MB，需要按需下载、可校验、可删除与失败续传设计；不得拖垮主 APK。
- **效果与可控性**：逐字文本不一致会明显劣化；多音字依赖拼音/词典且不如商业引擎可控；长句需要沿用现有分段规则并做试听验证。
- **声音伦理与法律**：克隆必须取得声源本人同意；需在导入与分享时保留权利声明、禁止内置名人示例，并提供删除与撤回说明。
- **上游变动**：模型下载地址、sherpa-onnx API 与导出文件可能变化，需固定版本与 SHA-256；Linux/Windows/Android 三端构建产物可能不同。
