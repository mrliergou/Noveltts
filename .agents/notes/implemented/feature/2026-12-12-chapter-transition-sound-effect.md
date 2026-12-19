# Agent Note: 章节切换自动音效与首包缓冲掩盖

Status: implemented

## Problem

长篇听书时相邻两章之间缺乏听觉分隔，且外部阅读器按段串行下发系统 TTS 请求时，新章节标题段常未命中缓存，需等待 500–800 ms 在线首包。如果在检测到章节标题时先行下发 0.3–0.6 秒的轻量音效 PCM，既能增强听书趣味性，又能与后台合成并行，掩盖新章节的首包等待；同时必须严格防止小说正文中出现“第一章的内容…”“他翻到第三章，发现…”等普通叙述句误触发。

## Decision

在三入口共用的规划与合成管线中落地「切章音效」（默认关闭）：

- **四重防误触发检测（[ChapterTitleDetector.kt](../../../../app/src/main/java/app/noveltts/domain/ChapterTitleDetector.kt)）**：纯 Kotlin 确定性规则，仅当段落同时满足：① 非对话段且不含引号；② 行首匹配 `第` + 1–7 位阿拉伯/中文数字 + `章/回/节/卷/集/幕/部` 且总长 `<= 36` 字；③ `章` 后非分隔符时不以正文叙述虚词/动词（`的/里/中/是/写/说/开始/结束…`）开头，且正文内部不含句中标点（`，/；/、/…` 或非末尾 `。/！/？`）；④ 通过 `ChapterSfx.tryAcquireCooldown()` 的 10 秒防连发冷却，才判定为章节标题。
- **内置轻量 24 kHz PCM + 自定义短音频（[ChapterSfx.kt](../../../../app/src/main/java/app/noveltts/audio/ChapterSfx.kt)）**：内置 3 款零体积 24 kHz 16-bit 单声道合成音效（`PAGE_TURN` 纸张翻页、`WIND_CHIME` 清脆风铃、`WOOD_BLOCK` 木鱼轻敲），末尾附 80 ms 静音缓冲；支持通过 SAF 导入 WAV / MP3 自定义短音频，导入时一次性解码重采样为 24 kHz 单声道 PCM 并截断至最长 3 秒，落盘至 `files/sfx/chapter.pcm`。
- **三入口一致与并行首包掩盖（[MultiSegmentSynthesizer.kt](../../../../app/src/main/java/app/noveltts/engine/MultiSegmentSynthesizer.kt)、[EntryDependencies.kt](../../../../app/src/main/java/app/noveltts/runtime/EntryDependencies.kt)、[AppPlaybackController.kt](../../../../app/src/main/java/app/noveltts/ui/AppPlaybackController.kt)）**：当请求首段命中章节标题且开关已启用时，在 `spoolAt(job, 0)` 之前立即通过 `job.started.compareAndSet(false, true)` 下发音效 PCM（应用内试听跳过），随后立即启动首段合成；应用内朗读、系统 TTS 与 HTTP 转发共享同一行为，音效不写入 `AudioCache`。
- **设置与备份（[SettingsStore.kt](../../../../app/src/main/java/app/noveltts/data/settings/SettingsStore.kt)、[BackupManager.kt](../../../../app/src/main/java/app/noveltts/data/backup/BackupManager.kt)、[SettingsPlaybackSections.kt](../../../../app/src/main/java/app/noveltts/ui/settings/SettingsPlaybackSections.kt)）**：在「设置 → 朗读行为」新增开关、音效风格选择、试听、自定义音频导入与独立音量（0–100%，默认 60%）；白名单备份 `chapterSfxEnabled`、`chapterSfxPreset`、`chapterSfxVolume`。

## Alternatives considered

- **使用独立 `MediaPlayer` / `SoundPool` 伴播**：无法混入 HTTP 转发音频，且在系统 TTS 场景下与阅读器 `AudioTrack` 启动时序难以对齐；直接作为 24 kHz PCM 拼在标题前交付可做到三入口 100% 同步且零重叠。
- **将音效文件打包进 `res/raw/`**：音频文件会增加 APK 体积且每次触发仍需解码。翻页、风铃和木鱼继续直接生成 PCM，省去素材体积。另有[四款实录混音](2026-12-15-recorded-chapter-sounds.md)为保留原录音的质感，单独接受这部分体积成本。
- **仅靠宽松正则 `第\d+章`**：极易在正文叙述与台词中误触发，必须叠加非对话、行首锚定、长度上限、叙述虚词排除与冷却守卫。

## Consequences

- **收益**：切章时三入口统一自动播放轻音效，同时在系统 TTS / 应用内朗读场景下有效掩盖新章节首包网络等待；四重守卫保障正文叙述句 0 误触发。后续[真机交互精简与开放式模型选择](2026-12-13-ui-ergonomics-and-open-model-selection.md)在「氛围与音效」中将切章音效置于背景音乐之前，并将音量范围扩展至 `0–200%`（含 16-bit 饱和限幅与 `±5%` 精调）。
- **代价与边界**：极少数无空格且首字恰为常见动词的标题变体会按“宁漏勿误”原则跳过；若外部阅读器自身已开启翻页音效，用户只需保持本功能默认关闭即可避免双重提示音。
- **验证**：新增 [ChapterTitleDetectorTest.kt](../../../../app/src/test/java/app/noveltts/domain/ChapterTitleDetectorTest.kt) 与 [ChapterSfxTest.kt](../../../../app/src/test/java/app/noveltts/audio/ChapterSfxTest.kt)，并通过全量 JVM 单测、`compileDebugAndroidTestKotlin`、`assembleDebug` 与 `npm run verify-notes`。
