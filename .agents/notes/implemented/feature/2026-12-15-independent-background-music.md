# Agent Note: 背景音乐独立播放与关闭转发联动

Status: implemented

## Problem

阅读器可以提前下载人声，也可以播放缓存时完全不请求合成。用请求推测听书时间会让配乐提前响起或中途停止。用户希望自己掌握音乐的启停，同时保留已有歌单，避免为配乐维护阅读器分支。

## Decision

在「氛围与音效」打开独立播放即开始播歌。暂停保留选曲，默认继续时从该曲开头淡入。「记住暂停位置」由用户主动开启，避免睡前突然接上曲目中段的强音。暂停期间仍由用户控制音乐，应用朗读、系统 TTS 的新请求和停止回调都不能抢回控制。结束独立播放恢复原来的自动伴播偏好。保存「记住暂停位置」（`bgmRememberPosition`，默认关）和「关闭转发时停止音乐」（默认开）两项偏好，进程重建不自行播放。

[BgmCoordinator](../../../../app/src/main/java/app/noveltts/audio/BgmCoordinator.kt) 让独立播放与原伴播共用同一队列与播放器。切换到手动时清除系统 TTS 的预计播放时间。开启位置记忆后，同曲暂停由 [BgmPlayer](../../../../app/src/main/java/app/noveltts/audio/BgmPlayer.kt) 保留播放器，淡出时取消暂停会反向淡入。关闭记忆、切歌或结束时释放原曲，即使在淡出期间立即继续也重新准备音频。设置页和通知调用同一控制入口。旧回调按播放器实例与播放代次过滤。

独立播放与转发共用 [ForwardForegroundService](../../../../app/src/main/java/app/noveltts/service/ForwardForegroundService.kt) 的一张通知。只播音乐时不启用监听。设置页和通知明确关闭已运行的转发且成功后，才按选项 `bgmStopWithForward` 结束独立播放。改端口、失败回退和纯粹保存参数均不触发。通知去掉成功合成请求计数，因为预合成和缓存使它无法代表已听句数。独立播放期间显示歌曲和暂停状态，锁屏公开版本不含曲名和正文。

### 来电时的朗读与独立音乐

来电时由「阅读」控制人声暂停和恢复。NovelTTS 暂不申请电话状态权限、不增加来电保护开关，也不因来电主动关闭 HTTP 监听或取消合成。只有真机确认独立音乐干扰通话时，再评估音乐暂停方案。

以下依据本机「阅读」`legado-with-MD3` 源码，未验证真实来电，参见[设备测试边界](../testing/2026-12-01-device-pressure-and-playback-boundaries.md)。

- `BaseReadAloudService` 默认响应音频焦点丢失。因暂时失去焦点而暂停时，重新获得焦点后可恢复。若开启「忽略音频焦点」，来电暂停依赖「来电期间暂停朗读」和「阅读」的电话状态权限。
- 系统 TTS 模式下，`TTSReadAloudService.pauseReadAloud` 调用 `playStop` 停止当前朗读。HTTP 模式下，`HttpReadAloudService.pauseReadAloud` 暂停播放器，但没有取消当前下载和后续章节预合成。转发每次请求使用一条短连接，暂停后仍可能收到新请求，已提交的合成也可能继续，付费音色可能产生费用。
- 独立音乐收不到阅读器的暂停信号。通话中是否还能听到音乐，需要在具体设备上核实。

## 关联决策

沿用[多曲目歌单与伴播](2026-12-12-bgm-playlist-and-system-tts-companion.md)的单播放器、权限处理与队列，扩展[动态通知](2026-12-14-stateful-icon-cues-and-live-notifications.md)及[转发开关](2026-12-14-http-forward-toggle-and-reader-import.md)的生命周期。切章音效、图标风格、诊断日志与页面职责保持原有约束。活跃提案中没有需替换的方案。

## Alternatives considered

- 始终保留进度便于整曲续听，但可能在休息时从强音段落恢复。单曲循环能避免换曲，不能控制从曲内哪个位置恢复。
- 阅读器主动回报播放状态，可以同步暂停和定时结束，但每个阅读器都要额外适配。
- 用合成请求直接触发伴播，改动少，但缓存命中和预下载时没有可靠的播放信号。
- 监听其他应用的媒体状态能减少阅读器改动，但需要额外授权，且阅读器准备音频时就可能报告播放中。

## Testing

`IndependentBgmTest` 验证手动控制优先与渐变反向，`NotificationFormatterTest` 验证停止条件、曲目与公开文案，`BackupManagerTest` 与 `UiStateAndNavigationTest` 验证备份和状态显示。真机验收关注锁屏续播、同曲位置、清空歌单、快速切换、停服回退及音量渐变。

## Consequences

任意阅读器使用原有 HTTP 接口和缓存即可听到本机配乐，返回的音频仍然只有人声。暂停位置只在本次会话有效，关闭记忆后丢弃，重新开启从下次暂停起记录。播放顺序不受影响。阅读器的睡眠定时结束后独立音乐仍可继续，按用户选择不加第二个定时器。独立播放只与转发共用通知，系统 TTS 和应用内朗读的前台服务保持原有职责。
