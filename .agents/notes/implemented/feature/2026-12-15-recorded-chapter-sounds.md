# Agent Note: 切章音效保留四款实录混音

Status: implemented

## Problem

合成版钢琴、木块和门铃听起来偏电子。用户试听后选定四段实录混音，希望随时切换。自定义音频只存一首，每次换曲都得重新导入，还会覆盖自己的音效。

## Decision

沿用[章节切换自动音效](2026-12-12-chapter-transition-sound-effect.md)的触发规则、三入口输出和自定义音频。原三款仍由代码生成，默认关闭，初始选择仍为纸张翻页。仅钢琴落幕、旧日书店、戏台散场、说书惊堂木随应用分发 WAV，录音作者、原页和混音对应关系见[来源清单](../../../../docs/CHAPTER_SFX_SOURCES.md)。

[ChapterSfx](../../../../app/src/main/java/app/noveltts/audio/ChapterSfx.kt) 用预设枚举名的小写形式定位 `/chapter_sfx/<name>.wav`。试听和切章时仅加载所选的一首，音量为零时跳过读取。复用 `OnlineWav` 读取原始 PCM，再统一应用音量和 80 毫秒静音。读取失败记录警告并临时播放翻页声，保留用户选择，正文照常合成。

## Alternatives considered

- 纯合成无需打包录音，但无法保留试听中选定的琴弦余音和不同物件的碰撞声。
- 使用 Android 的 `res/raw` 可在编译时检查资源 ID，但需要给共用的加载路径传入资源读取器。类路径资源让 JVM 测试与 Android 使用同一份 WAV，代价是需要验证文件名和实际打包结果。

## Consequences

四个文件合计 540,176 字节，不设常驻音频缓存。每次播放需读取一份 WAV，标题前增加 2.51–2.96 秒音效和 80 毫秒间隔。枚举名也用于备份，变更时须同时考虑旧设置和文件路径。

[ChapterSfxTest](../../../../app/src/test/java/app/noveltts/audio/ChapterSfxTest.kt) 对照四份试听原件的 PCM 摘要检查内容、音量和尾部静音。[BackupManagerTest](../../../../app/src/test/java/app/noveltts/data/backup/BackupManagerTest.kt) 校验预设名称往返和未知值回退。运行 `:app:testDebugUnitTest :app:assembleDebug` 后核对 APK 中的四个 WAV 与试听原件的 SHA-256。真机听感仍需实测。
