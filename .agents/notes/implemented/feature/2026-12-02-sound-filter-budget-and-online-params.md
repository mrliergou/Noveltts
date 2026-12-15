# Agent Note: 声音入口筛选优化、在线服务额度保护与语速参数增强

Status: implemented

## Problem

日常使用反馈暴露了声音管理与在线服务链路的三处实际痛点：

1. **语音包与在线服务的层级辨识度低、声音池筛选繁琐**：`SoundsPage` 顶部切换「语音包 / 在线服务」复用了普通的 `FilterChipRow`，与页面内次级筛选标签外观一致；`VoiceFilterControls` 与声音池中的来源选择仅是一个普通 `OutlinedButton`，弹窗内语音包和在线服务混排，细节筛选多层折叠。
2. **在线服务入口文案受限且缺少消费保护**：`OnlineServicesPage` 主按钮与新建标题写死为「添加 MiMo 服务」；在线服务缺少本机额度感知与止损手段，长时间朗读存在意外过度消费风险。
3. **在线服务音色参数过少且全局语速对 MiMo 不生效**：`OnlineServicesPage.VoiceEditor` 仅有文本风格指令与音量滑块；`MimoSpeech` 构造请求时未使用 `request.rate` / `request.pitch`，且播放端 `AudioTrack` 原速写入 PCM，导致工作台全局语速与角色倍率对 MiMo 不生效。

2026-12-02 核对 MiMo 开放平台官方文档确认协议边界：
- 普通 API Key（`sk-`）支持 `GET https://api.xiaomimimo.com/v1/platform/balance` 返回账号级可用余额（币种、现金、赠金、冻结与总可用），单次 TTS 响应返回 `usage.total_tokens`；
- `mimo-v2.5-tts` 当前处于限时免费且未公布收费单价，客户端无法按单 Key 精准折算金额，也无法在免费期内通过余额变化观测消耗；
- `mimo-v2.5-tts` 请求体不包含数值型 `speed`、`pitch`、`temperature` 字段，服务端仅通过 `user` 自然语言指令控制语气与情绪。

## Decision

[在线朗读提速](../architecture/2026-12-04-online-speech-latency.md)已实施同声短批次与系统 TTS 请求内预取，[官方 MiMo 流式](../architecture/2026-12-05-mimo-streaming-and-stage-timing.md)进一步实现增量交付，保留本篇的最终语速、用量与额度边界；本篇原整段处理的验证不扩大为流式证据。

### 1. 声音页主切换、来源筛选与通用入口文案

- `SoundsPage` 顶部使用充满宽度的 `SingleChoiceSegmentedButtonRow`（选中态采用青绿主色并显示语音包与在线服务数量），与页面内次级筛选芯片明确分层。
- `VoiceFilters` 增加向后兼容的 `sourceKind: VoiceSourceKind`（`ALL` / `PACK` / `SERVICE`），旧偏好缺失该字段时默认 `ALL`。切换 `sourceKind` 时自动清理不匹配的旧 `source`（切到「在线服务」同时复位离线连接筛选，避免假空列表）。
- `VoiceFilterControls` 将「全部 / 语音包 / 在线服务」分段切换前置，下方通过「指定来源」列表行打开分区选择弹层。[联网筛选](2026-12-01-shared-voice-filters.md)独立显示「全部 / 离线 / 在线」。仅收藏、细节筛选与清空筛选保留在下一行，折叠时用可点叉清除的 `InputChip` 呈现费用、语言和性别条件。
- `OnlineServicesPage` 主按钮与新建页标题使用「添加在线服务」，页面顶部说明当前已接入协议为小米 MiMo，不为未实现协议留可用按钮。

### 2. 三入口一致的本地无变调 PCM 变速与语音包/在线服务独立调节

- 新增纯 Kotlin 24 kHz 单声道 PCM16 时域处理器 [PcmSpeedProcessor](../../../../app/src/main/java/app/noveltts/engine/online/PcmSpeedProcessor.kt)（标准自然延续模板 WSOLA 波形相似叠加变速），`rate` 在 `0.99..1.01` 内时零拷贝原样返回；按步执行 `checkActive()` 响应取消与超时，并遵守 `AudioBudget.NORMALIZED_PCM`。
- `OnlineEngineAdapter` 对 MiMo 以及未在请求模板消费 `{rate}` 的在线 HTTP 语音包，在解码归一化为 24 kHz PCM 后仅应用本地无变调变速（`pitch` 固定 `1f`，不对大模型或不支持服务端音调的在线人声执行破坏共振峰的采样率变调，避免全局音调滑块偏离 `25` 时声音变尖失真）。应用内朗读、Android 系统 TTS 与 HTTP 转发共用 `MultiSegmentSynthesizer → EngineManager → OnlineEngineAdapter`，三入口天然一致生效。
- `SettingsStore` 的 `packSpeedMultiplier` 与 `onlineServiceSpeedMultiplier`（范围 `0.5f..2.0f`，默认 `1.0f`）由 `VoiceRegistry` 分别折入语音包与在线服务音色的 `defaultSpeed`，三入口共用来源倍率，不改变既有 `BackupSettings` 白名单投影。工作台呈现由[朗读操作与界面契约](2026-12-05-reading-controls-and-ui-contract.md)部分取代：显示实际倍率/百分比、有效滑块范围和恢复原声，来源滑块松手保存。工作台基础倍率不覆盖系统 TTS / HTTP 的调用方请求。
- `ServiceVoice` 新增向后兼容可选字段 `speed`（`0.25f..4f`）及保留兼容的 `pitch`（`0.25f..2f`），旧 JSON 缺失时默认 `1f`；`VoiceEditorPage` 提供默认语速滑块、音量滑块与 5 组常用风格指令快捷预设芯片（不暴露会导致失真的本地变调滑块）。语音包音色继续由 `VoiceOverrideEditor` 独立配置。

### 3. 余额查询与单 Key 服务的用量停播

原「单 Key」按服务 ID 汇总计量；后续[在线服务多 Key 调度](../architecture/2026-12-13-online-service-key-rotation.md)已扩展为「服务总量 + 单 Key 分账」双层日限、单 Key 余额隔离与轻量内存并发保护，保留本篇既有保底停播与旧配置缺省兼容。

- `OnlineService` 新增向后兼容可选字段 `minBalance`（账号保底余额）、`dailyCharLimit`（单 Key 每日字符上限）与 `dailyTokenLimit`（单 Key 每日 Token 上限），旧配置与备份默认不限制。
- [MimoBalanceClient](../../../../app/src/main/java/app/noveltts/data/online/OnlineUsageGuard.kt) 复用现有加密凭据与同来源校验，请求 `GET <origin>/v1/platform/balance` 解析账号余额并在 `OnlineServicesPage` 服务卡片按需展示（带刷新时间）；若目标服务返回 404/405/501 或非官方地址，明确提示不支持余额接口并引导设置单 Key 每日使用上限。
- [OnlineUsageStore](../../../../app/src/main/java/app/noveltts/data/online/OnlineUsageGuard.kt) 在 `files/config/online-usage.json` 按服务 ID 与自然日累计字符数和响应 `usage.total_tokens`（不存正文或 Key，不进应用备份），提供手动清零入口。
- [OnlineBudgetGuard](../../../../app/src/main/java/app/noveltts/data/online/OnlineUsageGuard.kt) 在 `OnlineEngineAdapter` 发起在线服务合成前执行检查：触发单 Key 每日字符/Token 上限，或账号可用余额低于保底阈值（启动前检查并按 3 分钟 / 10 次请求间隔复查）时，以 `SynthesisError.SERVICE_ACCESS` 停止后续新段合成并给出明确原因，三入口均受保护。

## Related decisions

- [共享来源筛选](2026-12-01-shared-voice-filters.md)部分重叠：保留其来源稳定 ID、共享偏好文件、限定包局部范围与声音池 64 项规则，扩展 `sourceKind` 与分区来源弹窗；双方互链。
- [声音入口与费用说明](2026-12-01-sound-entry-and-cost-guidance.md)部分重叠：保留其静态公开费用政策表，补充官方 MiMo 按需余额查询与单 Key 本地用量停播；双方互链。
- [已保存 Key 管理](2026-12-01-saved-api-key-management.md)部分重叠：余额查询复用现有 `OnlineAccounts` 加密存储与同来源校验，不向日志或 UI 泄露 Key。
- [禁止过度防御式问题修复](../process/2026-12-02-avoid-over-defensive-issue-fixing.md)约束验收边界：完成针对改动面的编译与全量 JVM 回归，实际手机 UI 手感、真机余额查询与变速听感由用户装包后日常使用核验。
- [音色与角色规则边界](../architecture/2026-12-02-voice-and-role-rule-boundaries.md)部分重叠：共同面向清晰可控的听书配置，该篇统一三入口旁白归属并隔离书籍与全局角色；双方互链。

## Alternatives considered

- **用自然语言风格指令替代全局语速滑块**：无需本地音频处理；但大模型对精确数值倍速遵循度不稳定、跨段语速易漂移且会让缓存失效。因此自然语言只做风格预设，精确语速/音调交给本地 PCM 处理。
- **仅在应用内 `AudioTrack.setPlaybackParams` 变速**：实现最轻且复用系统时间拉伸；但 Android 系统 TTS 与 HTTP 转发无法生效，违背三入口一致要求，故采用纯 Kotlin PCM 变速。
- **每句合成前都查一次云端余额**：响应最及时；但会使每段请求数翻倍并拖慢首音，且云端结算本身有延迟仍不能精确到分，故采用按间隔复查余额加本地单 Key 字符/Token 熔断的组合。
- **只在服务卡片展示静态费用提示、不接余额也不加本地上限**：零协议维护成本；但无法满足用户查看可用余额和防长时间朗读超支的需求，故对官方 MiMo 接入余额查询并对所有服务提供单 Key 本地每日上限。

## Verification

- 2026-12-02 执行 `:app:compileDebugKotlin :app:testDebugUnitTest` 通过：**81 套件 / 633 项 JVM 测试全部通过**（0 失败、0 错误、0 跳过）。
- 覆盖新增与更新测试：`VoiceFiltersTest`（`sourceKind` 过滤、不匹配来源清理与编码兼容）、`PcmSpeedProcessorTest`（1.0x 零拷贝、2.0x/0.5x 时长比例、独立变调、短帧安全与取消传播）、`OnlineHttpsTest`（TLS MiMo 合成应用 `rate=1.5f` 输出按比例缩放）、`OnlineServiceTest`（`ServiceVoice.speed/pitch` 向后兼容）、`OnlineUsageGuardTest`（MiMo 余额 JSON 解析、保底余额停播、单 Key 日字符/Token 上限停播、跨日归零与新字段向后兼容），以及全量既有备份、规则、归属与合成回归。
- 2026-12-02 在 Xiaomi M2102J2SC / Android 13 保留数据安装最新 Debug APK（核对本地包与设备 `base.apk` 摘要一致），通过 `UiProbe` 无障碍节点（零截图）验证：工作台「语音包语速倍率 / 在线服务语速倍率」独立控制、声音页顶部 `SingleChoiceSegmentedButtonRow` 分段切换、声音池「全部 / 语音包 / 在线服务」分段、分组来源弹窗、细节筛选展开与折叠 `InputChip` 一键清除、在线服务通用入口文案与「额度与防过度消费保护」区域，以及官方 MiMo `/v1/platform/balance` 实网查询与今日单 Key 字符/Token 累计显示（真实凭据保持遮罩，不记录余额或凭据明文）。
- 未覆盖范围：极端倍速（`0.25x` / `4.0x`）主观听感与真实账号触达保底停播现场交由用户日常使用反馈（熔断逻辑由 `OnlineUsageGuardTest` 覆盖）。

## Consequences

官方 MiMo 的连续增量变速、播放和阶段诊断由[流式实施笔记](../architecture/2026-12-05-mimo-streaming-and-stage-timing.md)扩展；本篇的数值语速、原声音调、音量及账号额度边界继续适用，兼容地址保留整段处理。

**收益**：声音页与声音池能一眼区分语音包与在线服务并快速筛查；全局语速与语音包/在线服务独立倍率在应用内、系统 TTS、HTTP 三入口全部生效；官方 MiMo 可按需查看余额并设保底停播，所有在线服务均有单 Key 本地每日上限防超用。

**代价与边界**：纯 Kotlin WSOLA 变速在极端倍速（如接近 `0.25x` 或 `4.0x`）下可能比系统原生音频引擎略带轻微颗粒感，若真机听感需进一步优化可调窗口参数或再评估平台加速；云端余额受结算延迟与多端共用同一 Key 影响，只作保底参考，不能替代官方账单精确计费；新增字段均保持向后兼容，旧版本重写配置文件时可能丢弃新增可选字段。
