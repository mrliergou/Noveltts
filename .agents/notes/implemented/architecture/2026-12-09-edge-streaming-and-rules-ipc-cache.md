# Agent Note: Edge TTS 流式解码、连接复用与规则规划缓存

Status: implemented

## Problem

在 Android 15 真机（`1.2.4`）通过外部阅读器调用系统 TTS 听书时，阅读器按自然段串行下发短请求（219 次请求中位数 33 字、上限 79 字），而 Edge TTS 的系统首音交付中位数达到 3110 ms（P90 4800 ms、最长 8090 ms），明显慢于同机小米 MiMo 的 658 ms 中位数。只读拆解 143 次成功 Edge 诊断阶段，发现耗时由四段叠加：

1. **每次请求固定前置规划约 230 ms**：用户启用 741 条替换规则（含 328 条正则）时，`RulesRepository` 每次请求重读并解析完整 JSON，`RulesProcessClient` 每次重新绑定/解绑 `:rules` 服务并序列化全部规则，`:rules` 每次重新校验并编译全部正则。
2. **Edge 每次新建 WebSocket 冷握手（中位数 1149 ms，P90 1888 ms）**：每段合成完即关闭连接，重复支付 DNS/TCP/TLS/WS 握手。
3. **收齐整段 MP3 后才解码（`first-compressed-frame → compressed-received` 中位数 509 ms，P90 1434 ms）**：首帧音频在握手后中位数 572 ms 即到达，但原实现等待 `Path:turn.end` 并落盘临时文件后才进入解码。
4. **`Mp3PcmDecoder` 阻塞轮询与冗余重采样（`decode-start → decode-finished` 中位数 473 ms，P90 897 ms）**：循环内每次输入与输出各带 10 ms 阻塞超时，且原始输出已是 24 kHz 单声道 PCM16 时仍走逐采样重采样拷贝。

## Decision

### 1. 规则仓库内容指纹缓存与 `:rules` 长连接快照复用

- `RulesRepository`（`roles.json`、`replacements.json`、`gender-hints.json`）与 `BookRolesRepository`（`book-roles.json`）在配置锁内缓存已归一化的不可变对象：距上次修改满 2 秒且 `(长度, 修改时间, fileKey)` 不变时直接零读取命中，2 秒安全窗口内或元信息变化时退回完整字节 + `CRC32` 比对，任何写入、还原、回滚或同毫秒等长外部改写均立即失效并重读（演进见[热路径配置与缓存降耗及转发服务事件驱动改造](2026-12-25-hotpath-io-cache-and-forward-power-optimization.md)）。
- `RulesProcessClient` 在 `gate` 锁保护下复用已绑定的 `:rules` `ServiceConnection` 与 `workerPid`，空闲 60 秒后自动解绑；超时、线程中断或 Binder 死亡仍严格遵守「先 `unbindService` 再 `Process.killProcess` 并等待进程退出」的原隔离边界，绝不回落主进程执行用户正则。
- 当正常规划请求（`validation == null`）的替换规则与分组引用未变且目标为同一 `workerPid` 时，客户端仅携带 `cachedReplacementsKey` 与 `useCachedReplacements=true`，跳过序列化整份替换表；`:rules` 内由 `CompiledReplacements` 缓存筛选分组、校验结论与编译后的 `java.util.regex.Pattern`。若 worker 重启或返回 `RuleRuntime.REPLACEMENTS_CACHE_MISS`，客户端在剩余截止时间内自动重发完整规则一次。

### 2. Edge WebSocket 连接池与 MP3 流式增量解码

- `EdgeTtsEngine` 按规范化 WSS 端点维护最多 2 条空闲连接（空闲 TTL 25 秒、总寿命 240 秒以严格留在 300 秒 `Sec-MS-GEC` 窗口内）。单次合成收到 `Path:turn.end` 且未取消、无错时先解除 `activeSocket` 再归还连接池，并以 `returnedToPool` 防止 `shutdown()` 竞态泄漏；握手期间即时登记句柄以支持取消，`onClosing` 固定回传 RFC 6455 正常码 `1000`。每轮 `Path:ssml` 携带独立 `X-RequestId` 并核对回包头。`EdgeFirstFrame` 从提交 SSML 起计算有效音频首帧等待。复用连接限 5 秒，未出声失败可重建一次，排除 `NoAudioException` 与 `ResourceLimitException`。新连接限 10 秒，超时由原有重试策略处理。握手 403 校时和整次尝试截止时间保持不变。
- `SynthesisCallbackPump` 在系统 TTS 流式交付首包前引入 **200 ms（9,600 B）防抖预缓冲**（`DEFAULT_PREBUFFER_BYTES = 9_600`、`DEFAULT_PREBUFFER_MAX_WAIT_MS = 450L`，短句结束立即刷出），吸收单帧网络抖动与慢首包以减少 `AudioTrack` 欠载导致的偶发声音撕裂；`NovelTtsService` 对命中替换规则的请求输出脱敏 `INFO` 计数（`替换规则命中 N 次` + 规则名），便于日志验证多音字规则生效且不泄露原文。
- 新增纯 Kotlin `Mp3FrameFramer`（跳过可选 ID3v2 并按 MPEG-1/2/2.5 Layer III 帧头切分任意分块）与 `Mp3PcmDecoder.Stream`，直接按帧送入 `MediaCodec` 边收边解（24 kHz 单声道直走 `PcmAudio.applyGain` 快路径，非 24 kHz 保持跨帧连续重采样）并立即回调 `onStart`/`onAudio`，不再写临时 MP3 文件或等待 `Path:turn.end`（原整文件 `decodeToPcm16` 已随后续全仓精简删除）。
- `MultiSegmentSynthesizer` 将 `EdgeTtsEngine.CODE` 纳入既有 `Prepared.Growing` 增量 spool 交付路径：首块 PCM 到手即向三入口输出，未出声前失败继续走重试与备用音色，出声后中途失败不整段重放；流式正常结束后对非账号音色照常写入 `AudioCache`。

## Existing decisions

[锁屏防挂起与 Edge 连接池收敛](../bug-fix/2026-12-19-lockscreen-suspend-wakelock-and-edge-pool.md)将单端点空闲连接上限收敛为 1、空闲 TTL 缩短至 15 秒、复用首帧收紧至 3.5 秒，并规定外层重试跳过复用池。

[流式等待与转发队列](../bug-fix/2026-12-16-streaming-timeouts-and-forward-queue.md)补充新连接首帧时限与超时恢复。

[转发与系统 TTS 停声排查](../../archived/testing/2026-12-16-http-and-system-tts-stall-investigation.md)区分复用首帧检查与单次合成截止时间，记录进程可运行性的证据要求。

[Android 安装包体积与 16 KB 提案](../../proposed/process/2026-12-16-android-apk-size-and-16kb.md)覆盖收缩构建中的 RuleWire 类名、规则缓存与子进程重连验证。

按 Edge、MP3、流式、延迟、规则缓存、`:rules` 检索活跃笔记：

- 与[短段合并和预取](2026-12-04-online-speech-latency.md)部分重叠并互链：保留其三入口批次合并与系统 TTS 预取边界，补足阅读器单段下发时的后端首音与规划耗时。
- 与[MiMo 增量交付与阶段诊断](2026-12-05-mimo-streaming-and-stage-timing.md)部分重叠并互链：复用其有界 `Prepared.Growing` 增量 spool 与出声后不重放边界，并扩展到 Edge（补齐非账号流式写缓存）；不改变 MiMo 协议与额度语义。
- 与[在线 MP3 解码错误处理](../../archived/bug-fix/2026-12-01-online-mp3-decode-errors.md)部分重叠并互链：`OnlineEngineAdapter` 仍保留整文件 `decodeToPcm16` 的格式错误区分，受益于非阻塞轮询与快路径归一化。
- 与[通用在线语音包流式加速管线](2026-12-09-unified-online-streaming-pipeline.md)部分重叠并互链：后者复用本篇落地的 `Mp3FrameFramer`、`Mp3PcmDecoder.Stream` 与非账号流式写缓存机制，将其推广至全部 `OnlineEngineAdapter` 在线后端。
- 与[全仓代码审查缺陷修复与热路径性能优化](../bug-fix/2026-12-11-codebase-audit-reliability-and-hotpath-fixes.md)及[全仓死代码清理与低风险去冗余](../simplification/2026-12-11-dead-code-removal-and-ui-debloating.md)部分重叠并互链：前者修补本篇引入的连接池归还顺序、`1005` 关闭码、握手取消、`MediaCodec` 泄漏/跨帧重采样及 `RulesProcessClient` 异常解绑边界，后者移除已被取代的 `decodeToPcm16` 与未使用 `EdgeTtsEngine` 构造参数。
- 没有完全取代或需要归档的旧笔记。

## Alternatives considered

- **仅优化 `Mp3PcmDecoder` 与规则缓存，保留 Edge 每段新建 WebSocket 与整段收齐解码**：改动更小、风险最低；但在实机样本里冷握手（1149 ms）与等待整段 MP3（509 ms）合计超过 1.6 秒，仅修解码和规则缓存仍会让 Edge 首音停留在 2 秒以上，无法解决核心体感卡顿。
- **在主进程直接编译或缓存用户正则**：最省 IPC 与序列化成本；但直接违背 `:rules` 子进程强隔离红线（恶意或灾难回溯正则可能拖死主进程与系统 TTS），因此坚持全部正则校验与编译留在 `:rules` 内，通过长连接与快照键消除重复开销。
- **要求 Edge 端点输出原始 PCM 格式以跳过 MP3 解码**：若服务端支持可免去 MediaCodec；但非官方 Edge Read Aloud 端点默认格式为 `audio-24khz-48kbitrate-mono-mp3`，未实测其他格式兼容性，使用标准 MPEG 帧流式喂给平台 `MediaCodec` 更稳妥。

## Verification

- 2026-12-09 通过标准 `.\gradlew.bat --console=plain :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin`：52 套件 / 396 项 JVM 单测中 395 通过、1 项显式本机替换评估按配置跳过，0 失败、0 错误，仪器探针源码编译通过。
- 新增定向回归覆盖：`EdgeFramesTest` 验证 `Mp3FrameFramer` 对 ID3v2、错位分片与 Edge 24 kHz 48 kbps 单声道 144 字节帧的拆分；`MultiSegmentSynthesizerTest` 验证 `edgetts` 在引擎 `onComplete` 之前交付首块 PCM 且完成后写入并命中 `AudioCache`；`RulesRepositoryTest` 验证文件指纹缓存命中与同长度外部修改立即失效；`RuleWireTest` 验证 `RuleRuntime.local` 替换快照缓存命中与 `REPLACEMENTS_CACHE_MISS` 信号。
- 2026-12-09 `1.2.5-beta.1`（`code 17`）在 Android 15 真机（OnePlus PJX110）经外部阅读器连续系统 TTS 听书 45 分钟（633 次完成请求，中位 20 字、P90 31 字，含 411 次非缓存 Edge 与 185 次非缓存 MiMo，0 WARN / 0 ERROR）只读诊断复核：
  - **前置规划（`已接收 → 开始`，741 条启用替换规则）**：从 `1.2.4` 约 `230 ms` 降至中位 **`44 ms`**（P90 `55 ms`，最小 `19 ms`）。
  - **Edge WebSocket 复用（`connected-reused`）**：命中 **`402 / 411`（`97.8%`）**；复用建连中位 **`3 ms`**（P90 `5 ms`），冷建连（n=9）中位 `1432 ms`（`1.2.4` 每段冷建连中位 `1149 ms`）。
  - **Edge 流式解码与端到端首音**：`decode-start → first-pcm` 中位 **`59 ms`**（P90 `71 ms`），`compressed-received → decode-finished` 尾段仅 **`4 ms`**；`system-first-delivery` 从 `1.2.4` 中位 `3110 ms`（P90 `4800 ms`）降至总中位 **`684 ms`**（P90 `1136 ms`）、复用中位 **`674 ms`**（P90 `1038 ms`），已略快于同机同轮 MiMo 中位 `707 ms`（P90 `941 ms`）。
  - 2026-12-12 `1.2.5-beta.2`（`code 18`）真机 53 分钟（660 请求）及后续 40 分钟（515 请求）复核，中位首音 `833 ms`（缓存命中 `25–67 ms`），角色识别《宝可梦》17/18（94.4%）。针对一次复用半开连接卡住 80 秒的现场增加了 5 秒首帧检查，覆盖事件循环可运行时的复用等待。首包防抖预缓冲在 515 请求中 502 次顺滑，针对 3 次 74 ms 慢首包将预缓冲微调至 `200 ms / 450 ms`。
  - 剩余未覆盖边界：仪器探针 `RulesProcessProbe` 尚未在本轮真机上单独运行，待后续发版前真机验收一并补跑。

## Consequences

- **收益**：消除每请求重复解析 345 KB 规则 JSON、重复绑定 `:rules` 与重复编译 328 条正则的 ~230 ms 规划开销；Edge 首音不再等待整段 MP3 传完、落盘与慢轮询解码，连接保活命中时可省去冷握手，且仍保留音频缓存与出声前备用音色能力。
- **代价与边界**：Edge 连接池增加空闲连接与跨 turn `X-RequestId` 状态管理，若服务端主动在 `turn.end` 后关闭连接，会平滑退化为新连接（通过 `connected-reused` 日志可观测，不会循环报错）；`:rules` 常驻 60 秒空闲窗口增加少量后台内存占用；外部阅读器自身按 30–40 字切段并通过系统 TTS 串行发送造成的段间框架尾音等待仍受 Android 系统 TTS 协议约束，需配合阅读器分段设置或 HTTP 转发模式进一步缓解。
