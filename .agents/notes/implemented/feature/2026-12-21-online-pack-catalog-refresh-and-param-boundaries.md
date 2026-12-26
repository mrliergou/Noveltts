# Agent Note: 在线语音包目录刷新与参数支持边界

Status: implemented

## Problem

现有（MultiTTS 时代）在线语音包清单已经过时：Edge 实时目录有 309 个音色，原 EdgeTTS（中文+英文）包 61 条中有 6 条已下线，并缺少 3 个新增英文音色（中文 14 条与实时一致，无新增）；百度在线旧包 72 条只覆盖 43 个 `per`，官方音色表 84 个 `per` 中有 68 个未被覆盖；`mstrans`、`clipchamp` 与两份微软翻译原包在 NovelTTS 中实际路由到 Edge，旧短名大量不可用。同时，原版包 `extendUI` / 引擎字段里的 style、styleDegree、role、langSkill、emotion 不是 NovelTTS 支持的参数；实时目录的 VoiceTag 与百度多情感音色的情感值也没有可调入口。需要一个可重复的刷新方式，并写清参数支持边界。

## Decision

### 1. 在线包更新统一走 online.yaml 新格式

- 在线目录刷新结果生成新格式 `online.yaml`（固定 `packId`、递增 `revision`、稳定 `code`），由 `tools/New-OnlineVoicePack.ps1` 按 `tools/online-pack.schema.json` 校验后打包；不改写原版双 YAML 包。
- 原版双 YAML 语音包的包身份由 `OriginalPackParser.packId` 对 YAML 字节哈希生成（`vp-<16位>`）；改动 YAML 会改变 `packId`，已保存的角色绑定和系统音色引用随之失配。因此原始 15 个测试包保持不变；更新包作为独立派生包放在本地 `test-fixtures/voicepacks-derived/`（被 Git 忽略，不随源码或 Release 分发），字节数与 SHA-256 记录在 `test-fixtures/manifest.json` 的 derived 条目，评估记录在 `.tmp/voicepack-update-20261221/`。
- 2026-12-21 生成包：
  - `on-edge-zh-en` r1：58 个音色（14 中文 + 44 英文），中文名沿用原包。
  - `on-edge-all` r1：实时 Edge 目录全部 309 个音色，142 个 locale。
  - `on-baidu-zh` r2：官方音色表全部 84 个 `per`，`code` 为 `bd-per-<per>`；与示例包 `on-baidu-zh` r1 的 `bd-per-0`、`bd-per-4114` 兼容，可原地更新。
- 目录核对结果（2026-12-21）：Edge 中文 14 个与旧包一致（无新增中文）；旧包没有的 3 个新英文音色为 `en-AU-WilliamMultilingualNeural`、`en-GB-HollieNeural`、`en-GB-OliverNeural`；旧包已不在实时列表的 6 个英文音色为 `en-AU-WilliamNeural`、`en-GB-LibbyNeural`、`en-GB-MaisieNeural`、`en-GB-RyanNeural`、`en-GB-SoniaNeural`、`en-GB-ThomasNeural`。百度官方 84 个音色（大模型 23、臻品 50、精品 7、基础 4），其中 6 个“超拟人多情感”音色标注了情感列表；可用性仍需按账号音库权限与试听确认。
- `mstrans` / `clipchamp` 继续由 `EngineManager` 路由到 `EdgeTtsEngine`：旧清单与实时 Edge 不一致的短名不作为可用依据，更新建议使用 `on-edge-all` 或 `on-edge-zh-en`。思必驰内置 56 条（静态清单，无公开目录可刷新）与微软 Embedded 离线包（无新增公开音色）保持原样；未接入引擎中 `huoshan` 已于 2026-12-24 由[火山翻译在线引擎接入笔记](2026-12-24-huoshan-online-engine-port.md)接入，其余旧包不更新（离线引擎方向已放弃）。

### 2. 参数支持边界（含本次核对的新参数）

- 请求级只支持 `rate`（0.25–4）、`pitch`（0.25–2）、`volume`（0–1），以及逐音色默认值与分来源语速倍率；原版双 YAML 的 `speed`、`pitch`、`volume` 被读入为默认值。
- 原版双 YAML 的 `extendUI`（style / styleDegree / role / langSkill / emotion 等）与 `engines.yaml` 的 url/header/param 模板不执行；包内有这些字段不代表有可调参数（`PackYaml` / `OriginalPackParser` 不解析风格脚本，`EdgeTtsEngine.buildSsml` 只发送 prosody 的 rate/pitch）。
- 后端差异：
  - `edgetts`：SSML `prosody` 的 rate、pitch；音量本地增益；不发送 `mstts:express-as`。实时目录的 `VoiceTag`（ContentCategories / VoicePersonalities，如 Warm、Lively、Passion）只是标签，不是可调参数。
  - `microsoft` Embedded：SSML rate、pitch；无 style/role 支持。
  - `bdotts`：`BaiduSpeech.synthesizeStream` 发送 `per`、`spd`（rate×5，0..15）、`pit`（pitch×5，0..15）、`vol=5`（音量本地处理），不发情感参数；官方 6 个多情感音色的情感值当前不可调。
  - `huoshan`：火山翻译内置匿名接口（2026-12-24 接入，见[火山翻译在线引擎接入笔记](2026-12-24-huoshan-online-engine-port.md)）；按句 300 字分段 POST JSON 增量流式交付，返回 Base64 WAV 或 MP3 统一解码重采样至 24 kHz 单声道 PCM16；rate 本地变速不变调、volume 本地处理、pitch 由服务固定。原版双 YAML 与新格式 `online.yaml` 均绑定内置连接，不执行包内模板。
  - `http_aispeech`：语速用 inverseRate（0.5–2）映射，音量固定、音调未映射。
  - `http-audio`：声明式字段只支持 `{text}`、`{providerVoiceId}`、`{rate}`、`{pitch}`、`{volume}` 占位符（GET query / POST json / POST form）；仍不支持脚本、签名、轮询、WebSocket、Base64 音频。
  - 新格式 `online.yaml`：`defaults.rate/pitch/volume`；`styles` 与 `defaults.style` 仅 `azure-speech` 支持，经 `mstts:express-as` 发送，UI 可试听、逐音色覆盖、导出；Edge、思必驰、百度不支持 styles。新格式 schema 不含 `gender`、`desc`。
  - MiMo 独立在线服务的 `speechInstruction` / style 另行维护，不属于语音包导入格式。
- 未来若需要百度情感、Edge 风格或角色等参数，必须修改对应适配器与包 schema（向 SSML 增加 `mstts:express-as` 或向百度请求增加情感参数，并扩展 `OnlinePack` 校验与 UI）；只刷新音色清单不会产生新的参数能力。

## Related decisions

- [放宽原版在线语音包入库限制与 http-audio 声明式规则](2026-12-19-relax-voicepack-import-and-http-audio-rules.md)：沿用其路由与无脚本边界，本篇补充实时目录刷新与参数边界。
- [通用在线语音包流式加速管线与协议边界](../architecture/2026-12-09-unified-online-streaming-pipeline.md)：在线音频格式、流式与解码契约不变。
- [语音包分组层级与音色可用性反馈](2026-12-15-voice-pack-grouping-and-availability.md)：刷新包新增音色沿用同样的分组/可用性呈现。
- [1.4.0 独立引擎扩展体系与现成语音包适配](../../rejected/architecture/2026-12-16-independent-engine-adapters.md)（已否决）：离线引擎方向已放弃，本次只更新在线包。
- [接入火山翻译在线引擎（huoshan）](2026-12-24-huoshan-online-engine-port.md)：补上目录刷新时仍未接入的 `huoshan`，并更新上文的未接入引擎与参数边界。

## Alternatives considered

- **直接改写原版双 YAML 包并沿用原文件名**：看起来像覆盖升级，但 `packId` 由 YAML 字节哈希决定，任何音色增删都会换新包身份，原角色绑定与系统音色引用失效，且没有 revision。改为新格式 `online.yaml` 固定 `packId`、递增 revision。
- **只在旧包追加新音色并保留下线音色**：下线短名在 Edge 实际请求会失败，制造不可用条目；改用实时目录快照生成新包，旧包原样留档。
- **顺便给 Edge/百度增加风格、情感参数**：需要改 `EdgeTtsEngine`、`BaiduSpeech`、`OnlinePack` schema 与 UI，超出本次清点与刷新语音包的范围，也未做真机/真实合成验证，不在本次落地。
- **继续更新未接入引擎的旧包（MscTTS、讯飞配音、配音呀等）**：离线引擎方向已放弃，且这些在线引擎没有 NovelTTS 适配器，不投入。

## Consequences

- 用户可在“语音包 → 导入本地 zip”导入三个派生包。`packId` 与旧原版包不同，旧包上的角色绑定需要重新选声，原包可保留；`on-baidu-zh` r2 可原地更新已导入的示例包 `on-baidu-zh` r1。
- 更新包只在本地 `test-fixtures/voicepacks-derived/`，不进入 Git/Release；每次刷新需重新拉取来源、用 `tools/New-OnlineVoicePack.ps1` 校验并把摘要写回 manifest。
- 真机替换与验证（一加 PJX110 / `1.3.1-beta.14 (33)`，2026-12-25）：已将旧原版 Edge 中英包与百度在线包替换为 `on-edge-zh-en` r1（58 音色）与 `on-baidu-zh` r2（84 音色），并与 `on-huoshan-all` r1（243 音色）、保留的思必驰原包（56 音色）共同通过 `/voices` 加载（合计 441 个语音包音色，0 报错）；`on-edge-zh-en` 默认旁白（`zh-CN-YunxiNeural`）连测 3 句、火山 WAV/MP3 与思必驰均 200 返回合法 WAV。新百度 `per` 的账号音库权限与 Edge 新增英文音色仍需按需在设备逐项试听确认。
- 参数边界保持现状：清单刷新不等于新增参数能力；要支持情感或风格必须另行改代码与 schema。
