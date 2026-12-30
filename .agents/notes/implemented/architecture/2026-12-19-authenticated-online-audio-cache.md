# Agent Note: 认证在线音色受控持久音频缓存

Status: implemented

## Problem

此前 `MultiSegmentSynthesizer.isCacheable` 将所有 `voice.requiresAccount == true` 的音色（即 `connection.auth != "none"` 的账号在线服务与鉴权语音包，如 MiMo、百度在线、Azure Speech、带鉴权的 `http-audio`，以及后续 1.4.0 计划接入的 Google、OpenAI 兼容服务）一刀切排除在 `AudioCache` 之外：

1. **第三方阅读器并发重发导致重复扣费**：HTTP 转发队列（`ForwardRequestQueue`）支持并发接收多路请求，部分阅读器（如「阅读」/ Legado 在启播或跳转时）会对同一句文本短时间内发出两条相同请求。对于 Edge 等免账号音色，首条请求在 `MultiSegmentSynthesizer` 单线程调度器（`noveltts-plan`）中合成并写入 `AudioCache` 后，紧随其后的第二条请求可直接命中本地缓存；而对 MiMo 等付费账号音色，首条请求跳过持久缓存，导致第二条请求必然再次穿透到上游付费接口并双倍计费。
2. **重听、回翻、重试与跨入口复用反复触发付费请求**：用户在应用内朗读、系统 TTS 与 HTTP 转发三入口间重听同一段落、回退重播或因播放器重建重新请求相同文本时，即使文本、音色、语速、指令与账号均未变化，也无法复用刚合成好的本地 24 kHz PCM。
3. **原有 `cacheRevision` 缺少账号与协议级隔离维度**：`EngineManager.cacheRevision` 原先仅拼入 `voice.contentRevision`、`voice.engineCode` 与 `voice.style`，既未包含账号凭据世代摘要（`accountStamp`），也未覆盖服务源地址、路径、模型、格式、提示词指令与连接字段。若直接放开 `isCacheable`，会造成换 Key / 改模型 / 改指令 / 停用服务后命中陈旧缓存的安全与一致性缺陷。

## Decision

在保留三入口共用规划与合成管线（[MultiSegmentSynthesizer.kt](../../../../app/src/main/java/app/noveltts/engine/MultiSegmentSynthesizer.kt)）的前提下，向所有已认证在线服务与鉴权语音包开放**受控、协议无关的持久音频缓存**，直接复用现有全局音频缓存开关（`SettingsStore.cacheEnabled`，默认开启）与容量上限（`SettingsStore.cacheMaxMb`，默认 100 MB LRU）：

### 1. 准入与旁路边界（[MultiSegmentSynthesizer.kt](../../../../app/src/main/java/app/noveltts/engine/MultiSegmentSynthesizer.kt)）

- **放开账号音色持久缓存**：`isCacheable(voice)` 收口为 `!voice.draftPreview`（移除 `!voice.requiresAccount` 排除），使 MiMo、百度在线、Azure Speech、鉴权 `http-audio` 以及后续 1.4.0 新增标准在线适配器在全局 `cacheEnabled == true` 时统一接入 `AudioCache` 读写。
- **保留不可缓存旁路**：
  - `voice.draftPreview == true`（编辑页草稿试听）继续严禁读/写 `AudioCache`。
  - `request.voiceCheck == true`（音色探测 / 复测）必须绕过 `AudioCache` 直连上游（`storeInCache` 显式拒绝 `request.voiceCheck`，`PackVoiceCheck` 亦直调 `EngineManager.synthesize`），避免旧缓存掩盖真实的上游鉴权或权限失效。
- **增量流式写入复用**：`Prepared.Growing`（MiMo SSE 及所有支持增量流式的在线后端）在整段正常合成完成且未取消、未报错、未切换账号时，复用 `storeInCache` 写入完整 24 kHz PCM；首音后中断的残缺音频绝不入缓存。

### 2. 协议无关的缓存键与修订隔离（[EngineManager.kt](../../../../app/src/main/java/app/noveltts/engine/EngineManager.kt)、[AudioCache.kt](../../../../app/src/main/java/app/noveltts/data/cache/AudioCache.kt)）

- `AudioCache.cacheKey` 继续按长度前缀 SHA-256 哈希 `(revision, voiceId, rate, pitch, volume, text)`（其中 `rate`/`pitch`/`volume` 为应用来源倍率后的最终合成参数）。
- `EngineManager.cacheRevisionFor(voice, options)`（`EngineManager.cacheRevision` 与 `MultiSegmentSynthesizer` 共用）对在线音色构造**协议无关的 SHA-256 指纹**（输出固定长度十六进制摘要，零明文泄露），包含：
  1. **源修订与音色身份**：`voice.contentRevision`、`voice.engineCode`、`voice.voiceCode`、`voice.providerVoiceId`、`voice.style`、`voice.speechInstruction`（规范化后）。
  2. **连接与协议指纹**：`connection.origin`、`connection.path`、`connection.method`、`connection.auth`、`connection.model`、`connection.format`、`connection.bodyEncoding`、`connection.inverseRate`，以及按键名递归排序规范化后的 `connection.fields`（`canonicalValue`）。无论 MiMo、百度、Azure、`http-audio` 还是后续新增在线适配器，接口地址、模型、音频格式、请求模板或指令发生任何变化时缓存键必然自动隔离，无需为单厂商硬编码特判。
  3. **账号世代摘要（`voice.accountStamp`）**：
     - 对 `OnlineService` 音色，复用 `OnlineAccounts.servicePoolStamp(service)`（已启用且有密文槽位集合的 SHA-256，与 `ROUND_ROBIN` 轮询游标无关），同一 Key 池轮询可共享缓存，替换、增删或停用任意已启用 Key 后旧缓存立即失效。
     - 对鉴权语音包音色（如 `bdotts`、`azure-speech`、`bearer`/`device-code` `http-audio`），使用 `OnlineAccounts.stamp(packId, connection)`。
  4. **零明文原则**：`cacheRevision` 与缓存文件名绝不包含任何明文 API Key、Token、账号或原始文本。

### 3. 命中前访问校验、停播守卫与额度语义（[MultiSegmentSynthesizer.kt](../../../../app/src/main/java/app/noveltts/engine/MultiSegmentSynthesizer.kt)）

- **命中前强制门禁**：`cachedFor(job, planned)` 在返回 `Prepared.Cached` 之前，对 `planned.voice.requiresAccount == true` 的音色同时校验 `planned.voice.usable == true` 与 `accountCheck(planned.voice) == true`（默认委托 `engines?.accountCurrent(voice)`，核对服务启用态、`revision`、`servicePoolStamp` 或语音包 `OnlineAccounts.stamp`）。任一条件不满足则拒绝命中历史缓存。
- **回放中凭据变更中断**：`Prepared.Cached` 携带 `voice` 描述，`streamCached` 在检测到 `VoicePackEvents.revision` 变化时重新校验 `accountCheck(prepared.voice)`；若服务被停用或 Key 被替换/移除，立即以 `401` 终止已缓存段落交付。
- **额度与记账边界**：缓存命中不发起上游请求，不计入 `OnlineUsageStore` 日字数/Token 用量，也不占用 `OnlineBudgetGuard` 在途计数；服务已启用且凭据有效时，本地已合成 PCM 回放不产生新增上游计费，未命中请求仍照常经 `OnlineBudgetGuard` 拦截。

### 4. 并发去重效果与存储生命周期

- **HTTP 重复请求去重路径**。同配置下已具备完整缓存的短请求可在 HTTP 入口的预取线程先读，按批次获取租约并再次核对账号。部分命中或前一请求仍在合成时，仍在 `noveltts-plan` 串行复查缓存。前一请求成功落盘后，下一请求即可复用，不额外启动付费调用。权限变化、失败未落盘和跨入口同时未命中不能保证去重。详见 [I-025](../bug-fix/2026-12-29-i025-staged-playback-recovery.md)。
- **隐私与清理**：所有缓存文件存放在应用私有目录 `cacheDir/audiocache/`（不透明 SHA-256 文件名、不纳入备份），受 `cacheMaxMb` LRU 自动淘汰，可通过设置页「音频缓存」开关关闭或「清理缓存」一键清空。

## Existing decisions

[HTTP 转发弱网恢复](../bug-fix/2026-12-25-http-edge-weak-network-recovery.md)单独讨论免账号 Edge 仍有同音色重试机会时的新连接首帧等待与断连退避。

- **部分重叠并互链**：[减少在线短段请求与系统 TTS 等待](2026-12-04-online-speech-latency.md)。该篇「缓存的定位」一节当时暂缓账号在线音色持久缓存并预留了隔离维度与安全要求；本篇承接并落实该契约，并已同步更新该篇现状说明。
- **部分重叠并互链**：[通用在线语音包流式加速管线与协议边界](2026-12-09-unified-online-streaming-pipeline.md)。沿用其 `Prepared.Growing` 增量流式交付与完成后写缓存路径，扩展 `isCacheable` 覆盖面并补齐读取鉴权门禁，已同步更新该篇表述。
- **部分重叠并互链**：[在线服务多 Key 调度、安全容错与额度隔离](2026-12-13-online-service-key-rotation.md)。直接复用其游标无关的 `OnlineAccounts.servicePoolStamp`，避免 `ROUND_ROBIN` 轮询导致缓存频繁击穿。
- **部分重叠并互链**：[跨来源统一音色整理与试听状态机](2026-12-13-unified-voice-curation-across-sources.md)。保留 `!voice.draftPreview` 不入缓存约束，并明确 `voiceCheck` 绕过缓存。
- **部分重叠并互链**：[1.4.0 独立引擎扩展体系与现成语音包适配](../../rejected/architecture/2026-12-16-independent-engine-adapters.md)（已否决；独立引擎扩展与离线方向不再推进）。以连接与参数指纹定义协议无关的 `cacheRevisionFor`，为后续按需新增的在线适配器（路线图 D-01）提供统一缓存契约。
- **协同实施并互链**：[HTTP 转发防冻结静音保活、Edge 中途停顿恢复与连接池槽位回调](../bug-fix/2026-12-20-forward-freeze-protection-and-edge-stall-recovery.md)。同批落地解决一加 PJX110 实测中 HTTP 转发 71 对重复请求里的 16 对付费 MiMo 重复合成。
- **底层驱逐优化并互链**：[热路径配置与缓存降耗及转发服务事件驱动改造](2026-12-25-hotpath-io-cache-and-forward-power-optimization.md)。为 `AudioCache` 引入 85% 低水位批量驱逐与 5 分钟常规重扫周期，消除满载态每写必全目录扫描。

## Alternatives considered

### 方案 A：仅在 HTTP 转发层增加进程内 Singleflight + 短 TTL 内存去重

- **最强理由**：完全不落盘认证音色 PCM，天然零跨会话陈旧凭据风险；对阅读器毫秒级并发重发还能合并规划阶段，避免重复推进 `DialogueSessionMemory` 对白上下文。
- **未采纳原因**：收益仅局限在 HTTP 转发且仅覆盖短窗口并发重复，无法惠及应用内朗读、系统 TTS、跨分钟回听/重播与重试复用，且会在 `MultiSegmentSynthesizer` 之外平行维护第二套协议无关的去重键与内存配额状态机。

### 方案 B：新增独立的「允许缓存账号/付费在线音频」开关（默认关闭）

- **最强理由**：对付费或私有账号音频落盘采取显式 opt-in，最大程度降低用户对本地留存已合成 PCM 的隐私顾虑。
- **未采纳原因**：设置页已提供全局「音频缓存」开关（默认开启）、容量上限（10–1024 MB）与一键清理；再拆分第二个缓存开关会增加普通用户的理解与配置成本，且默认关闭会导致使用阅读器 HTTP 转发连接付费服务的用户继续默认遭遇重复扣费。通过强制凭据/启用态实时门禁与 `accountStamp` 密码学隔离，已足以在复用现有开关的前提下守住安全边界。

### 方案 C：维持现状（`requiresAccount` 一律跳过 `AudioCache`）

- **最强理由**：实现零改动、零缓存键漏隔离风险，且对非确定性大模型语音每次请求都生成全新表达。
- **未采纳原因**：无法解决阅读器重复并发请求导致的付费接口双倍扣费痛点，也无法在三入口重听同一章节时节省费用与延迟。

## Verification

- **全量 JVM 单测**：2026-12-20 执行 `.\gradlew.bat --console=plain :app:testDebugUnitTest`，全部通过（0 失败、0 错误）。
- **新增定向回归**（[MultiSegmentSynthesizerTest.kt](../../../../app/src/test/java/app/noveltts/engine/MultiSegmentSynthesizerTest.kt) `authenticatedOnlineVoicesUseControlledPersistentCacheAndHonorGates`）：
  - 验证 `EngineManager.cacheRevisionFor` 对 `connection.fields` 键序不敏感，不含明文 `accountStamp` 或 `speechInstruction`，且 `accountStamp`、`speechInstruction`、`contentRevision`、`model`、`origin`、`path`、`fields` 值任一变化即生成不同修订摘要；
  - 验证中途断流的残缺音频不入缓存、完整合成写入后第二次相同请求零上游调用直接命中；
  - 验证 `draftPreview = true` 绕过缓存、`usable = false` 绝不命中历史缓存、`accountCheck = false` 触发 401 拒绝命中；
  - 验证缓存流式回放期间触发 `VoicePackEvents.invalidate()` 且凭据失效立即以 `401` 中断交付；
  - 验证调用 `configureCache(enabled = false, ...)` 关闭全局开关后绕过磁盘已有缓存重新走上游。
- **一加 PJX110 真机实测（Android 17 / `1.3.1-beta.11 (30)`，2026-12-22–23）**：
  - 连续 87.8 分钟听书窗口内记录 **45 次段级缓存命中**（系统 TTS 7 次、HTTP 转发 38 次），设备 `cache/audiocache/` 存有 377 个 `.pcm` 文件（约 101 MB，符合 100 MB LRU 上限）。
  - HTTP 转发中 24 对重复请求（同前缀哈希与长度）**24/24 全部命中缓存**，包含付费 MiMo 实证：首笔请求合成「白桦 · 小米 MiMo + Edge 云希」后 1.2 秒内阅读器重发同句，第二笔 2 段全部命中本地缓存、上游请求为 0，未触发二次付费调用。
  - 2026-12-23 17:31–23:14 续测（5 轮 HTTP 转发、1,002 笔 `/tts` 请求）中，71 对 60 秒内阅读器重复请求里 **13/13 对付费 MiMo 重复请求直接命中本地缓存（0 次重发）**。
  - **待真机补验**：运行期停用服务 / 更换 Key 触发回放中 `401` 中断、以及关闭缓存开关后的真机绕过行为目前由 JVM 单测覆盖，尚未在真机实操。

## Consequences

- **收益**：消除第三方阅读器并发重发及三入口重听/回翻造成的付费在线接口重复扣费与二次等待；凭据、模型、协议与提示词隔离统一由 `EngineManager.cacheRevisionFor` 保证，对现有与 1.4.0 新增在线适配器自动生效。
- **代价与后续观察点**：
  - 由于缓存位于 `MultiSegmentSynthesizer` 合成段层，阅读器毫秒级发出的两条完全相同 HTTP 请求虽只会触发 1 次上游付费合成，但仍会各自经过规划器；若后续实测发现由此造成跨句角色归属漂移，再考虑在 HTTP 层补充轻量的规划阶段同句短窗去重；
  - 跨独立合成器实例的同毫秒首次未缓存请求仍可能各发一次上游调用（低概率边界）；
  - 非确定性大模型音色在缓存未淘汰且未改指令/参数前会稳定回放首次合成版本（用户可通过调参、关闭缓存或清理缓存重新生成）；
  - 已合成 PCM 落盘在应用私有 `cacheDir/audiocache/`，受 `cacheMaxMb` LRU 与系统缓存清理约束，不进入备份且文件名零明文；
  - [beta.15 日志审计](../testing/2026-12-27-beta15-audit-open-risks.md)复核 46 笔疑似重复 HTTP 请求：43 笔缓存命中、3 笔实际重复 Edge 发包、1 笔混合请求含 1 个 Edge 重复批次；本窗口未发现 MiMo/HuoShan 付费重复调用，跨入口同毫秒首次未缓存请求仍需并发验证。
