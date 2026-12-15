# Agent Note: 在线服务多 Key 调度、安全容错与额度隔离

Status: implemented

## Problem

单独立在线服务仅关联一份凭据时，长篇听书或高频请求极易触及上游 RPM/TPM 限流（HTTP 429）或单账号日额触顶；复制多个服务又会分裂 `noveltts:<serviceId>:...` 音色 ID、破坏既有角色绑定。而在实现多 Key 时，若单个 Key 触发 429 就冻结整个服务会抵消多账号分流价值；反之，若对超时或 5xx 盲目换 Key 重发又会导致重复扣费。

## Decision

在单个 `OnlineService` 内支持最多 `10` 个加密 API Key 池，保持服务 ID 与 `noveltts:` 音色身份不变，落地**单 Key 独立冷却 + 确定未计费前拒安全转移 + 双层用量与轻量内存并发保护**：

### 1. 数据结构、槽位隔离与旧配置零迁移兼容（[OnlineService.kt](../../../../app/src/main/java/app/noveltts/data/online/OnlineService.kt)、[OnlineAccounts.kt](../../../../app/src/main/java/app/noveltts/data/voicepack/OnlineAccounts.kt)、[SavedServiceKey.kt](../../../../app/src/main/java/app/noveltts/data/online/SavedServiceKey.kt)）

- `OnlineService` 新增向后兼容可选字段 `keyStrategy`（`ROUND_ROBIN` 默认 / `FAILOVER` / `FIXED`）、`fixedKeyId` 与 `keySlots: List<ServiceKeySlot>`（每项含 `id`、`label`、`enabled`、`dailyCharLimit`、`dailyTokenLimit`、`minBalance`，上限 10 项）。旧配置缺少 `keySlots` 时自动视为单一项 `ServiceKeySlot.DEFAULT_ID = "default"`。
- 加密凭据沿用 `SecretStore` 与 [凭据恢复事务](../bug-fix/2026-12-01-online-service-credential-recovery.md)（`OnlineAccounts.withKeyMutations` 单事务原子更新并清理已删/跨来源槽位），槽位格式 `"$serviceId|$auth|$origin|$keyId"`；`DEFAULT_ID` 只读回落兼容旧槽位 `"$serviceId|$auth|$origin"`，读取旧配置不重加密。备份、日志与 `SavedStateHandle` 均不含明文；`SavedKeyIdentity` 扩展 `keyId` 使所有槽位沿用既有遮罩查看与敏感剪贴板规则。
- `VoiceRegistry` 改用 `OnlineAccounts.servicePoolStamp(service)`（已启用且有密文的槽位集合摘要），日常轮询游标推进不击穿音色目录；在途请求按选定槽位的 `isSlotCurrent` 校验，更换/停用/删除该槽位即终止对应流式交付，正常轮转绝不中断前一请求。

### 2. 三入口共用调度、单 Key 冷却与安全故障转移（[ServiceKeyScheduler.kt](../../../../app/src/main/java/app/noveltts/data/online/ServiceKeyScheduler.kt)、[OnlineEngineAdapter.kt](../../../../app/src/main/java/app/noveltts/engine/online/OnlineEngineAdapter.kt)）

- 应用内朗读、系统 TTS 与 HTTP 转发在 `OnlineEngineAdapter` 共用 `StoreKeyPoolSession` → `ServiceKeyScheduler.shared`：先检查服务启用与服务总日限，再按策略选出健康项（跳过停用、缺凭据、401 失效、402 耗尽、单 Key 冷却或单项触顶的条目）。
- **单 Key 独立冷却**：收到 HTTP `429` 仅冷却当前 Key（尊重 `Retry-After` 并夹在 `1..120s`，缺失时退避 `5s → 15s → 30s` 封顶 `60s`，成功后清零退避阶数）；仅当全部启用 Key 同时冷却时自然停播并提示最短等待秒数。
- **严格安全故障转移边界**：仅在 `strategy != FIXED`、未超单段上限（`MAX_PRE_BILLING_FAILOVER = 2`）且遇到确定未执行计费的前置拒收（`HTTP 401`、`HTTP 402`、`HTTP 429`）时立即切换至下一个健康 Key 完成当前段；对超时、`IOException`、`HTTP 5xx`、`MODEL_MISMATCH` 及首音 PCM 交付之后的任何中断**严禁换 Key 重发**。

### 3. 双层用量、轻量内存并发防超发与渐进式界面（[OnlineUsageGuard.kt](../../../../app/src/main/java/app/noveltts/data/online/OnlineUsageGuard.kt)、[OnlineServicesViewModel.kt](../../../../app/src/main/java/app/noveltts/ui/online/OnlineServicesViewModel.kt)、[OnlineServicesPage.kt](../../../../app/src/main/java/app/noveltts/ui/online/OnlineServicesPage.kt)）

- `OnlineUsageStore` 同步按服务总账 + `keys[keyId]` 分账按自然日记账：删除、停用或单独清零某个 Key 不抹除服务总账；`OnlineBudgetGuard` 按 `(serviceId, keyId)` 隔离余额缓存，并在内存中用 `beginInFlight` / `endInFlight`（`try / finally` 释放）计数在途字数防并发超限，无落盘预留锁负担。
- `OnlineServiceItem` 显示真实已配置 Key 数与多 Key 策略简称；`ServiceEditorPage` 采用渐进披露——仅 1 个 Key 时保持极简视图并提供「＋ 添加备用 / 轮询 Key」，≥ 2 个 Key 时自动展开策略分段、逐项实时健康徽标（正常 / 冷却中 / 鉴权失效 / 额度不足 / 已停用）、单项用量/余额/清零/排序/删除及服务总用量与总上限。

## 历史决策审计与关联

- **扩展并互链**：[已保存 Key 管理](../feature/2026-12-01-saved-api-key-management.md)、[凭据恢复事务](../bug-fix/2026-12-01-online-service-credential-recovery.md) 与 [声音筛选、额度与在线参数](../feature/2026-12-02-sound-filter-budget-and-online-params.md)。
- **协同阶段 2**：[模型发现、误选防护与连接解耦](../feature/2026-12-13-online-service-settings-and-model-discovery.md) 的 `MODEL_MISMATCH` 不触发换 Key 重发。

## Alternatives considered

- **429 暂停整个服务且 401/402/429 一律不换 Key**：主流网关 429 不标明限流粒度，会因单 Key 限流冻死全部账号并让听书在中途断播，故不采纳。
- **对超时/5xx 也换 Key 重试**：上游可能已生成计费，存在双倍扣费风险，故仅对确定前置拒绝 401/402/429 放行有界切换。
- **引入落盘 2PC 并发字符预留**：在全进程最大 2 路并发场景下过重且有崩溃残锁风险，改用内存 `try/finally` 在途计数替代。
- **每个 Key 复制一套独立服务**：导致音色 ID 与人物绑定分裂，故不采纳。

## Verification

- `OnlineServiceTest` 验证多 Key 元数据 JSON 与备份往返（零明文）、旧单 Key 缺省映射到 `default` 及 10 项上限/非法 `fixedKeyId` 拦截；`SavedServiceKeyTest` 验证既有凭据遮罩读取契约零退化；`OnlineUsageGuardTest` 验证 `ROUND_ROBIN` / `FAILOVER` / `FIXED`、单 Key 429 冷却不冻住其余 Key、全员冷却自然停播、双层用量与单 Key 清零保留服务总账、内存 `inFlightChars` 拦截与释放；`OnlineHttpsTest` 用本地 HTTPS 模拟服务验证 429/401 自动切至健康 Key 完成当前段并记账至实际 Key、HTTP 500 严格零换 Key 重发。
- 2026-12-13 执行 `.\gradlew.bat --console=plain :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleDebug` 全部通过（61 套件 / 445 项 JVM 单测：444 通过、1 项跳过、0 失败）。真机多 Key 交互与实网测试待获授权后补齐。

## Consequences

- **收益**：用户可在不改动角色绑定的前提下配置多 Key 轮询/备用降压，单个 Key 触发限流或失效时自动平滑切换不断播，同时严格守住零重复扣费、零明文外泄与单 Key 用户零视觉干扰。
- **代价与边界**：同一上游账号下的多个 Key 可能共享平台配额（界面已明示说明，全部冷却时自然停播）；单 Key 实时健康状态为进程内运行态，重启应用或更换对应 Key 后自动复位。
