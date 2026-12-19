# 内置切章音效的录音来源

四款实录混音使用 Freesound 的公开预览音频，经 Openverse 检索。2026-12-15 核对了下表 11 段录音的 Freesound 详情页，均标注 [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/)。曲名描述混音后的场景。戏台和惊堂木共用两段木块录音。

## 成品

下表链接到应用内置的 WAV。原始录音经过选段、分层、调速、均衡、混响和峰值控制，导出为 24 kHz、16 位单声道 PCM。时长不含播放时追加的 80 毫秒静音。

| 预设与文件 | 时长 | 编排与 Freesound 编号 |
| --- | ---: | --- |
| [钢琴落幕](../app/src/main/resources/chapter_sfx/piano_finale.wav) | 2.96 秒 | 将钢琴单音 508800 重新定调，叠入低音和弦 488789 |
| [旧日书店](../app/src/main/resources/chapter_sfx/old_bookshop.wav) | 2.87 秒 | 门闩 481789、门轴 219492，接店门铃 494565 的两次摆动 |
| [戏台散场](../app/src/main/resources/chapter_sfx/stage_curtain.wav) | 2.91 秒 | 木块 218460、218461 引场，铜锣 245877 收尾 |
| [说书惊堂木](../app/src/main/resources/chapter_sfx/storyteller_block.wav) | 2.51 秒 | 木料滑动 560349、叩木 369710、木块 218460 和 218461，叠加撞击低响 529396 |

## 原始录音

| 编号 | 作者 | Freesound 原页 |
| --- | --- | --- |
| 508800 | owstu | [Piano Single Note.wav](https://freesound.org/people/owstu/sounds/508800/) |
| 488789 | PhonosUPF | [piano chord](https://freesound.org/people/PhonosUPF/sounds/488789/) |
| 481789 | Crinkem | [Metallic latch release.wav](https://freesound.org/people/Crinkem/sounds/481789/) |
| 219492 | JarredGibb | [Door - Creak 02.wav](https://freesound.org/people/JarredGibb/sounds/219492/) |
| 494565 | 775noise | [Shop door bell.wav](https://freesound.org/people/775noise/sounds/494565/) |
| 218460 | thomasjaunism | [Wood block hit](https://freesound.org/people/thomasjaunism/sounds/218460/) |
| 218461 | thomasjaunism | [wood block](https://freesound.org/people/thomasjaunism/sounds/218461/) |
| 245877 | thma | [gong hit middle close.wav](https://freesound.org/people/thma/sounds/245877/) |
| 560349 | Pipelenisf | [Hand and wood (sliding).wav](https://freesound.org/people/Pipelenisf/sounds/560349/) |
| 369710 | Mrguff | [Wood Knock](https://freesound.org/people/Mrguff/sounds/369710/) |
| 529396 | bouncyballblue | [thump_thud_slam_fist_heavy.wav](https://freesound.org/people/bouncyballblue/sounds/529396/) |

纸张翻页、清脆风铃、木鱼轻敲由 [ChapterSfx](../app/src/main/java/app/noveltts/audio/ChapterSfx.kt) 生成，不使用外部录音。
