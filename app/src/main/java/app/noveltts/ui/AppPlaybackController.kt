package app.noveltts.ui

import android.app.Application
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.noveltts.audio.BgmCoordinator
import app.noveltts.domain.BookLibrary
import app.noveltts.data.config.RulesImport
import app.noveltts.data.settings.SettingsStore
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.domain.BuiltInRole
import app.noveltts.domain.BuiltInRoleSettings
import app.noveltts.domain.BuiltSynthesisPlan
import app.noveltts.domain.RolePlaybackSettings
import app.noveltts.domain.PipelineIssue
import app.noveltts.domain.PipelineSegment
import app.noveltts.engine.RetryPolicy
import app.noveltts.engine.PlannedSegment
import app.noveltts.engine.SegmentPlaybackListener
import app.noveltts.service.NotificationFormatter
import app.noveltts.service.PlaybackNotificationSource
import app.noveltts.service.PlaybackNotificationState
import app.noveltts.service.PlaybackSession
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject
import app.noveltts.engine.api.SynthesisError
import app.noveltts.engine.api.SynthesisHandle
import app.noveltts.engine.api.SynthesisListener
import java.util.UUID

internal class AppPlaybackController(
    private val application: Application,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val dependencies: app.noveltts.runtime.EntryDependencies,
    private val _uiState: MutableStateFlow<MainUiState>,
    private val initialLoad: kotlinx.coroutines.CompletableDeferred<Unit>,
    private val request: () -> ReadingRequest,
    private val onBooksLoaded: (BookLibrary) -> Unit,
    private val refreshCacheUsage: () -> Unit,
) {
    private val settings get() = dependencies.settings
    private val rulesRepository get() = dependencies.rules
    private val bookRepository get() = dependencies.books
    private val engines get() = dependencies.engines
    private val synthesizer get() = dependencies.synthesizer
    private val preferences by app.noveltts.data.config.configurationLazy { app.noveltts.data.settings.AppPreferences.open(application) }
    private val readingPreferences by app.noveltts.data.config.configurationLazy { app.noveltts.data.settings.AppPreferences.open(application, app.noveltts.data.settings.AppPreferences.READING) }
    private val trackLock = Any()
    @Volatile private var playbackHandle: SynthesisHandle? = null
    private var audioTrack: AudioTrack? = null
    private val playbackGeneration = AtomicLong()
    private var playbackLease: PlaybackSession.Lease? = null
    @Volatile private var readingIndex = 0
    @Volatile private var hasReadingSnapshot = false
    private data class ReadingSession(val state: ReadingRequest, val segments: List<PlannedSegment>, val restoredIndex: Int = 0)
    @Volatile private var readingSession: ReadingSession? = null
    @Volatile private var readingHadError = false
    private val audioPolicyDelegate = lazy {
        app.noveltts.audio.PlaybackAudioPolicy(application, ::pause, ::resume, ::stop, ::previousSegment, ::nextSegment) {
            _uiState.value.isSpeaking && !_uiState.value.isPreview && readingSession != null
        }
    }
    private val audioPolicy by audioPolicyDelegate
    private val readingWrites = app.noveltts.data.config.ReadingWriteQueue { error ->
        _uiState.update { it.copy(readingSaveError = "续读进度未保存：${error.message}") }
    }
    private fun usableBookVoices() = dependencies.voices().filter { it.usable }.associate { it.systemName to it.gender }
    fun restoreProgress(state: MainUiState) {
        readingHadError = state.playbackError
        hasReadingSnapshot = state.isPaused
        readingIndex = state.currentSegmentIndex.coerceAtLeast(0)
    }
    fun close() {
        stopPlayback(updateState = false)
        BgmCoordinator.stopPreview()
        readingWrites.close()
        if (audioPolicyDelegate.isInitialized()) audioPolicy.release()
    }

    fun speak() {
        if (!initialLoad.isCompleted) {
            val generation = playbackGeneration.get()
            scope.launch { initialLoad.await(); if (generation == playbackGeneration.get()) speak() }
            return
        }
        val state = request()
        if (state.usableVoices.isEmpty()) {
            _uiState.update { it.copy(statusMessage = "还没有可用音色，请先导入语音包或配置离线许可证。") }
            return
        }
        stopPlayback(updateState = false)
        clearReadingSnapshot()
        val generation = playbackGeneration.get()
        _uiState.update { it.copy(isSpeaking = true, isPaused = false, isPreview = false,
            previewVoiceId = null, playingSegmentIndex = null, currentSegmentIndex = -1,
            totalSegments = 0, completedSegments = 0, playbackVoiceName = "",
            statusMessage = "正在准备朗读计划…") }
        scope.launch {
            val snapshot = withContext(Dispatchers.IO) { runCatching { rulesRepository.withConfigurationLock {
                val books = usableBookVoices().let {
                    bookRepository.prepare(it.keys, it, rulesRepository.loadGenderHints())
                }
                onBooksLoaded(books)
                state.copy(book = books.activeBook, cues = books.cues?.active, booksLoadError = null)
            } } }
            val result = withContext(Dispatchers.Default) { snapshot.mapCatching { buildPlan(it) } }
            if (generation != playbackGeneration.get()) return@launch
            val plan = result.getOrNull()
            if (plan == null || plan.segments.isEmpty()) {
                _uiState.update { it.copy(isSpeaking = false, statusMessage = result.exceptionOrNull()?.message ?: "没有可朗读的文本片段。") }
                return@launch
            }
            playSegments(plan.segments, plan.pipeline.issues, "正在合成朗读…", playbackState = snapshot.getOrThrow())
        }
    }

    fun previewSegment(index: Int) {
        if (_uiState.value.previewBusy) return
        if (_uiState.value.isPreview && _uiState.value.playingSegmentIndex == index) { stopPreview(); return }
        val state = request()
        if (state.usableVoices.isEmpty()) { _uiState.update { it.copy(statusMessage = "没有可用音色") }; return }
        if (_uiState.value.isSpeaking && !_uiState.value.isPreview) pause()
        stopPlayback(updateState = false)
        val generation = playbackGeneration.get()
        _uiState.update { it.copy(isSpeaking = true, isPreview = true, playingSegmentIndex = index, statusMessage = "正在准备单段试听…") }
        scope.launch {
            val result = withContext(Dispatchers.Default) { runCatching { buildPlan(state) } }
            if (generation != playbackGeneration.get()) return@launch
            val plan = result.getOrNull()
            val segment = plan?.pipeline?.segments?.getOrNull(index)
            val planned = plan?.segments?.firstOrNull { it.segment.id == segment?.id }
            if (planned == null) {
                stopPreview()
                _uiState.update { it.copy(statusMessage = result.exceptionOrNull()?.message ?: "这一段没有可用音色") }
                return@launch
            }
            playSegments(listOf(planned), requireNotNull(plan).pipeline.issues, "正在试听第 ${index + 1} 段…",
                segmentIndex = index, isPreview = true, playbackState = state)
        }
    }

    fun previewVoice(voice: VoiceDescriptor, rate: Float = 1f, pitch: Float = 1f, volume: Float = 1f) {
        if (!voice.usable) return
        val multipliers = RolePlaybackSettings(voice.systemName, rate, pitch, volume).normalized()
        val segment = PipelineSegment(
            text = if (voice.isOnline) "春天到了，我们一起去公园散步。" else "你好，我是${voice.displayName}。这是一段试听，用来确认这个声音是否合适。",
            isDialogue = false,
            voiceId = voice.systemName,
            roleName = null,
            speechRate = multipliers.rate,
            speechPitch = multipliers.pitch,
            speechVolume = multipliers.volume,
        )
        playSegments(
            segments = listOf(PlannedSegment(segment, voice)),
            status = "正在试听 ${voice.displayName}…",
            isPreview = true,
        )
    }

    fun buildPlan(state: ReadingRequest): BuiltSynthesisPlan = state.buildPlan()

    private fun playSegments(
        segments: List<PlannedSegment>, issues: List<PipelineIssue> = emptyList(), status: String,
        segmentIndex: Int? = null, isPreview: Boolean = false,
        playbackState: ReadingRequest = request(), startIndex: Int = 0,
    ) {
        if (isPreview && _uiState.value.isSpeaking && !_uiState.value.isPreview) pause()
        stopPlayback(updateState = false)
        if (!isPreview && startIndex == 0 && readingSession == null) {
            readingSession = ReadingSession(playbackState, segments)
            readingIndex = 0
            saveReadingSnapshot(playbackState, segments)
        }
        val generation = playbackGeneration.get()
        val finished = AtomicBoolean(false)
        val total = if (isPreview) segments.size else readingSession?.segments?.size ?: segments.size
        val writtenFrames = AtomicLong()
        if (!isPreview) { readingHadError = false; saveReadingIndex() }
        _uiState.update { it.copy(isSpeaking = true, isPreview = isPreview, previewError = null,
            previewVoiceId = if (isPreview) segments.firstOrNull()?.voice?.systemName else null,
            // 朗读中点试听时保留「可继续」标记：播放条的控制行不再先收起、试听结束又弹出。
            isPaused = isPreview && it.isPaused, playbackError = false, currentSegmentIndex = if (isPreview) -1 else startIndex,
            playbackVoiceName = segments.first().voice.displayName, playbackIsDialogue = segments.first().segment.isDialogue,
            playbackFallbackReason = segments.first().segment.fallbackReason,
            completedSegments = if (isPreview) 0 else startIndex, totalSegments = total,
            playingSegmentIndex = segmentIndex, statusMessage = status, pipelineIssues = issues) }
        synthesizer.configure(RetryPolicy(maxAttemptsPerVoice = playbackState.maxRetryCount + 1),
            playbackState.silenceBetweenSegmentsMs, playbackState.requestTimeoutSec)
        synthesizer.configureChapterSfx(
            enabled = settings.chapterSfxEnabled && !isPreview,
            preset = app.noveltts.audio.ChapterSfxPreset.fromStorage(settings.chapterSfxPreset),
            volumePercent = settings.chapterSfxVolume,
            customFile = app.noveltts.audio.ChapterSfx.customFile(application),
        )
        // Update volatile cache flags synchronously before synthesize() captures Job.cacheEnabled; run disk eviction off main thread.
        synthesizer.configureCache(playbackState.cacheEnabled, playbackState.cacheMaxMb, evictNow = false)
        if (playbackState.cacheEnabled) {
            scope.launch(Dispatchers.IO) { synthesizer.evictCacheIfNeeded() }
        }
        val ruleName = playbackState.book?.name.orEmpty()
        val bgmActive = !isPreview && _uiState.value.bgmEnabled && _uiState.value.bgmTracks.isNotEmpty()
        fun segmentSpeaker(planned: PlannedSegment): String =
            planned.segment.roleName?.takeIf { it.isNotBlank() }
                ?: if (planned.segment.isDialogue) "默认对话" else "旁白"
        fun buildNotification(
            planned: PlannedSegment,
            voice: VoiceDescriptor,
            globalIndex: Int,
            fallbackReason: String?,
            isPreparing: Boolean,
        ): PlaybackNotificationState = PlaybackNotificationState(
            source = if (isPreview) PlaybackNotificationSource.APP_PREVIEW else PlaybackNotificationSource.APP_READING,
            speaker = segmentSpeaker(planned),
            voiceName = voice.displayName,
            sentence = planned.segment.text,
            ruleName = ruleName,
            segmentIndex = if (isPreview) -1 else globalIndex,
            totalSegments = total,
            isPaused = false,
            isPreparing = isPreparing,
            bgmActive = bgmActive,
            fallbackReason = fallbackReason,
            canSkipPrevious = !isPreview && globalIndex > 0,
            canSkipNext = !isPreview && globalIndex < total - 1,
        )
        fun syncMediaMetadata(notification: PlaybackNotificationState) {
            if (isPreview) return
            val label = NotificationFormatter.speakerVoiceLabel(notification.speaker, notification.voiceName)
            val progress = if (notification.totalSegments > 0 && notification.segmentIndex >= 0) {
                "第 ${notification.segmentIndex + 1}/${notification.totalSegments} 段"
            } else {
                ""
            }
            val sub = listOf(notification.ruleName, progress).filter { it.isNotBlank() }.joinToString(" · ")
            audioPolicy.updateMetadata(
                title = label.ifBlank { "正在朗读" },
                subtitle = sub.ifBlank { "NovelTTS" },
                album = notification.ruleName,
            )
        }
        val firstSegment = segments.first()
        val initialNotification = buildNotification(
            planned = firstSegment,
            voice = firstSegment.voice,
            globalIndex = startIndex,
            fallbackReason = firstSegment.segment.fallbackReason,
            isPreparing = true,
        )
        playbackLease = PlaybackSession.open(
            context = application,
            requiresNetwork = segments.any { it.voice.isOnline || it.standbyVoice?.isOnline == true },
            controls = PlaybackSession.Controls(
                onStop = { if (generation == playbackGeneration.get()) stop() },
                onPause = if (isPreview) null else ({ if (generation == playbackGeneration.get()) pause() }),
                onResume = if (isPreview) null else ({ if (generation == playbackGeneration.get()) resume() }),
                onPrevious = if (isPreview) null else ({ if (generation == playbackGeneration.get()) previousSegment() }),
                onNext = if (isPreview) null else ({ if (generation == playbackGeneration.get()) nextSegment() }),
            ),
            mediaToken = if (isPreview) null else audioPolicy.sessionToken,
            initialNotification = initialNotification,
        )
        if (!audioPolicy.start()) {
            stopPlayback(updateState = false)
            _uiState.update { it.copy(isSpeaking = false, isPaused = !isPreview,
                statusMessage = "暂时无法获得音频焦点，请稍后继续朗读") }
            return
        }
        syncMediaMetadata(initialNotification)
        // 获取音频焦点后再启动背景音乐；单段/音色试听不启动朗读伴播。
        if (!isPreview) BgmCoordinator.setAppReading(application, true)
        val requestId = java.util.UUID.randomUUID().toString().take(8)
        val handle = synthesizer.synthesize(segments, sliderToRate(playbackState.speed),
            sliderToPitch(playbackState.pitch), sliderToVolume(playbackState.volume),
            requestId = requestId,
            listener = playbackListener(generation, isPreview, finished, requestId, writtenFrames),
            options = app.noveltts.engine.api.EngineRequestOptions(playbackState.edgeEndpoint, playbackState.requestTimeoutSec),
            onProgress = { index, _, _ ->
                // 预取不改上一段的播放状态，避免合成提示覆盖正在播放的内容。
                updatePlaybackState(generation) { _uiState.update {
                    val waiting = isPreview || index + startIndex <= it.completedSegments
                    it.copy(
                    statusMessage = if (!waiting) it.statusMessage
                        else if (isPreview) "正在合成试听 · ${segments[index].voice.displayName}"
                        else "正在合成第 ${index + startIndex + 1}/$total 段 · ${segments[index].voice.displayName}") } }
            },
            onPlayback = object : SegmentPlaybackListener {
                override fun onVoiceSelected(index: Int, voice: VoiceDescriptor, fallbackReason: String?) {
                    updatePlaybackState(generation) {
                        val planned = segments[index]
                        _uiState.update { it.copy(playbackVoiceName = voice.displayName,
                            playbackIsDialogue = planned.segment.isDialogue, playbackFallbackReason = fallbackReason) }
                        val notif = buildNotification(planned, voice, startIndex + index, fallbackReason, isPreparing = false)
                        playbackLease?.update(notif)
                        syncMediaMetadata(notif)
                    }
                }
                override fun onPlaybackStart(index: Int) {
                    onPlaybackRangeStart(index, index)
                }
                override fun onPlaybackRangeStart(firstIndex: Int, lastIndex: Int) {
                    updatePlaybackState(generation) {
                        if (!isPreview) { readingIndex = startIndex + firstIndex; saveReadingIndex() }
                        val range = if (firstIndex == lastIndex) "${startIndex + firstIndex + 1}"
                            else "${startIndex + firstIndex + 1}–${startIndex + lastIndex + 1}"
                        val planned = segments[firstIndex]
                        _uiState.update { it.copy(currentSegmentIndex = startIndex + firstIndex,
                            statusMessage = if (isPreview) "正在播放试听 · ${it.playbackVoiceName}"
                                else "正在播放第 $range/$total 段 · ${it.playbackVoiceName}") }
                        val currentState = _uiState.value
                        val voiceName = currentState.playbackVoiceName.ifBlank { planned.voice.displayName }
                        val notif = buildNotification(
                            planned = planned,
                            voice = planned.voice.copy(displayName = voiceName),
                            globalIndex = startIndex + firstIndex,
                            fallbackReason = currentState.playbackFallbackReason,
                            isPreparing = false,
                        )
                        playbackLease?.update(notif)
                        syncMediaMetadata(notif)
                    }
                }
                override fun onPlaybackComplete(index: Int) {
                    runCatching { drainTrack(generation, writtenFrames.get()) }
                    updatePlaybackState(generation) {
                        if (!isPreview) { readingIndex = (startIndex + index + 1).coerceAtMost(total - 1); saveReadingIndex() }
                        _uiState.update { it.copy(completedSegments = startIndex + index + 1,
                            // 下一段还没备好时如实显示在等合成；已备好的话紧接着的 onPlaybackStart 会覆盖它。
                            statusMessage = if (!isPreview && index < segments.lastIndex)
                                "正在合成第 ${startIndex + index + 2}/$total 段 · ${segments[index + 1].voice.displayName}"
                                else it.statusMessage) }
                        if (!isPreview && index < segments.lastIndex) {
                            val next = segments[index + 1]
                            val notif = buildNotification(next, next.voice, startIndex + index + 1, next.segment.fallbackReason, isPreparing = true)
                            playbackLease?.update(notif)
                        }
                    }
                }
            },
            // 整篇朗读时提前备好下一段，段间不再等一次完整的在线合成；试听只有一段，用不上。
            lookahead = !isPreview, maxBatchChars = playbackState.maxSegmentChars)
        if (generation == playbackGeneration.get() && !finished.get()) playbackHandle = handle else handle.cancel()
    }

    private fun updatePlaybackState(generation: Long, action: () -> Unit) {
        scope.launch(Dispatchers.Main.immediate) { if (generation == playbackGeneration.get()) action() }
    }

    private fun playbackListener(generation: Long, isPreview: Boolean, finished: AtomicBoolean, requestId: String, writtenFrames: AtomicLong): SynthesisListener =
        object : SynthesisListener {
            private val firstWritten = AtomicBoolean(false)
            private val playbackStarted = app.noveltts.engine.ElapsedClock.nanos()
            override fun onStart(sampleRateHz: Int, audioFormat: Int, channelCount: Int) {
                if (generation != playbackGeneration.get()) return
                val track = runCatching { createAudioTrack(sampleRateHz, audioFormat, channelCount) }.getOrElse {
                    onError(SynthesisError.SYNTHESIS_FAILED, "无法创建音频输出：${it.message}"); return
                }
                synchronized(trackLock) {
                    if (generation != playbackGeneration.get()) { track.release(); return }
                    audioTrack = track
                }
                runCatching { track.play() }.onFailure { onError(SynthesisError.SYNTHESIS_FAILED, it.message) }
            }
            override fun onAudio(pcm: ByteArray, offset: Int, length: Int) {
                if (finished.get()) return
                val track = synchronized(trackLock) { if (generation == playbackGeneration.get()) audioTrack else null } ?: return
                var position = offset
                while (position < offset + length && generation == playbackGeneration.get()) {
                    val count = runCatching { track.write(pcm, position, offset + length - position, AudioTrack.WRITE_BLOCKING) }
                        .getOrDefault(AudioTrack.ERROR_DEAD_OBJECT)
                    if (count <= 0) {
                        if (generation == playbackGeneration.get()) {
                            onError(SynthesisError.SYNTHESIS_FAILED, "音频输出失败（code=$count）")
                            playbackHandle?.cancel()
                        }
                        return
                    }
                    position += count
                    writtenFrames.addAndGet(count / 2L)
                    if (firstWritten.compareAndSet(false, true)) {
                        app.noveltts.engine.DiagnosticsLog.debug(app.noveltts.engine.Category.SPEECH,
                            "请求 $requestId 首次写入 AudioTrack", "elapsed=${(app.noveltts.engine.ElapsedClock.nanos() - playbackStarted) / 1_000_000}ms · format=24000/PCM16/mono")
                        scope.launch {
                            // Observe playback separately: a successful write only means PCM was queued.
                            while (generation == playbackGeneration.get()) {
                                val played = synchronized(trackLock) {
                                    if (audioTrack !== track) return@launch
                                    runCatching { track.playbackHeadPosition.toLong() and 0xffffffffL }.getOrNull()
                                } ?: return@launch
                                if (played > 0) {
                                    app.noveltts.engine.DiagnosticsLog.debug(app.noveltts.engine.Category.SPEECH,
                                        "请求 $requestId 播放头首次推进", "elapsed=${(app.noveltts.engine.ElapsedClock.nanos() - playbackStarted) / 1_000_000}ms · observedFrames=$played")
                                    return@launch
                                }
                                delay(5)
                            }
                        }
                    }
                }
            }
            override fun onComplete() {
                if (generation != playbackGeneration.get() || !finished.compareAndSet(false, true)) return
                val drained = runCatching { drainTrack(generation, writtenFrames.get()) }
                finishPlayback(generation, isPreview, drained.exceptionOrNull()?.message)
            }
            override fun onError(code: Int, message: String?) {
                if (generation != playbackGeneration.get() || !finished.compareAndSet(false, true)) return
                finishPlayback(generation, isPreview, message ?: "合成失败（code=$code）")
            }
        }

    private fun drainTrack(generation: Long, writtenFrames: Long) {
        val initialHead = synchronized(trackLock) {
            val track = audioTrack ?: return
            runCatching { track.playbackHeadPosition.toLong() and 0xffffffffL }.getOrDefault(writtenFrames)
        }
        val remaining = writtenFrames - initialHead
        val deadline = android.os.SystemClock.elapsedRealtime() + remaining.coerceAtLeast(0) * 1000 / 24000 + 2500
        while (generation == playbackGeneration.get()) {
            val played = synchronized(trackLock) {
                val track = audioTrack ?: return
                runCatching { track.playbackHeadPosition.toLong() and 0xffffffffL }.getOrDefault(writtenFrames)
            }
            if (played >= writtenFrames) return
            if (android.os.SystemClock.elapsedRealtime() >= deadline) {
                app.noveltts.engine.DiagnosticsLog.warn(app.noveltts.engine.Category.SPEECH, "音频播放头等待超时，继续下一段")
                return
            }
            try {
                Thread.sleep(12)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            }
        }
    }

    private fun finishPlayback(generation: Long, preview: Boolean, error: String?) { scope.launch(Dispatchers.Main.immediate) {
        if (generation != playbackGeneration.get()) return@launch
        val completedReading = readingSession?.state.takeIf { !preview && error == null }
        releaseTrack(); playbackHandle = null
        if (audioPolicyDelegate.isInitialized()) audioPolicy.stop()
        playbackLease?.close(); playbackLease = null
        stopBgm()
        if (!preview) {
            readingHadError = error != null
            if (error == null) clearReadingSnapshot() else saveReadingIndex()
        }
        val resumable = readingSession != null || hasReadingSnapshot
        _uiState.update { (if (preview) it.withReadingProgress() else it).copy(isSpeaking = false, isPreview = false, previewVoiceId = null,
            isPaused = resumable, playingSegmentIndex = null, playbackError = resumable && readingHadError, previewError = if (preview) error else null,
            statusMessage = error?.let {
                if (preview) "试听失败：$it" + if (resumable) "。原朗读进度已保留，可继续朗读。" else ""
                else "朗读失败：$it。可以重试当前段或使用备用音色。"
            }
                ?: if (preview && resumable) "试听结束，点击继续从第 ${readingIndex + 1} 段恢复"
                else if (preview) "试听完成" else "朗读完成") }
        refreshCacheUsage()
        if (completedReading?.book?.discoverCharacters == true) {
            scope.launch(Dispatchers.IO) {
                val usableIds = usableBookVoices()
                val hints = runCatching { rulesRepository.loadGenderHints() }.getOrDefault(app.noveltts.domain.GenderHintSet())
                val globalNames = runCatching { app.noveltts.domain.RoleAliases.activeGlobalNames(rulesRepository.loadRoles()) }.getOrDefault(emptySet())
                bookRepository.recordCompletedCandidates(completedReading.book, completedReading.text, usableIds.keys, usableIds, hints, globalNames, completedReading.cues)
                rulesRepository.withConfigurationLock {
                    runCatching { bookRepository.load() }.onSuccess { library -> onBooksLoaded(library) }
                }
            }
        }
    } }

    fun stop() {
        stopPlayback(updateState = true)
        clearReadingSnapshot()
        _uiState.update { it.copy(isPaused = false, isPreview = false, previewVoiceId = null, playbackError = false) }
    }

    fun stopPreview() {
        _uiState.update { it.copy(previewError = null) }
        if (!_uiState.value.isPreview) return
        stopPlayback(updateState = true)
        val resumable = readingSession != null || hasReadingSnapshot
        _uiState.update { it.withReadingProgress().copy(isPaused = resumable,
            isPreview = false, previewVoiceId = null, playbackError = resumable && readingHadError,
            statusMessage = if (resumable) "试听已停止，可继续原来的朗读" else "试听已停止") }
    }

    private fun MainUiState.withReadingProgress(): MainUiState {
        val session = readingSession ?: return this
        return copy(totalSegments = session.segments.size, currentSegmentIndex = readingIndex, completedSegments = readingIndex)
    }

    fun pause() {
        if (_uiState.value.isPreview) { stopPreview(); return }
        if (!_uiState.value.isSpeaking || readingSession == null) return
        saveReadingIndex()
        stopPlayback(updateState = false)
        _uiState.update { it.copy(isSpeaking = false, isPaused = true,
            statusMessage = "已暂停，继续时从第 ${readingIndex + 1} 段开头恢复") }
        audioPolicy.paused()
    }

    fun resume() {
        if (_uiState.value.isSpeaking && !_uiState.value.isPreview) return
        withReadingSession { session ->
            playSegments(session.segments.drop(readingIndex), status = "正在继续朗读…", playbackState = session.state, startIndex = readingIndex)
        }
    }

    fun previousSegment() { moveReading(-1) }

    fun nextSegment() { moveReading(1) }

    private fun moveReading(delta: Int) = withReadingSession { session ->
        readingIndex = (readingIndex + delta).coerceIn(session.segments.indices)
        saveReadingIndex()
        playSegments(session.segments.drop(readingIndex), status = "正在切换片段…", playbackState = session.state, startIndex = readingIndex)
    }

    private fun withReadingSession(action: (ReadingSession) -> Unit) {
        if (!initialLoad.isCompleted) return
        val cached = readingSession
        val savedIndex = readingIndex
        stopPreview()
        stopPlayback(updateState = false)
        val generation = playbackGeneration.get()
        _uiState.update { it.copy(isSpeaking = true, isPreview = false, isPaused = false,
            currentSegmentIndex = -1, statusMessage = "正在恢复朗读计划…") }
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching {
                readingWrites.awaitIdle()
                if (cached == null) restoreReadingSnapshot()
                else cached.copy(segments = app.noveltts.data.config.ReadingSnapshot.rebind(
                    cached.segments, _uiState.value.voices, cached.state.narratorVoiceId, cached.state.dialogueVoiceId))
            } }
            if (generation != playbackGeneration.get()) return@launch
            val session = result.getOrNull()
            if (session == null) {
                _uiState.update { it.copy(isSpeaking = false, isPaused = hasReadingSnapshot,
                    statusMessage = "无法恢复朗读：${result.exceptionOrNull()?.message ?: "没有保存的进度"}") }
                return@launch
            }
            readingSession = session
            readingIndex = (if (cached == null) session.restoredIndex else savedIndex).coerceIn(session.segments.indices)
            runCatching { action(session) }.onFailure { error ->
                stopPlayback(updateState = false)
                _uiState.update { it.copy(isSpeaking = false, isPaused = true, playbackError = true,
                    statusMessage = "朗读未开始：${error.message}") }
            }
        }
    }

    fun retryCurrentSegment() { resume() }

    fun useStandbyVoice() = withReadingSession { session ->
        val current = session.segments[readingIndex]
        val alternative = if (current.useDefaultStandby) _uiState.value.voices.firstOrNull {
            it.usable && it.systemName == current.standbyVoice?.systemName && it.systemName != current.voice.systemName
        } else _uiState.value.voices.firstOrNull {
            it.usable && it.systemName != current.voice.systemName && it.localeTag == current.voice.localeTag
        }
        if (alternative == null) {
            _uiState.update { it.copy(isSpeaking = false, isPaused = true, statusMessage = "没有可用的备用音色") }
        } else {
            val updated = session.copy(segments = session.segments.mapIndexed { index, planned ->
                if (index == readingIndex) planned.copy(voice = alternative,
                    segment = planned.segment.copy(voiceId = alternative.systemName, fallbackReason = "用户选择备用音色")) else planned })
            readingSession = updated
            val overrideIndex = readingIndex
            readingWrites.update { rulesRepository.withConfigurationLock {
                val root = JSONObject(readingPreferences.getString("readingSnapshot", "{}").orEmpty())
                val overrides = root.optJSONObject("overrides") ?: JSONObject()
                overrides.put(overrideIndex.toString(), alternative.systemName)
                root.put("overrides", overrides)
                check(readingPreferences.edit().putString("readingSnapshot", root.toString()).commit()) { "备用音色保存失败" }
            } }
            playSegments(updated.segments.drop(readingIndex), status = "正在使用备用音色…", playbackState = updated.state, startIndex = readingIndex)
        }
    }

    private fun saveReadingSnapshot(state: ReadingRequest, segments: List<PlannedSegment>) {
        val snapshotId = UUID.randomUUID().toString()
        hasReadingSnapshot = true
        readingWrites.replace {
        val root = JSONObject().put("readingId", snapshotId).put("text", state.text)
            .put("roles", RulesImport.exportRoles(state.roleSet)).put("replacements", RulesImport.exportReplacements(state.replacementSet))
            .put("narrator", state.narratorVoiceId).put("dialogue", state.dialogueVoiceId)
            .put("roleMultipliers", JSONObject(SettingsStore.builtInMultiplierValues(state.builtInRoles)
                .mapValues { (it.value as Float).toDouble() }))
            .put("speed", state.speed).put("pitch", state.pitch).put("volume", state.volume)
            .put("maxSegmentChars", state.maxSegmentChars).put("punctuationFilter", state.punctuationFilter)
            .put("silence", state.silenceBetweenSegmentsMs).put("retry", state.maxRetryCount).put("timeout", state.requestTimeoutSec)
            .put("bgmEnabled", state.bgmEnabled).put("bgmVolume", state.bgmVolume)
            .put("bgmPlayMode", state.bgmPlayMode.name)
            .put("cacheEnabled", state.cacheEnabled).put("cacheMaxMb", state.cacheMaxMb)
            .put("edgeEndpoint", state.edgeEndpoint)
            .put("segments", app.noveltts.data.config.ReadingSnapshot.encode(segments))
        rulesRepository.withConfigurationLock {
            check(readingPreferences.edit().putString("readingSnapshot", root.toString()).commit()) { "朗读快照保存失败" }
            check(preferences.edit().putString("readingId", snapshotId).putInt("readingIndex", 0)
                .putInt("readingTotal", segments.size).putBoolean("readingError", false).commit()) { "朗读进度保存失败" }
        }
        _uiState.update { it.copy(readingSaveError = null) }
        }
    }

    private fun saveReadingIndex() {
        val index = readingIndex
        val error = readingHadError
        readingWrites.progress(index, error) { rulesRepository.withConfigurationLock {
            check(preferences.edit().putInt("readingIndex", index).putBoolean("readingError", error).commit()) { "朗读进度保存失败" }
            _uiState.update { it.copy(readingSaveError = null) }
        } }
    }

    private fun clearReadingSnapshot() {
        readingSession = null
        readingHadError = false
        hasReadingSnapshot = false
        readingWrites.clear { rulesRepository.withConfigurationLock {
            check(readingPreferences.edit().remove("readingSnapshot").commit()) { "朗读快照清理失败" }
            check(preferences.edit().remove("readingId").remove("readingIndex").remove("readingTotal").remove("readingError").commit()) { "朗读进度清理失败" }
            _uiState.update { it.copy(readingSaveError = null) }
        } }
    }

    private fun restoreReadingSnapshot(): ReadingSession {
        val root = JSONObject(readingPreferences.getString("readingSnapshot", null) ?: error("没有保存的朗读快照"))
        val roles = RulesImport.previewRoles(root.getString("roles"), emptyList(), emptyList(), externalImport = false)
        val replacements = RulesImport.previewReplacements(root.getString("replacements"), emptyList(), emptyList(), externalImport = false)
        val multipliers = root.optJSONObject("roleMultipliers")
        fun builtIn(role: BuiltInRole, voiceKey: String): RolePlaybackSettings {
            val keys = SettingsStore.builtInRoleKeys(role)
            fun value(key: String) = multipliers?.optDouble(key, 1.0)?.toFloat() ?: 1f
            return RolePlaybackSettings(root.optString(voiceKey), value(keys.rate), value(keys.pitch), value(keys.volume)).normalized()
        }
        val state = request().copy(text = root.getString("text"), roles = roles.entries.map { it.rule }, roleGroups = roles.groups,
            replacements = replacements.entries.map { it.rule }, replacementGroups = replacements.groups,
            builtInRoles = BuiltInRoleSettings(builtIn(BuiltInRole.NARRATOR, "narrator"), builtIn(BuiltInRole.DIALOGUE, "dialogue")),
            speed = root.optInt("speed", 50), pitch = root.optInt("pitch", 25), volume = root.optInt("volume", 50),
            maxSegmentChars = root.optInt("maxSegmentChars", 500), punctuationFilter = root.optBoolean("punctuationFilter", true),
            silenceBetweenSegmentsMs = root.optInt("silence", 80), maxRetryCount = root.optInt("retry", 1), requestTimeoutSec = root.optInt("timeout", 60),
            bgmEnabled = root.optBoolean("bgmEnabled"), bgmVolume = root.optInt("bgmVolume", 30),
            bgmPlayMode = app.noveltts.data.config.BgmPlayMode.fromStorage(root.optString("bgmPlayMode")),
            cacheEnabled = root.optBoolean("cacheEnabled", true), cacheMaxMb = root.optInt("cacheMaxMb", 100),
            edgeEndpoint = root.optString("edgeEndpoint", SettingsStore.DEFAULT_EDGE_ENDPOINT))
        val frozen = root.optJSONArray("segments")?.let {
            app.noveltts.data.config.ReadingSnapshot.decode(it, state.voices, state.narratorVoiceId, state.dialogueVoiceId)
        } ?: buildPlan(state).segments
        check(frozen.isNotEmpty()) { "快照没有可用音色" }
        val overrides = root.optJSONObject("overrides")
        val segments = frozen.mapIndexed { index, planned ->
            val override = overrides?.optString(index.toString()).orEmpty()
            val voice = state.voices.firstOrNull { it.systemName == override && it.usable }
            if (voice == null) planned else planned.copy(voice = voice, segment = planned.segment.copy(voiceId = override, fallbackReason = "用户选择备用音色"))
        }
        val restoredIndex = if (root.optString("readingId", "") == preferences.getString("readingId", ""))
            preferences.getInt("readingIndex", 0) else 0
        return ReadingSession(state, segments, restoredIndex)
    }

    private fun createAudioTrack(sampleRate: Int, audioFormat: Int, channels: Int): AudioTrack {
        val channelMask = if (channels == 1) {
            AudioFormat.CHANNEL_OUT_MONO
        } else {
            AudioFormat.CHANNEL_OUT_STEREO
        }
        val minBuffer = AudioTrack.getMinBufferSize(sampleRate, channelMask, audioFormat)
        val bufferSize = maxOf(minBuffer, sampleRate * 2 * channels / 4)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(audioFormat)
                    .setSampleRate(sampleRate)
                    .setChannelMask(channelMask)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(bufferSize)
            .build()
    }

    private fun stopPlayback(updateState: Boolean) {
        playbackGeneration.incrementAndGet()
        if (audioPolicyDelegate.isInitialized()) audioPolicy.stop()
        playbackLease?.close(); playbackLease = null
        playbackHandle?.cancel()
        playbackHandle = null
        releaseTrack()
        // 朗读停止时背景音乐一起停；stopBgm() 可重复调用，不会重复释放。
        stopBgm()
        if (updateState) {
            _uiState.update {
                it.copy(
                    isSpeaking = false,
                    currentSegmentIndex = -1,
                    playingSegmentIndex = null,
                    statusMessage = "已停止朗读",
                )
            }
        }
    }

    private fun stopBgm() {
        BgmCoordinator.setAppReading(application, false)
    }

    private fun releaseTrack() {
        val track = synchronized(trackLock) {
            val current = audioTrack
            audioTrack = null
            current
        } ?: return
        runCatching { track.stop() }
        runCatching { track.release() }
    }

    private fun sliderToRate(value: Int): Float = app.noveltts.engine.api.SynthesisParameters.globalRate(value)

    private fun sliderToPitch(value: Int): Float = app.noveltts.engine.api.SynthesisParameters.globalPitch(value)

    private fun sliderToVolume(value: Int): Float = app.noveltts.engine.api.SynthesisParameters.globalVolume(value)
}
