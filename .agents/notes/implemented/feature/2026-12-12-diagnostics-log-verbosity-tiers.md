# Agent Note: 诊断日志三档分级与差异化容量配额

Status: implemented

## Problem

诊断日志原先固定全量记录 `DEBUG/INFO/WARN/ERROR` 且使用单一配额（内存 500 条、磁盘 4 × 512 KB ≈ 2 MB）：对普通用户而言日常听书会持续产生大量无用磁盘写入；对开发者长时间听书排障而言，2 MB 磁盘与 500 条内存约 1 小时即发生轮转覆盖，容易丢掉早期的异常现场。同时，BGM 伴播、角色归属来源与首包防抖预缓冲缺少脱敏调试埋点。

## Decision

- **三档日志级别与独立容量配额（[DiagnosticsLog.kt](../../../../app/src/main/java/app/noveltts/engine/DiagnosticsLog.kt)、[SettingsStore.kt](../../../../app/src/main/java/app/noveltts/data/settings/SettingsStore.kt)）**：
  - `OFF`（关闭）：入口直接返回，0 内存条目、0 磁盘写入。
  - `BASIC`（基础，默认）：仅记录 `WARN` / `ERROR`，内存上限 300 条、磁盘最多 3 × 256 KB（~768 KB）。
  - `VERBOSE`（详细 / 开发者模式）：记录全部 `DEBUG/INFO/WARN/ERROR`，内存上限提升至 **2,000 条**、磁盘轮转提升至 **12 × 1 MB（~12 MB，可覆盖 6–8 小时连续听书）**。
- **实时切换入口（[LogPage.kt](../../../../app/src/main/java/app/noveltts/ui/log/LogPage.kt)）**：在「诊断日志」页顶部提供「关闭 / 基础 / 详细」三段芯片，切换后持久化到 `SettingsStore.logVerbosity` 并立即生效；`MainViewModel` 与 `NovelTtsService` 启动时同步加载。
- **补充脱敏详细埋点**：在 [BgmCoordinator.kt](../../../../app/src/main/java/app/noveltts/audio/BgmCoordinator.kt)（伴播来源、模式、全局×单曲实际音量）、[NovelTtsService.kt](../../../../app/src/main/java/app/noveltts/service/NovelTtsService.kt)（角色归属来源计数与替换规则命中计数）及 [SynthesisCallbackPump.kt](../../../../app/src/main/java/app/noveltts/service/SynthesisCallbackPump.kt)（首包防抖预缓冲刷出字节与等待时长）补齐脱敏 `DEBUG` 日志，绝不输出小说原文。

## Alternatives considered

- **只加一个“开启/关闭”二值开关**：无法兼顾普通用户需要保留报错现场（`WARN/ERROR`）与开发者需要长时详尽追踪（`DEBUG/INFO` + 12 MB 轮转）的矛盾。
- **所有模式统一放大到 12 MB**：会让普通用户在手机上白白占用十几 MB 调试日志并增加无谓 I/O。

## Consequences

- **收益**：普通用户默认低开销仅保留故障告警；开发者一键切到「详细」即可长时间追踪 BGM、切章音效、多音字替换、角色归属、防抖预缓冲与网络看门狗，不再因短时轮转丢失早期现场。
- **验证**：新增 [DiagnosticsLogVerbosityTest.kt](../../../../app/src/test/java/app/noveltts/engine/DiagnosticsLogVerbosityTest.kt) 覆盖三档过滤与差异化容量，并通过全量单测、`compileDebugAndroidTestKotlin`、`assembleDebug` 与 `npm run verify-notes`。
