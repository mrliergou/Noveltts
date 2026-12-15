# Agent Note: 背景音乐多曲目歌单、双入口伴播与无声缺陷修复

Status: implemented

## Problem

旧版背景音乐（BGM）实现存在五类真实问题：

1. 仅在应用内朗读工作台（`AppPlaybackController`）触发，`NovelTtsService` 系统 TTS 路径完全不播背景音乐，外部阅读器听书全程无声。
2. `BgmPlayer` 在 `MediaPlayer.prepareAsync()` 尚未回调 `OnPreparedListener` 时，若设置项刷新再次调用 `play()`，会误调 `current.start()` 触发原生 `OnErrorListener(what=-38, extra=0)` 并直接 `releasePlayer()`，导致静音；部分机型上 `MediaPlayer.setDataSource(context, contentUri)` 跨进程读 SAF 音源也容易失败。
3. 默认 30% 音量叠加默认开启的 35%「朗读时压低」后仅剩 10.5%（约 -19.6 dB），且 UI 未反映播放器真实成败，失败时仍显示“正在播放”。
4. 每次只能选单个音频文件，不支持多选、文件夹导入、顺序/随机播放及单首音乐独立音量调节。
5. SAF 持久读取权限缺失或被系统回收时缺乏显式提醒与一键重新授权入口。

## Decision

手动开启[独立播放](2026-12-15-independent-background-music.md)时，独立会话暂时接管歌单，暂停也保留控制权。播放器增加 `PAUSED` 状态。结束后恢复以下自动伴播策略。

「氛围与音效」保留切章开关，按需展开音效调整与试听。背景音乐按伴播状态、添加与试听、歌单播放、单曲微调排列。首页与详情区分自动伴播、单独试听、权限异常、歌单静音和当前曲目静音。单曲 100% 跟随歌单，展开后由 `bgmEffectiveVolume` 换算增益，达到输出上限时显示 0 dB。移除单曲可撤销，清空歌单须确认，文件夹记录一并移出，原文件保留。

全面重构背景音乐子系统，统一数据模型、播放器状态机、进程级协调器与设置页交互：

- **显式状态机与 fd 读取（[BgmPlayer.kt](../../../../app/src/main/java/app/noveltts/audio/BgmPlayer.kt)）**：显式跟踪 `IDLE / PREPARING / PREPARED / STARTED`，严禁在 `PREPARING` 态调用 `start()`；优先通过 `ContentResolver.openAssetFileDescriptor(uri, "r")` 传递文件描述符给 `MediaPlayer`，仅在返回空时回退 `setDataSource(context, uri)`；区分 `SecurityException` 与一般读取/解码失败并上报真实状态。
- **进程级统一协调与双入口伴播（[BgmCoordinator.kt](../../../../app/src/main/java/app/noveltts/audio/BgmCoordinator.kt)）**：应用内朗读与 `NovelTtsService` 同属主进程，共享单只 `BgmPlayer` 与 `BgmQueue`，绝不抢占系统音频焦点。磁盘配置读取（`SettingsStore` / `BgmPlaylistRepository`）始终在 `BgmCoordinator.lock` 外执行，且 `MainViewModel` 在 `CONFIGURATION_LOCK` 外调用 `syncConfig`，避免两把锁交叉死锁。播放器回调与系统 TTS 伴播均带单调 `generation` 屏障，防止 `stop()` / `onStop()` 之后迟到回调重启伴播或污染 `isPlaying` 状态；同曲目试听直接同步 `isPreview` 状态。应用内在 `PlaybackAudioPolicy.start()` 成功后启动伴播（跳过短试听）；`NovelTtsService` 在请求开始与每次交付 PCM 时按采样率推进预计播放结束时间（带 3 秒缓冲与 60 秒前瞻上限），收到 `onStop()` 或 `onDestroy()` 时立即停播；HTTP 转发保持纯人声不混入。
- **多曲目歌单与 SAF 文件/文件夹授权（[BgmModels.kt](../../../../app/src/main/java/app/noveltts/data/config/BgmModels.kt)、[BgmPlaylistRepository.kt](../../../../app/src/main/java/app/noveltts/data/config/BgmPlaylistRepository.kt)、[BgmSafHelper.kt](../../../../app/src/main/java/app/noveltts/audio/BgmSafHelper.kt)）**：歌单持久化到 `files/config/bgm-playlist.json`（schema 1，原子写 + 内容戳缓存 + 首次自动迁移旧 `bgmUri`）；`MainViewModel` 通过 `bgmMutex` 串行化所有歌单读写并捕获写盘异常提示中文错误，刷新文件夹失败时保留原曲目与音量、成功时按 URI 保留原 `id` 与单曲音量。支持 `OpenMultipleDocuments` 多选文件与 `OpenDocumentTree` 文件夹扫描（有界递归深度 ≤ 4、上限 500 首）及刷新；按 `persistedUriPermissions` 校验单文件 URI 与文件夹 `treeUri`，缺失或运行期遇 `SecurityException` 时在设置页顶部与曲目行显式提醒重新授权。
- **移除压低、新增播放模式与对数听感音量（[BgmQueue.kt](../../../../app/src/main/java/app/noveltts/audio/BgmQueue.kt)、[SettingsPlaybackSections.kt](../../../../app/src/main/java/app/noveltts/ui/settings/SettingsPlaybackSections.kt)）**：移除 `bgmDuck` 与 `bgmLoop`，新增 `BgmPlayMode`（顺序播放 / 随机洗牌不连播 / 单曲循环）；失败跳过按去重 `failedIds` 遍历，保证随机跨轮洗牌不会漏检健康曲目；全局音量（0–100%，默认 **20%**，并提供 `10% / 20% / 35% / 50%` 一键快捷芯片）采用 **对数听感曲线 `global^2.5 × track`**（20% × 100% ≈ -35 dB，精准落在听书伴播舒适区），单曲相对音量 0–200%（默认 100%）；同曲目心跳不再重复触发 `playTrackLocked`，`BGM 开始播放` 日志移入 `onStarted` 仅在真实起播时记录 1 条；设置页提供试听与上下曲切换。旧备份中的 `bgmLoop`/`bgmDuck` 由白名单安全忽略。

## Alternatives considered

- **导入时复制全部音频到 `files/bgm/`**：可彻底绕过 SAF 权限过期，但会成倍占用本地存储且无法随用户文件夹增删同步；用户明确选择保留 SAF 文件/文件夹直读并配合显式权限提醒。
- **将背景音乐 PCM 混音进系统 TTS 回调流**：阅读器暂停与进度 100% 同步，但需引入 `MediaExtractor`/`MediaCodec` 全格式解码与实时重采样混音，复杂度与功耗明显上升；当前进程级伴播 + `onStop()` 即停 + PCM 时长空闲收口已足够稳健。
- **保留「朗读时压低」开关**：用户反馈直接调好合适音量即可，保留默认压低反而导致听不到声音并增加理解负担。

## Consequences

- **收益**：彻底消除 `Preparing` 态 `-38` 自毁、系统 TTS 无伴播与默认 35% 压低过轻问题；支持多文件/文件夹歌单、顺序/随机/单曲循环、单曲音量实时微调与权限缺失主动提醒。
- **代价与约束**：`NovelTtsService` 伴播依赖阅读器暂停时调用 `TextToSpeech.stop()`（触发 `onStop()`）；若极少数阅读器未调用 `onStop()`，伴播会在已交付 PCM 预计播完 + 3 秒缓冲后自动停止。此外 Android `TextToSpeechService.onSynthesizeText` 公开 API 不区分 `speak()` 与 `synthesizeToFile()`，静默导出音频时无法在服务端识别。
- **验证**：新增 `BgmQueueTest`（含随机模式去重 `skipFailed` 回归）、`BgmPlaylistRepositoryTest`，更新 `BgmVolumeTest` 与 `BackupManagerTest`，并在 JVM 单测、`compileDebugAndroidTestKotlin`、独立只读 Codex 审查修复 8 项并发/状态机缺陷及真机实测修复每帧日志刷屏与默认音量后全部通过。
