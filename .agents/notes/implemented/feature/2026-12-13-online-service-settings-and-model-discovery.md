# Agent Note: 在线服务模型发现、误选防护与连接解耦

Status: implemented

## Problem

阶段 1 完成服务卡片精简与统一推送栈后，服务设置页仍存在三处问题：顶栏「测试并保存」将本地配置保存与联网检查强耦合；[ServiceDiscovery.fetch](../../../../app/src/main/java/app/noveltts/engine/online/ServiceDiscovery.kt) 拉取 `/models` 后直接丢弃目录，用户只能手输模型 ID、易拼错或误选纯文本/绘图/识别模型；[MimoSpeech.decodeJsonWithUsage](../../../../app/src/main/java/app/noveltts/engine/online/MimoSpeech.kt) 与 [MimoStream.decode](../../../../app/src/main/java/app/noveltts/engine/online/MimoStream.kt) 遇 HTTP 200 纯文本响应时在记账前即抛错，既吞掉已产生的 Token 用量又无法阻止整章续播持续扣费。

## Decision

落地**「连接与保存解耦 + TTS 优先分层模型选择 + 运行期首错急停与如实记账」**三层轻量化防护，不引入重型持久化验证凭证库：

### 1. 解耦顶栏「保存」与独立「测试连接」（[OnlineServicesViewModel.kt](../../../../app/src/main/java/app/noveltts/ui/online/OnlineServicesViewModel.kt)、[OnlineServicesPage.kt](../../../../app/src/main/java/app/noveltts/ui/online/OnlineServicesPage.kt)、[NovelTtsScreen.kt](../../../../app/src/main/java/app/noveltts/ui/NovelTtsScreen.kt)）

- 顶栏唯一主按钮「保存」仅做本地校验与原子提交（若本轮草稿已通过测试连接拉取到同源音色目录则顺带合并），绝不因保存自动联网或发起语音合成。
- 基本信息区提供独立「测试连接」，只对当前草稿执行只读连通性与目录检查，明确区分「连接与目录通过」与「语音合成通过」，不覆盖已保存配置；地址、目录路径、Key 变动或关闭编辑页立即取消在途请求并丢弃迟到响应。

### 2. 共享 `/models` 获取与三层模型分类（[OnlineService.kt](../../../../app/src/main/java/app/noveltts/data/online/OnlineService.kt)、[ServiceDiscovery.kt](../../../../app/src/main/java/app/noveltts/engine/online/ServiceDiscovery.kt)）

- 抽出共享只读 `ServiceDiscovery.fetchModels(endpoint, key, timeoutSec)`，沿用同来源校验、鉴权、超时与 5,000 条上限，模型留空或拼错时均可拉取并去重保留原始大小写，零音色目录请求、零合成请求。
- `OnlineModelClassifier` 统一服务于模型选择器、`OnlineService.validate()` 与运行期入口：
  1. `RECOMMENDED_TTS`：官方 `mimo-v2.5-tts` 及符合 TTS 命名规则的候选项默认置顶展示；
  2. `INCOMPATIBLE`：`-voiceclone` / `-voicedesign`、绘图（`dall-e` / `flux` / `image` 等）、向量/重排/审核（`embedding` / `rerank` / `moderation`）、识别（`whisper` / `asr` / `stt` / `transcribe`）及已知纯文本/多模态非语音 MiMo 型号在选择器中默认折叠且不可选，并在校验和 `OnlineEngineAdapter` 入口零请求硬拦；
  3. `UNKNOWN`：自建网关别名或未来新型号允许保存启用，模型输入框下方常驻温和风险提示，并在已有同源已保存 Key 时提供需用户二次确认的「试听验证（可能计费）」快捷入口，不锁死启用也不因换 Key 失效。
- `ModelPickerSheet` 使用 `AppModalBottomSheet` 提供实时搜索、手动刷新、可选模型分组与折叠的不兼容模型说明。

### 3. 运行期首错急停与如实记账（[EngineApi.kt](../../../../app/src/main/java/app/noveltts/engine/api/EngineApi.kt)、[RetryPolicy.kt](../../../../app/src/main/java/app/noveltts/engine/RetryPolicy.kt)、[MimoSpeech.kt](../../../../app/src/main/java/app/noveltts/engine/online/MimoSpeech.kt)、[MimoStream.kt](../../../../app/src/main/java/app/noveltts/engine/online/MimoStream.kt)、[OnlineEngineAdapter.kt](../../../../app/src/main/java/app/noveltts/engine/online/OnlineEngineAdapter.kt)）

- 新增致命错误码 `SynthesisError.MODEL_MISMATCH`（加入 `isFatal`，`isTransient = false`、`allowsStandby = false`）。
- `MimoSpeech.Failure` 携带 `reportedTokens` 与 `usageReported`：解析 HTTP 200 响应时先提取 `usage.total_tokens`，若响应仅含纯文本/无音频字段则抛出 `MODEL_MISMATCH`；`OnlineEngineAdapter` 捕获后先如实写入本地当日用量（未返回 `usage` 时在错误信息中明示以控制台账单为准），再立刻终止当前朗读队列——零重试、零换备用音色、零换 Key 重发，保留角色绑定与朗读进度。

## 历史决策审计与关联

- **部分被取代并互链**：[真机交互精简、开放式模型选择与识别入口收敛](2026-12-13-ui-ergonomics-and-open-model-selection.md) 取消了本篇中基于模型名称的校验与运行期硬拦截（改用多厂商可扩展的 `OnlineModelAdvisor` 软分级 +「推荐语音 / 全部模型」全可选列表），保留本篇的保存/测试解耦、只读 `/models` 与运行期 `MODEL_MISMATCH` 急停记账。
- **承接阶段 1**：[跨来源统一音色整理架构](../architecture/2026-12-13-unified-voice-curation-across-sources.md) 持有卡片精简、`SourceVoicesPage` 与草稿试听；本篇补齐服务设置连接解耦、`/models` 发现与运行期误选急停。
- **协同阶段 3**：[在线服务多 Key 调度、安全容错与额度隔离](../architecture/2026-12-13-online-service-key-rotation.md) 将 `MODEL_MISMATCH` 列入严禁换 Key 重发集合，模型目录查询自动读取草稿或当前有效 Key。
- **沿用前置约束**：[声音筛选、额度与在线参数](2026-12-02-sound-filter-budget-and-online-params.md)、[MiMo 流式合成](../architecture/2026-12-05-mimo-streaming-and-stage-timing.md) 与 [避免过度防御](../process/2026-12-02-avoid-over-defensive-issue-fixing.md)。

## Alternatives considered

- **构建「4 态模型能力机 + 持久化试合成凭证库」强制付费解锁未知模型**：会锁死未来官方新 TTS 型号与自建代理别名，且每次更换或轮询 API Key 都迫使用户重复付费验证，维护成本过高，故不采纳。
- **固定白名单模型**：无法适配兼容网关别名与未来升级型号，故不采纳。
- **不做过滤与运行期急停**：中转站百余个非语音模型极易误选，且纯文本 200 响应若不急停记账会在整章朗读中持续扣费，故不采纳。

## Verification

- `OnlineServiceTest` 验证克隆/设计/绘图/向量/识别/官方纯文本模型拦截及自定义别名放行；`MimoSpeechTest` 验证带/不带 `usage` 的 HTTP 200 纯文本响应均抛 `MODEL_MISMATCH` 并保留 `reportedTokens`；`OnlineHttpsTest` 用本地 HTTPS 模拟服务验证 `ServiceDiscovery.fetchModels`（去重、分类排序、零音色/零合成请求）、不兼容模型运行期零请求拦截，以及 HTTP 200 纯文本响应记账一次后立即中止多段合成（后续段落零请求、零重试）。
- 2026-12-13 执行 `.\gradlew.bat --console=plain :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleDebug` 全部通过（61 套件 / 445 项 JVM 单测：444 通过、1 项跳过、0 失败）。真机 UI 与 TalkBack 验收待获授权后补齐。

## Consequences

- **收益**：改名称/日限实现零网络即时保存；`/models` 检索大幅减少模型拼错与误选；即使自定义别名实际指向纯文本模型，也在第 1 段即停播并如实记录用量，防止持续扣费，同时不锁死代理别名与换 Key 场景。
- **代价与边界**：启发式不兼容词根仅覆盖明确非语音类别与官方已知非语音型号，无法在发请求前 100% 预判任意自定义别名的后端实现；若兼容网关在纯文本响应中省略 `usage`，本地仅能提示「上游未返回用量，请核对控制台账单」。
