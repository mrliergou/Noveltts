# Agent Note: 轻量 VITS 本地模型语音包与 PC 端用户自制流程

Status: rejected — 用户评估耗时后决定放弃：自有音色微调首次需 GPU 与约 1.5–4 小时（环境+训练），后续每音色约 0.5–2 小时，且旧训练工具链兼容 RTX 5060 有额外成本；不再推进 PC 微调自制语音包，`voice-clone/` 仅留档。

## Problem

ZipVoice 零样本克隆方案已被否决：试听判定完全不可听且有明显电子音，模型 180 MB 以上、手机端无法承担推理（见[被否的 ZipVoice 试点](2026-12-21-open-offline-clone-engine-and-voice-pack.md)）。商业离线引擎按装机量与发音人授权且绑定包名，不能成为个人用户自有音色的来源。

用户仍然需要「用自己的声音」：

1. MultiTTS 停更后没有现成离线包可用，用户只有自己的录音，不知道如何变成 NovelTTS 可用音色。
2. 手机端训练/克隆不现实（需要 GPU、耗时长、包体和内存失控）。合理拆分是**重活在 PC、手机只跑轻量推理模型**。
3. 现有包格式（原版双 YAML、`online.yaml`）都无法承载「用户自己训练导出的模型文件」，也没有配套的制作、校验与导入流程。
4. 中文轻量模型并非越轻越好：44.1 kHz 模型过慢、8 kHz 模型音质像电话、部分社区权重许可证不明，需要先定清楚选型口径与验收门槛。

## Proposal

采用 **「PC 端制作、手机端轻量 VITS 推理」**：用户在自己电脑上用开源工具微调/导出**单说话人 VITS ONNX 模型**，打包为 NovelTTS 自有音色包导入；应用端只新增一个轻量 VITS 推理引擎，不内置克隆或训练。

### 引擎与模型口径

- **推理引擎**：`sherpa-onnx` 2.x 的 `OfflineTtsVitsModelConfig`（Apache-2.0、GPL-free，官方有 Kotlin/Java Android API），加载 VITS `model.onnx`（或 int8）+ `tokens.txt` + `lexicon.txt` + 可选中文规则 FST（`date/number/phone/new_heteronym`），按 `sid=0` 单说话人合成；输出采样率由模型决定（目标 22,050/24,000 Hz，16,000 Hz 仅在性能/许可都合适时退让），由 NovelTTS 重采样到 24 kHz 单声道 PCM16。
- **主选模型来源**：用 [VITS-fast-fine-tuning](https://github.com/Plachtaa/VITS-fast-fine-tuning)（代码 Apache-2.0）在 PC/Colab 上微调单说话人 VITS；它支持 10+ 条短音频或 ≥3 分钟长音频，20 分钟至 2 小时完成，产出 `G_latest.pth` + `finetune_speaker.json`；再按 sherpa-onnx 社区导出脚本（issue #518 指引的 `generate-lexicon-*-models.py` + `export-onnx-*-models.py`）转出 `model.onnx`、`lexicon.txt`、`tokens.txt`。公开仓库与 APK 只提供脚本/文档，不携带底模、训练产物和用户模型。
- **明确排除**：
  - MeloTTS zh_en（MIT）：44.1 kHz，本机 int8 桌面 RTF 1.46–1.72，手机必然更慢，不能作为主方案。
  - AISHELL3 VITS（Apache-2.0，8 kHz）：RTF 0.50–0.82，速度尚可但 8 kHz 音质像电话，只能当速度基线与不要求音质的兜底。
  - Piper 系（rhasspy/OHF）：训练与运行时代码为 GPL-3.0 且依赖 espeak-ng（GPL-3.0），不能进入 Apache-2.0 的 NovelTTS APK；其 `zh_CN-huayan-medium` 数据集许可还是 Unknown，因此仅作外部参考。
  - 社区 `vits-zh-hf-*` 等权重：如 fanchen-C 没有明确 LICENSE，只用于测速代理，不作为内置或推荐分发的模型。
- **分级路线**：
  1. **推荐主线**：VITS-fast-fine-tuning 微调 → sherpa-onnx 导出 → `noveltts-vits` 包。面向普通用户，提供脚本与图文流程。
  2. **进阶路线**：用 icefall/自建 VITS 配方从零训练（Apache-2.0 代码、自有数据、许可最清晰），脚本同一套导出与打包。
  3. **固定音色补充**：后续可内置 Apache/MIT 的固定开源模型（如 MeloTTS/Kokoro 或 AISHELL3）作为「没有自己声音」时的默认离线音色，不与用户自制流程混为一谈。

### `noveltts-vits` 音色包格式（草案）

ZIP 根目录：

```text
my-voice.zip
├── pack.json                 # schemaVersion=1、packId、revision、name、engine="vits"
└── voices/<code>/
    ├── meta.json             # code、name、locale、gender、sampleRate、voiceRights、baseModelLicense
    ├── model.onnx 或 model.int8.onnx
    ├── tokens.txt
    ├── lexicon.txt           # 可选；中文词表
    └── *.fst                 # 可选；date/number/phone/new_heteronym 规则
```

- 音色 ID：`noveltts:<packId>:vits:<voiceCode>`；`packId` 由作者显式填写（同 `online.yaml` 规则，64 字符内），`revision` 递增即可更新包，既有角色绑定不失效。
- 单音色模型上限 200 MB、单包 ≤ 300 MB；只允许 `.onnx`/`.txt`/`.json`/`.fst`，**禁止 `.so`、可执行文件、脚本与越界路径**；导入时校验文件哈希与必需文件齐全。
- `voiceRights` 必填（`self-recorded` / `authorized` / `generated`），`baseModelLicense` 记录底模与训练工具名称/许可；缺字段拒绝导入为可用音色。启用或导入时明示「仅使用本人或已获授权声音」。
- **与原方案的区别**：模型权重随包提供（用户自己导出），不再由应用下载；仅当包内模型存在且引擎就绪时音色可用，否则显示「VITS 引擎未就绪/模型缺失/模型损坏」，不暴露给系统 TTS。
- **Android 接入（真机门槛通过后再做）**：新增 `VitsEngine : EngineAdapter`（注册到 `EngineManager`）与 `VoicePackFormat.VITS` 解析器；缓存修订纳入引擎版本 + 模型文件哈希 + lexicon/规则哈希；sherpa-onnx AAR 作为可选组件/按需模块，避免主 APK 无谓变大。

### PC 端流程（全部放在 `voice-clone/`）

1. **准备数据**：单人、安静环境、16-bit 单声道 ≥22.05 kHz（建议 44.1 kHz 录制）、每句 2–10 秒；至少 10+ 短句，推荐 30–60 分钟有效语句；逐字文本无错字，校验静音/削波/重复/时长。
2. **微调**：按 VITS-fast-fine-tuning 文档放入 `custom_character_voice`/长音频，或在 Colab 运行；本机有 RTX 5060 8 GB，可先做小数据试跑；训完下载 `G_latest.pth` 与 `finetune_speaker.json`。
3. **导出**：运行 sherpa-onnx 社区导出脚本（VITS-fast-fine-tuning issue #518 路径）生成 `model.onnx`、`lexicon.txt`、`tokens.txt`（若有 FST 一并带）；用 sherpa-onnx Python 离线试听并记录 RTF/采样率。
4. **打包**：`voice-clone/` 内脚本生成 `pack.json` 与 `meta.json`，校验字段、文件大小、路径、权利声明，输出 ZIP 与 SHA-256。
5. **导入验证**：Android 端实现解析器/VitsEngine 后，导入 → 试听 → 加入声音池 → 绑定人物 → 三入口朗读；未实现前先在 PC 用同一份导出文件跑 sherpa-onnx 验证。

### 初步实测（2026-12-21，PC 本机）

环境：Windows，Python 3.11，`sherpa-onnx==2.0.4`，CPU 12 线程、`num_threads=4`；未用 GPU（本机 RTX 5060 8 GB 留给后续训练）。

| 模型 | 许可 | 大小 | 采样率/说话人 | 实测 RTF（4 线程） | 判断 |
| --- | --- | --- | --- | --- | --- |
| MeloTTS zh_en int8 | MIT | 53.5 MB | 44.1 kHz / 1 | 1.46–1.72 | 太慢，仅作流程基线 |
| AISHELL3 int8（`vits-zh-aishell3`） | Apache-2.0 | 39.9 MB | 8 kHz / 174 | 0.50–0.82（8 线程更慢 0.59–0.94） | 速度尚可、音质像电话 |
| fanchen-C fp32（`vits-zh-hf-fanchen-C`） | 未声明（仅测速代理） | 121.3 MB | 16 kHz / 187 | 0.22–0.28 | 证明 VITS-fast-fine-tuning 架构可做快；模型不可分发 |
| Piper zh_CN-huayan-medium | 数据集 Unknown | 63.2 MB | 22.05 kHz / 1 | 未测（依赖 espeak/GPL，排除） | 不采用 |

- 以上输出均为非静音 PCM（RMS 0.026–0.040），**尚未人工试听**（MeloTTS 除外也未听）。桌面 RTF 0.2–0.3 的 16 kHz VITS 说明架构路线成立，但手机端会再慢 2–4 倍，必须真机实测，目标手机 RTF ≤0.6 且首音可接受。
- 尚未完成：VITS-fast-fine-tuning 的真实微调（需要一份可合法使用的人声样本）、导出脚本跑通、pack 脚本与 Android `VitsEngine`。

### Existing decisions

- 取代已否决路线：[ZipVoice 零样本克隆被否](2026-12-21-open-offline-clone-engine-and-voice-pack.md)。
- 承接并具体化：[1.4.0 独立引擎扩展体系与现成语音包适配](../../rejected/architecture/2026-12-16-independent-engine-adapters.md)（已否决）。VITS 曾是其中一个新离线引擎；模型由用户自制包提供。
- 沿用边界：[开源构建与文档瘦身](../../implemented/process/2026-12-08-open-source-build-and-doc-slimming.md)（仓库不分发模型、专有库与个人数据）、[放宽原版在线语音包入库限制](../../implemented/feature/2026-12-19-relax-voicepack-import-and-http-audio-rules.md)（现有格式与导入校验不回归）。

## Alternatives considered

- **Android 端直接跑零样本克隆（ZipVoice / CosyVoice）**：ZipVoice 实测不可听且重；CosyVoice 0.5B 级手机不可行，放弃。
- **只支持固定开源音色（Kokoro / MeloTTS / AISHELL3）**：许可清楚、实现简单，但用户不能拥有自己的声音；仅作为默认补充音色。
- **Piper 训练 + Piper 运行**：训练门槛低、端侧最快，但 GPL-3.0 运行时会传染整个 APK，且中文需 espeak-ng；不符合当前 Apache-2.0 发布方向，放弃。
- **商业离线 SDK（讯飞 / 百度 BDeTTS / 思必驰）**：按装机量与发音人收费、绑定包名，无法成为个人用户自有音色；只作可选购买路径。
- **PC 端大模型（GPT-SoVITS / Bert-VITS2 / CosyVoice）直接出包**：质量好但模型体积与依赖不适合手机离线推理；仅在 PC 端做试听/生成参考，不进入包格式。
- **MeloTTS 微调**：许可友好且训练方便，但 44.1 kHz int8 已慢于实时，手机更不可行；除非后续有更轻的导出/蒸馏方案，否则只留作对照。

## Acceptance criteria

1. **许可与工具链**：主选工具与底模都有清晰、允许用户自制与使用的许可证；仓库和 Release 只含脚本/文档，不含权重、个人音频、checkpoint 与示例名人声音。
2. **PC 端闭环**：在干净环境按 `voice-clone/` 文档用一份合法人声样本完成 微调 → 导出 → sherpa-onnx 试听 → 打包校验；人工试听无明显电子音/明显失真，且 5 个固定测试句与真人听感对照通过。
3. **性能门槛**：导出模型样本率 ≥16 kHz（目标 22.05/24 kHz）；PC 4 线程 RTF ≤0.4；小米 M2102J2SC 与一加 PJX110 真机（Android 端实现后）RTF ≤0.6、首音与 30 分钟连续播放可接受。
4. **应用端最小闭环**：`noveltts-vits` 解析/校验单测与 `VitsEngine` 三入口 24 kHz PCM 输出；取消无迟到音频；异常（缺模型、缺 tokens、越界路径、非法权利声明、超限、含 `.so`）给出可读错误且不暴露不可用音色。
5. **流程归置**：所有克隆/训练/打包资产只放 `voice-clone/`，大文件在 `voice-clone/work/`（被忽略），不向其它目录新增文件。

## Risks

- **用户门槛**：录音、切分、转写、旧版训练环境（Python 3.8 / CUDA 兼容）与 GPU 时间（本机 RTX 5060 8 GB 只适合小批量试跑）；普通用户可能卡在环境安装，需要一键脚本、Colab 或本地 WebUI。
- **许可**：VITS-fast-fine-tuning 代码 Apache-2.0，但它依赖的底模/社区 checkpoint 与训练数据许可不清晰；只有用户自录、自训且不回传的模型可自由使用；官方若分发示例包必须使用自有或已授权数据，否则不能附带权重。
- **性能与音质**：16 kHz VITS 在桌面快，但手机端可能仍接近实时；int8 可能带来明显音质下降；中文多音字依赖 lexicon/FST，需持续补词。
- **体积与存储**：单模型 40–170 MB、多角色包会叠加；Android 端需明确导入上限、缓存与删除策略；sherpa-onnx AAR 需要评估体积与可选组件方案。
- **格式与版本漂移**：sherpa-onnx 模型输入/配置、导出脚本与训练工具版本变更可能导致不兼容；固定版本与哈希，错误提示可读，不崩溃。
