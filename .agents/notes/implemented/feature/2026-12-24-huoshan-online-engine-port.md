# Agent Note: 接入火山翻译在线语音引擎（huoshan）

Status: implemented

## Problem

NovelTTS 已可直接导入 MultiTTS 原版双 YAML 在线语音包，但原版「火山翻译」包对应的引擎代码 `huoshan`（243 个音色）未在应用内注册，导入后被判为不支持、无法参与合成。需要在不恢复已放弃的离线引擎方向、不执行包内脚本或 URL 模板、且不嵌入第三方私有加解密密钥或伪造 `X-Forwarded-For` 绕过限流的前提下，为 `huoshan` 提供稳定、低风控暴露的独立在线协议适配。

## Decision

- 独立实现 [HuoshanSpeech](../../../../app/src/main/java/app/noveltts/engine/online/HuoshanSpeech.kt) 与 [OnlineEngineAdapter](../../../../app/src/main/java/app/noveltts/engine/online/OnlineEngineAdapter.kt) 的 `huoshan` 分支，不依赖外部应用运行，也不执行包内 `engines.yaml` 的 URL 或模板字段。
- **协议与自洽浏览器扩展请求头**：`POST https://translate.volcengine.com/crx/tts/v1/`，`Content-Type: application/json; charset=utf-8`，请求体为 `{"speaker": <原版音色 code>, "language": <locale 的 language 子标签，缺省 en>, "text": <正文>}`，无需账号、Key 或 Cookie。与 [EdgeTtsEngine](../../../../app/src/main/java/app/noveltts/engine/edge/EdgeTtsEngine.kt) 一致，发送与该扩展端点匹配的 `Origin: chrome-extension://klgfhbiooeogdfodpopgppeadghjjemk`、标准跨域 `Sec-Fetch-Site: cross-site` / `Sec-Fetch-Mode: cors` / `Sec-Fetch-Dest: empty`、`Accept-Language` 及跟随 [EdgeGec.CHROMIUM_MAJOR_VERSION](../../../../app/src/main/java/app/noveltts/engine/edge/EdgeGec.kt) 同步更新的 Chrome `User-Agent`，避免在 `/crx/tts/v1/` 上游日志中直接暴露自定义客户端名称或长期停留在过期浏览器版本号。
- **按句 300 字自动分段 + 真正增量流式交付**：主机侧实测发现该端点在 ~1,008 字时单次 Base64 WAV 响应达 ~16.3 MiB（撞破 `AudioBudget.COMPRESSED` 16 MiB 上限），在 ~2,016 字时返回 `base_resp.status_code = 400` 拒单。`HuoshanSpeech.chunks(text, maxChars = 300)` 优先在句末标点（`。！？；.!?;…\n`）切分且绝不拆断代理对；`OnlineEngineAdapter` 为整段文本只开启一个 `openStreamSink(localRate = request.rate)`，按顺序合成各分段并在第 1 段返回后即刻送入 growing-spool 起播，同时多段共享同一条 `PcmSpeedProcessor.Stream` 与 `onlineClient` 连接池，消除长文崩单与段间停顿。
- **双格式音频解码（WAV + MP3）与细化错误映射**：2026-12-24 多音色实测确认，243 个音色中 224 个 `tts.other.BV*_streaming` 返回 `RIFF/WAVE`（24 kHz 单声道 PCM16），另外 19 个传统音色（如 `zh_male_zhubo`、`zh_female_story`、`jp_male_satoshi` 等）返回 `ID3` 头 MP3。`HuoshanSpeech.decodeAudio` 按魔数自动识别 `WAV`（`RIFF....WAVE`）与 `MP3`（`ID3` 头或合法 MPEG Layer III 帧头），分别经 `OnlineWav.Stream` 与 `mp3DecoderFactory`（平台 `MediaCodec` + 增量重采样）输出至同一 `openStreamSink`。响应 `base_resp.status_code` 将 `400` 映射为 `SynthesisError.BAD_REQUEST`、`429` 映射为 `429`（接入外层限流退避与备用音色切换），其余非零状态映射为 `SYNTHESIS_FAILED`。单段 HTTP JSON 受 `AudioBudget.COMPRESSED`（16 MiB）约束，整段累计输出 PCM 受 `AudioBudget.NORMALIZED_PCM`（16 MiB）约束。
- **注册与配置边界**：内置连接固定为 `OnlinePack.huoshan = OnlineConnection("https://translate.volcengine.com", "none", "/crx/tts/v1/", "POST", format = "wav")`；在 `OriginalPackParser.connectionForEngine`、`SupportedOriginalEngines.ONLINE`、`EngineManager.defaultEngineAdapters`、`OnlinePack.parse`、`SpeakerDirectory.export`（不序列化内置连接）、`VoiceCosts`（标为「免填写 Key」）与 `tools/online-pack.schema.json` 同步接入。
- **参数边界**：服务端不接受语速、音调或音量字段；语速由本地变速不变调处理，音量由本地增益处理，音调由服务固定。
- 同步更新 [语音包格式](../../../../docs/VOICE_PACK_FORMAT.md)、[README](../../../../README.md) 以及 [在线语音包目录刷新与参数支持边界](2026-12-21-online-pack-catalog-refresh-and-param-boundaries.md)、[放宽原版在线语音包入库限制](2026-12-19-relax-voicepack-import-and-http-audio-rules.md)。

## Related decisions

- [接入讯飞配音网页在线引擎（xfpeiyin）](../../rejected/feature/2026-12-24-xfpeiyin-online-engine-port.md)（已否决）：同轮评估中，`xfpeiyin` 因依赖商业客户端硬编码 AES 密钥与伪造随机 `X-Forwarded-For` 绕过限流而被彻底否决；`huoshan` 仅携带与 `/crx/tts/v1/` 一致的浏览器扩展标准头，不涉及私有加解密或 IP 伪造，与现有 `edgetts` 合规水位一致。
- [在线语音包目录刷新与参数支持边界](2026-12-21-online-pack-catalog-refresh-and-param-boundaries.md)：本篇补齐该清单中此前未接入的 `huoshan`，并同步双格式返回、300 字分段与参数边界。
- [放宽原版在线语音包入库限制与 http-audio 声明式规则](2026-12-19-relax-voicepack-import-and-http-audio-rules.md)：沿用内置安全连接与不执行包内模板的安全边界。
- [通用在线语音包流式加速管线与协议边界](../architecture/2026-12-09-unified-online-streaming-pipeline.md)：复用统一 24 kHz PCM、解码、预算与 growing-spool 增量交付契约。
- [1.4.0 独立引擎扩展体系与现成语音包适配](../../rejected/architecture/2026-12-16-independent-engine-adapters.md)（已否决）：本篇只做在线协议适配，不恢复离线引擎方向。

## Alternatives considered

- **发送自定义 `User-Agent: NovelTTS` 且省略扩展 `Origin`**：最强理由是请求头最简洁、不模拟扩展形态。未采纳原因是 `/crx/tts/v1/` 本身是浏览器扩展端点，裸传应用名会在上游访问日志里显眼暴露非浏览器来源，增加后续被针对性拦禁的风险；复用 `EdgeGec.CHROMIUM_MAJOR_VERSION` 维护自洽 Chrome 扩展头，在安全性与维护成本间取得平衡，且不越过私钥/伪造 IP 红线。
- **整段文本单次 POST、不切分**：最强理由是短句仅需一次 HTTP 往返、实现最简单。未采纳原因是实测 1,008 字 WAV 响应已达 ~16.3 MiB 直接逼近 16 MiB 预算上限，2,016 字直接返回 `status_code=400` 拒单，且长段落首音需干等全部音频生成完毕；按句 300 字切分并复用单条 `openStreamSink` 既根治长文崩单，又实现第 1 句返回即起播。
- **仅支持 WAV、拒绝非 `tts.other.*` 音色**：最强理由是不必触碰 `MediaCodec` MP3 分支。未采纳原因是原版包内 19 个传统音色实测稳定返回 ID3v2 MP3，仅校验 `"RIFF"` 会导致这些音色全部报 `UNSUPPORTED_AUDIO`；复用适配器现有 `mp3DecoderFactory` 可零新增依赖覆盖全部 243 个音色。
- **用 `http-audio` 声明式接口接入**：最强理由是零新增引擎代码。未采纳原因是服务响应为 JSON 包裹的 Base64 音频（且混返 WAV/MP3）并需按句分段，`http-audio` 仅消费原始 WAV/MP3 流，无法表达。

## Verification

- **主机侧接口实测（2026-12-24）**：使用完整扩展请求头（`Origin` + `Chrome/143` UA + `Sec-Fetch-*`）对全部 243 个音色实测 `POST https://translate.volcengine.com/crx/tts/v1/`：
  - 243/243 全部可合成（224 个 `tts.other.BV*_streaming` 返回 24 kHz 单声道 PCM16 WAV，19 个传统音色返回 `ID3` 头 MP3）；其中 `tts.other.BV019_streaming` 服务端要求 `language=en`（传 `zh` 返回 `status_code=400`），已在新格式派生包 `on-huoshan-all` r1 中修正为 `en-US`；
  - 边界实测：1,008 字 WAV 返回 16.30 MB JSON（逼近 16 MiB 上限），2,016 字返回 HTTP 200 + `status_code=400`，确认 300 字分段必要。
- **JVM 回归**：运行 `:app:testDebugUnitTest`，覆盖 [HuoshanSpeechTest](../../../../app/src/test/java/app/noveltts/engine/online/HuoshanSpeechTest.kt)（扩展头与 `EdgeGec.CHROMIUM_MAJOR_VERSION` 联动、300 字句末切分与代理对保护、WAV/ID3-MP3/裸帧 MP3 解码、400/429/1001 错误映射）、[OnlineHttpsTest](../../../../app/src/test/java/app/noveltts/engine/online/OnlineHttpsTest.kt)（TLS 下 WAV、MP3、长文本两段增量流式提前起播及畸形 JSON 报错）与 [OnlinePackTest](../../../../app/src/test/java/app/noveltts/engine/online/OnlinePackTest.kt)（新格式导出与原版 243 音色包解析）。
- **真机实测（一加 PJX110 / Android 17 / `1.3.1-beta.13 (32)` & `beta.14 (33)`，2026-12-24–25）**：安装 `on-huoshan-all` r1（243 音色）后完成 8 笔应用内试听与 18 笔真实 HTTP 转发连续听书（`女中年-芙蕾雅 · huoshan`），0 报错、0 警告，25/25 正常完成（1 笔试听切音色取消），耗时 P50 `3,189 ms`（min `646 ms` / max `9,031 ms`）；2026-12-25 在 `beta.14 (33)` 补测 WAV 音色 `tts.other.BV003_streaming`（`200` / `170,204 B` WAV / `2,188 ms`）与传统 MP3 音色 `zh_female_qingxin`（`200` / `162,476 B` WAV / `1,384 ms`，真机 `MediaCodec` 流式解码闭环通过）；完整记录见[beta.12–13 真机长测复盘与高耗电分项审计](../testing/2026-12-25-beta13-soak-and-battery-power-audit.md)。超 300 字长段分段续播待日常听书继续观察。

## Consequences

- **收益**：原版「火山翻译」双 YAML 语音包导入即可注册全部 243 个音色（224 个 WAV + 19 个 MP3），`OnlinePack.parse` 同步支持 `provider: huoshan` 新格式包；扩展请求头随 `EdgeGec.CHROMIUM_MAJOR_VERSION` 联动更新；300 字分段流式交付消除长文本 16 MiB 溢出与 `status_code=400` 拒单并提前首音。
- **代价与限制**：
  - 该端点为第三方匿名网页接口而非官方开放平台 API，上游随时可能变更协议、限流或下线；若后续上游开始强制要求登录态、私有加密签名或绕过限流手段，需直接降级或下线而非越过合规红线；
  - 仅支持语速（本地变速不变调）与音量（本地增益），音调由服务固定；
  - 超过 300 字的段落会被拆分为多次串行 POST 请求，略增上游请求次数，但在 300 字上限下既保住首音速度又避免触发单次响应体量与服务端字数限制。
