# Agent Note: 通用在线语音包流式加速管线与协议边界

Status: implemented

## Problem

在完成 MiMo SSE 增量交付与 Edge WebSocket 连接复用加流式 MP3 解码后，两者的实机起播延迟均已明显收敛，但项目内其余在线语音包与后续新增的在线语音包仍未享受同等首音管线：

1. **除官方 MiMo 与 Edge 外的在线后端仍走整段等待**：`OnlineEngineAdapter` 对思必驰（`http_aispeech`）、Azure Speech（`azure-speech`）、通用 HTTPS（`http-audio`）与百度短文本（`bdotts`）仍须等整个 HTTP 响应体下载完毕（MP3 还要落盘临时文件）、整段解码、整段本地变速，再由 `MultiSegmentSynthesizer` 整段 spool 完成后才交付首块 PCM；百度长文本多 chunk 甚至要等全部子请求拼完才出声。
2. **流式能力与网络阶段诊断分散硬编码**：`MultiSegmentSynthesizer` 仅按 `MimoSpeech.supportsStreaming(voice.connection) || voice.engineCode == EdgeTtsEngine.CODE` 判断是否启用增量 spool；OkHttp 的 DNS/Connect/TLS 阶段计时（原 `MimoNetworkTiming`）只挂在 `mimo-key` 分支，其他在线语音包出现慢起播或卡顿时缺少统一可观测性。
3. **原版多引擎在线语音包与声明式协议的边界需要明确**：现存原版 MultiTTS 在线包混合了「已核对 HTTPS 接口包」「仅声明音色、协议硬编码在旧客户端内的 `type: inner` 私有包」和「含 JS 模板表达式的 `type: http` 包」，需明确哪些由通用流式管线自动加速，以及哪些因安全或协议边界明确不纳入通用规则。

## Decision

已按用户确认的范围落地**第一阶段：通用在线流式加速与诊断管线**（保持现有 `online.yaml` schema 1 不变；无脚本声明扩展留作按需后续立项），使所有返回标准音频流的现有与未来在线语音包自动获得与 Edge / MiMo 同级的首音与诊断能力：

### 1. 按音频格式统一的流式解码与连续重采样

- **流式 WAV（[OnlineWav.kt](../../../../app/src/main/java/app/noveltts/engine/online/OnlineWav.kt) `OnlineWav.Stream`）**：增量解析 RIFF/`fmt `/`data` 头，兼容 `LIST`/`fact` 等扩展块与流式未知长度（`0` / `0xFFFFFFFF`），保留 24 kHz 单声道快路径（直走 `PcmAudio.applyGain`）；对 16 kHz / 44.1 kHz 等非 24 kHz 或双声道流，采用与 `PcmAudio.resampleTo24kPcm16` 一致的精确有理数相位跨块连续线性重采样（分块与整段输出逐比特一致，零边界爆音），并持续校验 `AudioBudget.RAW_PCM` / `AudioBudget.NORMALIZED_PCM`。直接覆盖 `azure-speech`、`http-audio(format=wav)` 与 `bdotts`。
- **流式 MP3（[OnlineEngineAdapter.kt](../../../../app/src/main/java/app/noveltts/engine/online/OnlineEngineAdapter.kt) `streamMp3Response`）**：移除 `online-audio-*.mp3` 临时文件落盘，从 `ResponseBody.byteStream()` 按 8 KiB 分块直接送入 `Mp3PcmDecoder.Stream`（经可注入 `OnlineMp3Decoder` 适配便于 JVM 回归）；保留 `AudioBudget.COMPRESSED` 上限、网络读取中断映射 `NETWORK_FAILED`、以及坏流或 0 帧输出映射 `UNSUPPORTED_AUDIO` 的错误边界。直接覆盖 `http_aispeech` 与 `http-audio(format=mp3)`。
- **百度多段流式接续（[BaiduSpeech.kt](../../../../app/src/main/java/app/noveltts/engine/online/BaiduSpeech.kt) `synthesizeStream`）**：每段仍先窥视首字节 / `Content-Type` 捕获 HTTP 200 JSON 业务错误（保持原错误码语义），确认为 WAV 后直接流式喂给 `OnlineWav.Stream`，长文本拆出的多段依次流式追加，首段出声不再等待后续子请求完成。
- **统一流式变速与交付**：解码产出的 24 kHz PCM16 块直接串入 `PcmSpeedProcessor.Stream`（`speed ≈ 1f` 时直通 `PcmAudio.applyGain` 免去多余 ShortArray 往返；非 1x 时保持跨块 WSOLA 连续窗口），每块交付前校验 `accountCurrent` 与取消状态，首块立即触发 `listener.onStart` / `listener.onAudio`。

### 2. 统一增量 spool 能力声明与网络阶段诊断

- **统一能力判定（[MultiSegmentSynthesizer.kt](../../../../app/src/main/java/app/noveltts/engine/MultiSegmentSynthesizer.kt)）**：将硬编码的 `MimoSpeech || EdgeTtsEngine` 收口为 `supportsIncrementalDelivery(voice)`（覆盖 `EdgeTtsEngine` 及 `OnlineEngineAdapter.supportsStreaming(voice.connection)`，即所有非 MiMo 在线包与支持 SSE 的官方 MiMo）。完整保留原不变量：首音前失败走重试与备用音色，首音后失败直接终止不重放（HTTP 转发等整句缓冲入口现可通过 `incrementalDelivery = false` 关闭过早增量交付以获得中途断流重试能力，见[HTTP 转发防冻结与 Edge 停顿恢复](../bug-fix/2026-12-20-forward-freeze-protection-and-edge-stall-recovery.md)）；正常结束后统一写入 `AudioCache`，其中账号音色现已按[认证在线音色受控持久缓存](2026-12-19-authenticated-online-audio-cache.md)接入受控持久缓存与凭据门禁。
- **全在线统一脱敏诊断（[OnlineNetworkTiming.kt](../../../../app/src/main/java/app/noveltts/engine/online/OnlineNetworkTiming.kt)）**：以通用 `OnlineNetworkTiming(timing, prefix)` 取代原 `MimoNetworkTiming`，为所有 `OnlineEngineAdapter` 请求挂接 `OkHttp EventListener`（MiMo 沿用 `mimo-*` 前缀保持日志与回归兼容，其余在线包统一使用 `online-*` 前缀记录 `dns`、`connect`、`tls`、`wait-headers`、`read-body`、`body-first`、`first-pcm` 及失败阶段），绝不输出 URL、Key、正文或响应原文。

### 3. 原版 MultiTTS 在线语音包的明确边界

维持既有安全与合规边界，**不逆向私有接口、不引入 WebView 抓 Cookie/Token、不执行 JS 模板**：
- 原版 `type: inner` 私有内置引擎包（无 URL 与协议定义，或依赖网页登录抓态、专有原生 `.so`）不纳入通用规则，后续按需仅通过正规官方公开 API（如 `ROADMAP` D-01）独立接入即可自动复用本流式管线；
- 含 JS 模板表达式的原版 `type: http` 包不执行脚本，标准 HTTPS 接口由作者以无脚本 `online.yaml` 声明接入。

## Existing decisions

- [转发与系统 TTS 停声排查](../../archived/testing/2026-12-16-http-and-system-tts-stall-investigation.md)说明零字节超时、单次尝试和进程外取证的界限。

- [1.4.0 独立引擎扩展提案](../../rejected/architecture/2026-12-16-independent-engine-adapters.md)（已否决）：其在线流式、音频交付与失败处理约定仍适用于现有在线后端，本篇继续维护这些契约。
- 与[放宽原版在线语音包入库限制与 http-audio 声明式规则](../feature/2026-12-19-relax-voicepack-import-and-http-audio-rules.md)部分重叠并互链：该篇在保持无脚本/无 WebView 安全底线的前提下落地了此前暂缓的 `POST form`、本机/局域网 HTTP 与内联占位符模板扩展，并将 `mstrans`/`clipchamp` 与放宽后的原版在线包一并接入本篇的统一增量流式管线。

- 与[Edge 流式解码与规则缓存](2026-12-09-edge-streaming-and-rules-ipc-cache.md)部分重叠并互链：复用其落地的 `Mp3FrameFramer`、`Mp3PcmDecoder.Stream` 与非账号流式写缓存机制，将其推广至全部 `OnlineEngineAdapter` 后端。
- 与[MiMo 增量音频交付与阶段诊断](2026-12-05-mimo-streaming-and-stage-timing.md)部分重叠并互链：将 `Prepared.Growing`、`PcmSpeedProcessor.Stream` 与 `EventListener` 阶段打点从官方 MiMo 泛化为通用在线能力，不改变 MiMo 协议、阶段名与用量统计。
- 与[减少在线短段请求与系统 TTS 等待](2026-12-04-online-speech-latency.md)部分重叠并互链：保留三入口短段合并与系统 TTS 一批预取策略，本篇专注降低单批在线合成的首音延迟。
- 与[在线 MP3 解码与传输失败分开处理](../../archived/bug-fix/2026-12-01-online-mp3-decode-errors.md)部分重叠并互链：流式 MP3 解码继续区分坏音频 `UNSUPPORTED_AUDIO` 与网络中断 `NETWORK_FAILED`。
- 与[声音参数与额度保护](../feature/2026-12-02-sound-filter-budget-and-online-params.md)部分重叠并互链：流式管线继续经过 `PcmSpeedProcessor.Stream` 与账号额度检查，不绕过本地语速与停播守卫。
- 与[全仓代码审查缺陷修复与热路径性能优化](../bug-fix/2026-12-11-codebase-audit-reliability-and-hotpath-fixes.md)及[全仓死代码清理与低风险去冗余](../simplification/2026-12-11-dead-code-removal-and-ui-debloating.md)部分重叠并互链：前者进一步补齐非 MiMo 在线包有效 `readTimeout`/`writeTimeout`、`streamGrowing` 尾音排干竞态与条件唤醒、`PcmSpeedProcessor.Stream` 4 KiB 输出合并及 `Mp3PcmDecoder.Stream` 跨帧重采样，后者移除已被取代的 `BaiduSpeech.synthesize`、`OnlineEngineAdapter.directory` 与 `OnlineWav.Stream.emittedBytes`。

## Alternatives considered

### 方案 A：保持各厂商各自实现流式解码与计时

为思必驰、Azure、百度和每个未来新服务分别编写下载、解码、变速与计时逻辑，优点是可按单家响应特性自由定制；但会造成 4 份以上重复的解码、重采样、WSOLA、预算检查与取消状态机。按响应格式（`mp3` / `wav` / `sse-pcm`）在公共层抽象流式管线，厂商适配器只需关注请求构造、鉴权与业务错误识别。

### 方案 B：兼容执行原版 MultiTTS 的 `type: http` 模板脚本并内置私有抓包协议

可直接导入网络流传的现成原版私有包；但引入脚本求值安全面并依赖随时失效的非官方抓包与 WebView 登录态，违背「不执行原版 JS 插件」和「凭据最小权限隔离」的核心边界，因此明确不采纳。

### 方案 C：同步实施无脚本 `online.yaml`（`POST form` / `api-key` 头 / `raw-pcm`）扩展

可一步扩展自定义网关能力；但当前尚无具体自建网关需求，先将现有全部在线后端（思必驰 / 百度 / Azure / 通用 HTTPS / MiMo）的通用流式加速与统一诊断落地验证，避免过早膨胀清单 schema 与制包工具。

## Verification

- **全量 JVM 单测与仪器测试编译**：2026-12-11 运行标准 `.\gradlew.bat --console=plain :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` 全部通过（**53 套件 / 405 项：404 通过、1 项显式本机替换评估按配置跳过、0 失败、0 错误**）。
- **新增定向回归覆盖**：
  - [OnlineWavStreamTest](../../../../app/src/test/java/app/noveltts/engine/online/OnlineWavStreamTest.kt)：验证 16 kHz 单声道、24 kHz 单声道快路径、44.1 kHz 双声道在 `1 / 13 / 127 / 1024` 字节任意分块下与整段解码逐比特一致且在 `finish()` 前产出首块 PCM；验证 `LIST`/`fact` 扩展块、未知流式长度（`0xFFFFFFFF`）、损坏/截断 WAV 抛非法参数、以及超出 `AudioBudget.RAW_PCM` 拦截。
  - [OnlineHttpsTest](../../../../app/src/test/java/app/noveltts/engine/online/OnlineHttpsTest.kt)：本地回环 TLS 服务器验证 WAV 流在服务端暂停放行第二块前即经 `Prepared.Growing` 交付首块 PCM 且完成后写入并命中 `AudioCache`；验证 MP3 流不创建临时文件、HTTP 200 HTML 坏载荷映射 `UNSUPPORTED_AUDIO`、首音前失败触发备用音色；验证百度首段 JSON 报错零输出与多段流式首段即时交付；验证非 MiMo 在线包经 `OnlineNetworkTiming` 记录 `online-wait-headers` / `online-*` 阶段且零凭据/原文泄露。
- **证据边界**：JVM 单测使用可注入 `OnlineMp3Decoder` 覆盖适配器流式控制流与错误边界，Android 真机 `MediaCodec` 硬件/软件解码思必驰等真实在线 MP3 语音包与实网首音耗时待用户在真机导入语音包实测核验。

## Consequences

- **收益**：思必驰、百度、Azure Speech、通用 HTTPS 及未来所有标准 `mp3`/`wav` 在线语音包自动获得边收边解、流式变速与 `Prepared.Growing` 增量起播能力，去掉 MP3 临时文件落盘，并统一具备脱敏网络阶段诊断与非账号音频缓存。
- **代价与边界**：若上游服务端本身整段合成完毕才吐首字节（高 TTFB），客户端流式只能消除尾段下载、落盘、整段解码与整段变速等待，不能降低服务端自身生成耗时；百度多段长文本首段交付后若第二段返回业务错误，会立即终止报错而不会重放已播出的首段；无脚本 `online.yaml` 扩展（`POST form` / `raw-pcm`）留待有具体网关接入需求时单独立项。

[历史快照：在线 MP3 解码失败与传输失败分开处理](../../archived/bug-fix/2026-12-01-online-mp3-decode-errors.md)
