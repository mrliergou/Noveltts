# Agent Note: 诊断日志三档分级与差异化容量配额

Status: implemented

## Problem

诊断日志原先固定全量记录 `DEBUG/INFO/WARN/ERROR` 且使用单一配额（内存 500 条、磁盘 4 × 512 KB ≈ 2 MB）：对普通用户而言日常听书会持续产生大量无用磁盘写入；对开发者长时间听书排障而言，2 MB 磁盘与 500 条内存约 1 小时即发生轮转覆盖，容易丢掉早期的异常现场。同时，BGM 伴播、角色归属来源与首包防抖预缓冲缺少脱敏调试埋点。

## Decision

- **三档日志级别与实时窗口**。磁盘配额与历史读取由[按容量保留与分页浏览](2026-12-17-diagnostics-byte-budget-and-history.md)接管。
  - `OFF`（关闭）：入口直接返回，0 内存条目、0 磁盘写入。
  - `BASIC`（基础，默认）仅记录 `WARN` / `ERROR`，实时窗口上限 300 条。
  - `VERBOSE`（详细）记录全部 `DEBUG/INFO/WARN/ERROR`，实时窗口上限 2,000 条。
- **实时切换入口**。[日志页](../../../../app/src/main/java/app/noveltts/ui/log/LogPage.kt)在「记录设置」下平铺「关闭 / 基础 / 详细」。`MainViewModel` 负责持久化并立即更新日志器与设置首页。基础和详细共用已选上限，关闭保留历史文件。模式只控制新事件，切换到基础时窗口内仍可能保留此前的详细日志。见[记录设置与分享范围](2026-12-28-log-settings-discoverability-and-capacity-label.md)。
- **补充脱敏详细埋点**：在 [BgmCoordinator.kt](../../../../app/src/main/java/app/noveltts/audio/BgmCoordinator.kt)（伴播来源、模式、全局×单曲实际音量）、[NovelTtsService.kt](../../../../app/src/main/java/app/noveltts/service/NovelTtsService.kt)（角色归属来源计数与替换规则命中计数）及 [SynthesisCallbackPump.kt](../../../../app/src/main/java/app/noveltts/service/SynthesisCallbackPump.kt)（首包防抖预缓冲刷出字节与等待时长）补齐脱敏 `DEBUG` 日志，绝不输出小说原文。
- **归属统计只用枚举**：`NovelTtsService` 通过 `DiagnosticsLog.attributionSummary` 按 `AttributionKind + Confidence` 计数，形如 `LEAD_IN(HIGH=2, LOW=1)`，消息为「角色归属统计」。不同原文依据归入同一个计数；`Attribution.evidence` 仍供界面解释使用，不进入日志字符串。
- **旧版归属明细隔离**：[DiagnosticsLog.kt](../../../../app/src/main/java/app/noveltts/engine/DiagnosticsLog.kt) 在写入前和历史解码时，对 `PIPELINE` 类且消息以「角色归属明细」结尾的记录隐藏整个 detail。该记录可能被 300 字上限截断且原文可含任意分隔符，不从旧字符串解析统计。原 JSONL 保留，应用读取时替换为固定提示；历史恢复、分页、BASIC/OFF 下历史导出均经过同一解码入口。
- **复制与导出**。`LogPage.writeLogs` 统一隐藏旧明细，保留时间、请求 ID、级别、类别及其他事件。复制标记敏感，历史只复制当前页，导出范围跨页时先确认。界面提示分享前检查内容。旧 JSONL 原件仍可能含正文，外部读取原件不经过这层过滤。详见[查看与导出](2026-12-28-log-settings-discoverability-and-capacity-label.md#查看与导出)。
- **缓存来源直接展示**：`MultiSegmentSynthesizer` 的既有「已输出」关键日志在 detail 首项区分「缓存 / 合成」，另有详细级别的「缓存命中」记录。`LogEntry.displayMessage` 将已有来源追加到列表标题，显示「已输出 · NovelTTS 缓存」或「已输出 · 合成」，旧日志同样适用；未知来源保留原文。此展示不新增日志、正文、音频文件或磁盘字段，不改变分级与容量，复制/导出保留原始 message/detail。它只表示本应用音频交付的来源，不能证明阅读器此刻的播放位置或缓存状态，通知边界见[三入口通知](2026-12-14-stateful-icon-cues-and-live-notifications.md)。

## Alternatives considered

- **只加一个“开启/关闭”二值开关**：无法兼顾普通用户需要保留报错现场（`WARN/ERROR`）与开发者需要长时详尽追踪（`DEBUG/INFO` + 12 MB 轮转）的矛盾。
- **所有模式统一放大到 12 MB**：会让普通用户在手机上白白占用十几 MB 调试日志并增加无谓 I/O。
- **仅停止写入新的原文**：改动最少，但升级后历史恢复与导出仍会暴露旧记录，因此必须覆盖历史读取和共享导出。
- **用正则只替换旧 detail 中的 evidence 值**：能保留原始计数，但数据类字符串没有转义协议，原文含括号/分隔符或被截断时无法可靠划界，故整段隐藏。
- **升级时重写或删除旧日志**：能消除磁盘旧原文，但增加跨文件迁移与原始取证丢失风险；当前按既有保留策略读取时隔离，由用户自行清空历史。
- **再追加逐段缓存来源日志**：可以直接搜索新事件，但已有「已输出」记录包含来源，重复采集会增加写入并缩短相同容量下的保留时段；采用展示层提取已有字段即可。

## Consequences

- **收益**：普通用户默认低开销仅保留故障告警；开发者一键切到「详细」即可长时间追踪 BGM、切章音效、多音字替换、角色归属、防抖预缓冲与网络看门狗，不再因短时轮转丢失早期现场。
- **验证**：新增 [DiagnosticsLogVerbosityTest.kt](../../../../app/src/test/java/app/noveltts/engine/DiagnosticsLogVerbosityTest.kt) 覆盖三档过滤与差异化容量，并通过全量单测、`compileDebugAndroidTestKotlin`、`assembleDebug` 与 `npm run verify-notes`。缓存来源展示复用 `LogMessageTest` 的导出回归，核对缓存/合成可见、未知来源保持原文以及显示处理不改动导出的原始消息与详情；与 `NotificationFormatterTest` 共 2 套件 / 12 项定点回归全部通过，显示调整尚未打包安装。
- **隐私回归**：[DiagnosticsLogTest.kt](../../../../app/src/test/java/app/noveltts/engine/DiagnosticsLogTest.kt) 使用唯一标记覆盖新归属统计的内存/落盘/导出、旧记录完整/截断/含分隔符的写入隔离、历史恢复/分页/导出和原文件保留；[LogMessageTest.kt](../../../../app/src/test/java/app/noveltts/ui/log/LogMessageTest.kt) 覆盖复制与文件导出共用入口，核对原始事件名、普通记录与新统计保留。与保活观测同批通过完整 JVM 回归（71 套件 / 570 项，569 通过、1 项既有本机替换评估跳过、0 失败、0 错误）、`compileDebugAndroidTestKotlin`、`assembleBeta` 和笔记校验，生成 `1.3.1-beta.16 / code 35` 本地测试包。
- **代价与交付边界**：旧明细不再展示其不可靠的统计值，旧文件仍可能包含原文；此修复只覆盖 I-027 的归属明细触发路径，不宣称任意第三方异常文本均无隐私内容。[beta.15 日志审计](../testing/2026-12-27-beta15-audit-open-risks.md)的现场结论保留。beta.16 已在备份日志与配置后覆盖安装至一加 PJX110，安装后 APK 哈希匹配、20 份配置/偏好及启动后摘要均一致；真实系统 TTS 输入、界面归属依据与历史复制/导出仍待原机验收。
