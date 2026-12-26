# Agent Note: 放宽原版在线语音包入库限制与 http-audio 声明式规则

Status: implemented

## Problem

应用已有 6 套可正常合成的语音后端（Edge Read Aloud、微软离线 Embedded、思必驰匿名接口、百度短文本、Azure Speech REST、通用 `http-audio`），但语音包导入与注册层存在四处过窄限制，导致大量内容已满足现有后端能力的语音包无法直接入库或大面积丢音色：

1. **原版双 YAML 引擎被精确包哈希与单引擎前提锁死**：`OriginalPackParser` 仅对两份固定 SHA-256 包 ID（`vp-d1d254256368d83e` 思必驰、`vp-639b7e24aca392b8` 百度）且 `engines.singleOrNull()` 时才标记 `supported = true` 并挂载内置连接；社区修订、删减音色或混合多引擎（如 `edgetts` + `bdotts`）的原版包一概失效，原版 `azure-speech` 包也无法直接入库。
2. **原版百度包（`bdotts`）硬编码白名单丢弃多数音色**：`VoiceRegistry` 仅按 `OriginalPackParser.baiduPer` 映射 16 个写死条目，原版包其余 56 个带有标准 `<数字per>,<子码>` 参数的音色被直接跳过。
3. **微软神经语音同类原版包（`mstrans`、`clipchamp`）无法复用 Edge 后端**：这两类现成原版包在 `config.yaml` 中声明的 `code` 本身就是标准微软短名（如 `zh-CN-XiaoxiaoNeural`、`zh-CN-XiaochenMultilingualNeural`），却因 `engineCode` 不等于 `"edgetts"` 而全部被标为不支持。
4. **`online.yaml` 的 `http-audio` 拦截本机/局域网自建网关与常见表单/模板协议**：强制要求全部 `origin` 为 `https://`、仅允许 `POST json` / `GET query`、且占位符只能独占整个字段值，导致局域网自建 TTS（如 `http://192.168.x.x` / `http://127.0.0.1`）、`application/x-www-form-urlencoded` 表单接口和带固定前缀/后缀的参数模板必须额外架设反向代理才能接入。

若维持现状，用户在导入符合现有后端能力的语音包时仍会频繁看到「已导入但 0 可用」或大量音色被静默过滤，且本机/局域网自建在线服务无法直接用 `online.yaml` 声明。

## Decision

在**严格保留「不执行 YAML 脚本/URL 模板、不抓 WebView 登录态、公网明文 HTTP 禁发凭据、请求字段禁止写凭据名」安全底线**的前提下，分四点放宽解析、注册、路由与声明式协议规则，使所有符合现有后端能力的语音包都能直接入库并参与朗读；未接入协议的引擎（如 `msctts`、`sogou`、`iflytek`、`vivo`、`bdetts`）保持原样不注册；`huoshan`（火山翻译）已于 2026-12-24 由[火山翻译在线引擎接入笔记](2026-12-24-huoshan-online-engine-port.md)接入。

### 1. 原版双 YAML 按引擎放开并按引擎解析连接

- 在 [PackYaml.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/PackYaml.kt) 新增 `SupportedOriginalEngines`，将原版可支持引擎统一定义为 `edgetts`、`mstrans`、`clipchamp`、`microsoft`、`http_aispeech`、`bdotts`、`azure-speech`；在线集合同步用于 `ParsedVoice.isOnline` 判定（即便 YAML 缺省 `type: 1` 也识别为在线），[VoicePack.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/VoicePack.kt) 的 `PackEngine.supported` 默认值复用同一判断。
- 移除 [OriginalPackParser.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/OriginalPackParser.kt) 中的精确 SHA-256 白名单与 `singleOrNull()` 限制，改为通过 `connectionForEngine(engineCode)` 为每个已接入引擎绑定固定内置安全连接（`http_aispeech -> OnlinePack.aispeech`、`bdotts -> OnlinePack.baidu`、`azure-speech -> OnlinePack.azure("eastasia")`；Edge 兼容引擎与离线微软返回 `null`）。原版 `engines.yaml` 中的 `url`、`header`、`param` 等字段继续彻底忽略，绝不求值。
- 在 [VoicePack.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/VoicePack.kt) 提供 `connectionFor(engineCode)` 与 `allConnections()`：[VoiceRegistry.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/VoiceRegistry.kt) 改为按每个音色所属 `engineCode` 独立解析 `connection` 与 `accountStamp`，确保混合引擎原版包（如 `edgetts` + `bdotts`）中无账号引擎不被需账号引擎连带阻塞；[OnlineVoiceAccess.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/OnlineVoiceAccess.kt) 的试听证据键包含 `engineCode`，避免同一原版包内不同引擎的同名短音色（如 `edgetts` 与 `clipchamp` 的 `zh-CN-XiaoxiaoNeural`）共享 401/403/试听失败状态；[VoicePackStore.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/VoicePackStore.kt) 删除包时清理所有需认证连接对应的 Keystore 凭据；[PacksPage.kt](../../../../app/src/main/java/app/noveltts/ui/packs/PacksPage.kt) 按 `allConnections()` 开放原版 `bdotts` / `azure-speech` 的「账号与参数」与复查入口，PacksPage 与 [PackVoicesSheet.kt](../../../../app/src/main/java/app/noveltts/ui/packs/PackVoicesSheet.kt) 仅在纯百度且无未支持引擎时显示「发音人映射待核对」。原版包在 [OnlinePackDialog.kt](../../../../app/src/main/java/app/noveltts/ui/packs/OnlinePackDialog.kt) 只提供账号配置与复查，不开放仅适用于 `online.yaml` 的目录差异导出。

### 2. 放宽原版 `bdotts` 发音人编号提取

- 在 [OriginalPackParser.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/OriginalPackParser.kt) 新增 `resolveBaiduPer(voice)`：优先查既有 `baiduPer[voice.code]` 保持历史兼容；未命中时从 `voice.param` 首个逗号前提取合法数字 `per`（`0|[1-9][0-9]{0,8}`），再回退到 `voice.code` 首个下划线前的数字段；仍无法提取合法数字时返回 `null` 并由 [VoiceRegistry.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/VoiceRegistry.kt) 跳过。
- 该规则对所有原版 `bdotts` 音色生效，不再限定单一包 ID；常见原版百度包的 72 个音色全部可提取出合法数字 `per`，具体账号是否开通对应音库权限继续交由运行时 403/502 提示与「阅读前测试音色」验证。

### 3. 将 `mstrans` 与 `clipchamp` 路由到现有 Edge 后端

- 选定**保留原 `engineCode` 身份、在调度层映射到 `EdgeTtsEngine`**，对比改写 `engineCode` 为 `"edgetts"` 的方案，保留原 `noveltts:<packId>:<engineCode>:<voiceCode>` 身份可避免多引擎混合包内同短名音色 ID 冲突，且无需破坏原版包的包详情展示与未来独立适配器迁移路径。
- [EngineManager.kt](../../../../app/src/main/java/app/noveltts/engine/EngineManager.kt) 通过 `adapterFor(engineCode)` 先查精确注册适配器，未命中且 `SupportedOriginalEngines.isEdgeCompatible(engineCode)` 时回退到 `EdgeTtsEngine`；`cacheRevision` 共享 Edge 的 `SEC_MS_GEC_VERSION` 与端点配置修订。
- [MultiSegmentSynthesizer.kt](../../../../app/src/main/java/app/noveltts/engine/MultiSegmentSynthesizer.kt) 的 `supportsIncrementalDelivery` 纳入 `isEdgeCompatible(voice.engineCode)`，使 `mstrans` / `clipchamp` 自动获得增量 growing-spool 流式起播与非账号缓存；[EngineHealth.kt](../../../../app/src/main/java/app/noveltts/engine/EngineHealth.kt) 将两者归入 `"edgetts"` 健康桶；[VoiceCosts.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/VoiceCosts.kt) 统一标注为「免填写 Key」。

### 4. 放宽 `online.yaml` 的 `http-audio` 声明式规则

- **本机/局域网明文 HTTP**：在 [OnlinePack.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/OnlinePack.kt) 新增 `isAllowedOrigin(url)` 与 `isLocalOrLanHost(host)`：公网主机仍强制 `https://`；`http://` 仅放行 `localhost`、`::1`、`127.0.0.0/8`、`10.0.0.0/8`、`172.16.0.0/12`、`192.168.0.0/16` 与 `*.local`（不含空前缀或 `..`），并继续禁止 `userinfo`、路径、query 与 fragment。同一校验同步施加于 [OnlineRequests.kt](../../../../app/src/main/java/app/noveltts/engine/online/OnlineRequests.kt) 的 `authorized()`（同时保持 `target.scheme == origin.scheme` 防止 HTTPS 降级）与 [DeviceAuthorization.kt](../../../../app/src/main/java/app/noveltts/engine/online/DeviceAuthorization.kt) 的 `verification_uri` 校验。
- **`POST form` 表单编码**：`OnlineConnection` 新增 `bodyEncoding: String = "json"`；`synthesis` 允许三选一且互斥的 `query`（仅 `GET`）、`json`（仅 `POST`）或 `form`（仅 `POST`）。[OnlineRequests.kt](../../../../app/src/main/java/app/noveltts/engine/online/OnlineRequests.kt) 在 `bodyEncoding == "form"` 时使用 OkHttp `FormBody` 发送 `application/x-www-form-urlencoded`；[SpeakerDirectory.kt](../../../../app/src/main/java/app/noveltts/engine/online/SpeakerDirectory.kt) 导出 ZIP 时原样保留 `form` 节点。
- **内联占位符模板**：[OnlinePack.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/OnlinePack.kt) 的 `extractPlaceholders` 允许字符串值在固定前后缀中嵌入多个受允许占位符（`{text}`、`{providerVoiceId}`、`{rate}`、`{pitch}`、`{volume}`），继续拒绝未闭合花括号、嵌套花括号与未知占位符，并要求全部字段合计至少包含 `text` 与 `providerVoiceId`（允许同一字段同时包含两者）。[OnlineRequests.kt](../../../../app/src/main/java/app/noveltts/engine/online/OnlineRequests.kt) 对独占数值占位符（`"{rate}"` / `"{pitch}"` / `"{volume}"`）保留 JSON 原生数字类型，对含前后缀的字符串模板执行单遍正则替换（`Regex.replace` lambda 字面返回），避免正文中的 `{rate}` 或 `$1` 被二次插值。
- 同步更新 [online-pack.schema.json](../../../../tools/online-pack.schema.json) 与 [New-OnlineVoicePack.ps1](../../../../tools/New-OnlineVoicePack.ps1)，保证制包工具与客户端解析器口径一致。

## Wire & Schema Contract

- 原版双 YAML 中，`SupportedOriginalEngines.ALL` 内的引擎必须（must）仅绑定内置安全连接或 Edge/微软离线后端，绝不（never）求值 `engines.yaml` 的 `url`/`header`/`param` 脚本或模板。
- `http-audio` 的 `origin` 必须（must）满足 `https://` 或白名单本机/局域网 `http://`；`OnlineRequests.authorized` 必须（must）复验 `isAllowedOrigin(target)` 且要求 `scheme`/`host`/`port` 与 `connection.origin` 完全一致，绝不（never）向公网明文 HTTP 发送请求或把 HTTPS 来源降级为 HTTP。
- `http-audio` 的 `synthesis` 必须（must）只出现 `query`（`GET`）、`json`（`POST`）或 `form`（`POST`）之一；凭据字段名黑名单保持不变，绝不（never）允许在声明字段中硬编码密钥或令牌。
- `http-audio` 的内联占位符渲染必须（must）单遍完成，绝不（never）对用户朗读正文做链式二次替换。

## Related decisions

- 与[通用在线流式管线与协议边界](../architecture/2026-12-09-unified-online-streaming-pipeline.md)部分重叠并互链：该篇此前将 `online.yaml` 的 `POST form` 等无脚本扩展暂缓单独立项；本篇在保持无脚本/无 WebView 底线不变的前提下正式落地 `POST form`、本机/局域网 HTTP 与内联占位符模板，并让 `mstrans`/`clipchamp` 及放宽后的原版在线包全部复用同一增量流式管线。
- 与[语音包分组层级与音色可用性反馈](2026-12-15-voice-pack-grouping-and-availability.md)部分重叠并互链：延续原位可用性与原因展示，将 `PacksPage` 的账号配置与复查入口扩展至多连接/原版 `azure-speech` 场景。
- 与[1.4.0 独立引擎扩展体系与现成语音包适配](../../rejected/architecture/2026-12-16-independent-engine-adapters.md)（已否决）部分重叠并互链：本篇先收口现有后端可直接覆盖的在线包入库瓶颈；依赖专有协议、签名或离线运行库的厂商包保持不注册，离线引擎方向已于 2026-12-21 放弃，在线扩展按路线图 D-01 按需评估。
- 与[在线语音包目录刷新与参数支持边界](2026-12-21-online-pack-catalog-refresh-and-param-boundaries.md)互链：记录 2026-12-21 实时 Edge/百度官方目录核对、派生更新包（新格式 `online.yaml`）与参数支持边界；沿用本篇的路由与无脚本契约。

## Alternatives considered

### 方案 A：保持原版包精确哈希白名单，要求用户全部转换为 `online.yaml`

最强理由：彻底隔离原版双 YAML 的历史命名差异与脏参数，由作者在 `online.yaml` 中显式声明每个 `providerVoiceId` 和连接参数，解析层几乎零兼容分支。
否决原因：现存用户手头的大量语音包都是 MultiTTS 停更前流传的双 YAML ZIP，要求普通听书用户手工改写或重打包门槛过高；按引擎代码绑定固定安全连接已能完全阻断脚本/URL 模板风险，无需靠包文件 SHA-256 精确锁定来换取安全性。

### 方案 B：为 `mstrans` / `clipchamp` 独立抓包接入微软翻译或 Clipchamp 网页登录态

最强理由：可原生支持 Clipchamp 风格参数（`style`/`styleDegree`）以及部分 Edge Read Aloud 端点可能拒绝的冷门微软音色。
否决原因：Clipchamp 依赖 WebView 登录提取 `localStorage.token`，微软翻译依赖非官方私有授权流程，违反本仓库「不引入 WebView 抓态、不接入非公开登录授权」边界且极易随上游改动失效；直接路由到现有 Edge 后端零额外维护成本，绝大多数标准 Neural 短名开箱可用，个别 Edge 端点不支持的旧音色可由用户通过内置批测/隐藏功能剔除。

### 方案 C：放开 `http-audio` 任意明文 `http://`（不区分公网与局域网）

最强理由：规则更简单，无需维护私有网段判定列表，也能兼容极少数只提供公网明文 HTTP 的老旧自建服务器。
否决原因：`http-audio` 支持 `bearer` 与 `device-code` 凭据认证，若允许公网明文 HTTP，用户令牌与朗读文本会在公网链路明文暴露；仅放行回环地址、RFC 1918 私网与 `.local` 已覆盖绝大多数 NAS/电脑/本机自建 TTS 场景，同时守住公网凭据传输安全线。

## Verification

- **全量 JVM 单测与仪器测试编译**：执行 `.\gradlew.bat --console=plain :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin`，508 项 JVM 测试中 507 通过、1 项显式本机替换评估按配置跳过、0 失败、0 错误。
- **定向新增与更新回归**：
  - [VoicePackParserTest](../../../../app/src/test/java/app/noveltts/data/voicepack/VoicePackParserTest.kt)：验证包含 `edgetts` / `mstrans` / `clipchamp` / `http_aispeech` / `bdotts` / `azure-speech` / `msctts` 的混合原版包按引擎独立标记 `supported` 与解析 `connectionFor`，验证 `engines.yaml` 中的恶意 `url` 被彻底忽略，验证 `bdotts` 从 `param` 与 `code` 提取数字 `per` 及非法值返回 `null`。
  - [OnlinePackTest](../../../../app/src/test/java/app/noveltts/engine/online/OnlinePackTest.kt)：验证本机/私网/`.local` `http://` 放行而公网与越界网段（如 `172.32.x.x`、`192.169.x.x`、`localhost.evil.com`）被拒绝；验证 `POST form` 解析、渲染、`SpeakerDirectory.export` 往返及与 `json`/`GET` 混用拦截；验证内联占位符模板单遍渲染不破坏正文中的 `{rate}`/`$1`、独占数值占位符保持 JSON 数字类型；对本机真实 `bdotts` / `http_aispeech` / `mstrans` / `clipchamp` 样本（带 `Assume` 保护）验证修改 YAML 后仍识别内置安全连接且 `bdotts` 72/72 全量提取合法 `per`。
  - [OnlineHttpsTest](../../../../app/src/test/java/app/noveltts/engine/online/OnlineHttpsTest.kt)：回环明文 `HttpServer` 端到端验证 `http://127.0.0.1:<port>` + `POST form` + 内联模板实际合成 WAV 并输出 PCM。
  - [MultiSegmentSynthesizerTest](../../../../app/src/test/java/app/noveltts/engine/MultiSegmentSynthesizerTest.kt)：验证 `mstrans` 与 `clipchamp` 在 producer 完成前即通过 growing-spool 增量交付首块 PCM，并将健康状态记录到 `"edgetts"` 桶。
  - [BaiduPackCheckTest](../../../../app/src/test/java/app/noveltts/engine/online/BaiduPackCheckTest.kt) 与 [UiStateAndNavigationTest](../../../../app/src/test/java/app/noveltts/ui/UiStateAndNavigationTest.kt)：验证 `OnlineVoiceAccess` 的 401/403/试听失败证据按 `engineCode` 隔离（同名 `voiceCode` 不串用），以及混合包含未接入引擎时不会把未注册音色归因为百度映射待核对。
- **Schema 与制包工具校验**：使用 PowerShell `Test-Json` 对 `examples/online/*.json` 全部 5 份示例、临时构造的局域网 `POST form` + 内联模板样例以及公网 `http://` 反例完成校验，均符合预期。
- **证据边界**：本轮仅完成本地 JVM 与回环 HTTP 回归；`mstrans`/`clipchamp` 中非标准老旧短名（如 `zh-CN-HuihuiRUS` 等）在真实 Edge 端点的实际接受率、以及真机导入混合原版包与局域网自建网关的交互验收留待后续打包实测。

## Consequences

- **收益**：原版思必驰、百度、Azure Speech、微软翻译（`mstrans`）、Clipchamp 及混合引擎双 YAML 语音包均可直接导入使用，`bdotts` 原版包可用映射从 16 提升至 72；本机/局域网自建 TTS 网关与 `POST form` / 内联模板接口可直接用 `online.yaml` 接入而无需额外反代，同时完整保留无脚本执行与公网 HTTPS 安全边界。
- **代价与限制**：
  - `mstrans` / `clipchamp` 复用 Edge 端点时，包内声明的 `extendUI` 风格参数（如 `style` / `styleDegree`）不会被 Edge 端点执行，且少数仅微软付费/旧版端点支持的音色（如 `*RUS`）可能在试听时被 Edge 拒绝，需要用户通过包内批测或隐藏自行筛选。
  - 若单个原版混合包同时声明两个需要不同账号体系的引擎（例如同时包含 `bdotts` 与 `azure-speech`），当前 `OnlinePackDialog` 仍只绑定 `pack.connection` 选出的主认证连接（`VoiceRegistry` 与 `VoicePackStore.delete` 已支持多连接隔离）；若后续真实出现此类双账号混合原版包，需将 `OnlinePackDialog` 扩展为按连接切换配置。
  - 原版 `azure-speech` 包默认绑定 `eastasia` 区域；使用其他 Azure 区域的用户仍需改用 `online.yaml` 指定 `connection.region`，或后续在 `OnlinePackDialog` 中支持区域覆盖。
