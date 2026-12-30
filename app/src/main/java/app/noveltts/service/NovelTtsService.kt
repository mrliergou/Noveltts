package app.noveltts.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import android.util.Log
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.data.voicepack.VoicePackEvents
import app.noveltts.domain.SynthesisPlanBuilder
import app.noveltts.engine.Category
import app.noveltts.engine.DiagnosticsLog
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * NovelTTS 的 Android TextToSpeechService。
 * 类名沿用已导出的服务组件名，命名整理时保留以维持组件身份。
 *
 * 系统只看到 usable=true 的音色；合成直接调用 Edge 或微软嵌入式引擎，不再转发给
 * 其他已安装 TTS。离线模型未配置许可证时保留在应用内，但不暴露给系统。
 */
class NovelTtsService : TextToSpeechService() {
    private val dependenciesDelegate = app.noveltts.data.config.configurationLazy { app.noveltts.runtime.EntryDependencies.create(this) }
    private val dependencies by dependenciesDelegate
    private val settings get() = dependencies.settings
    private val rules get() = dependencies.rules
    private val books get() = dependencies.books
    private val synthesizer get() = dependencies.synthesizer
    private val stopGeneration = AtomicLong()
    private var creating = true
    private val catalogScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    @Volatile
    private var active: SynthesisCallbackPump? = null

    @Volatile
    private var activeWarmPolicy: AtomicBoolean? = null

    @Volatile private var loadedVoiceName: String? = null

    private val stopPlaybackReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == PlaybackSession.ACTION_STOP_SYNTHESIS &&
                intent.getStringExtra(PlaybackSession.EXTRA_SESSION_ID) == null) {
                activeWarmPolicy?.set(false)
                active?.fail(TextToSpeech.ERROR_SERVICE, "notification-stop")
            }
        }
    }

    private val refreshReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            invalidateVoices()
        }
    }

    override fun onCreate() {
        app.noveltts.data.backup.ConfigurationRecovery.recover(this)
        super.onCreate()
        creating = false
        val filter = IntentFilter(VoicePackEvents.ACTION_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(refreshReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            registerReceiver(stopPlaybackReceiver, IntentFilter(PlaybackSession.ACTION_STOP_SYNTHESIS), Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(refreshReceiver, filter, VoicePackEvents.INTERNAL_PERMISSION, null)
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(stopPlaybackReceiver, IntentFilter(PlaybackSession.ACTION_STOP_SYNTHESIS), VoicePackEvents.INTERNAL_PERMISSION, null)
        }
        catalogScope.launch {
            settings.attachDiagnostics()
            runCatching { refreshVoices() }.onFailure {
                DiagnosticsLog.error(Category.ENGINE, "系统音色扫描失败", it.message)
            }
        }
    }

    override fun onDestroy() {
        catalogScope.cancel()
        runCatching { unregisterReceiver(refreshReceiver) }
        runCatching { unregisterReceiver(stopPlaybackReceiver) }
        val nextGen = stopGeneration.incrementAndGet()
        activeWarmPolicy?.set(false)
        app.noveltts.audio.BgmCoordinator.onSystemTtsStop(nextGen)
        active?.stop("service-destroy")
        active = null
        PlaybackSession.stop(null)
        if (dependenciesDelegate.isInitialized()) runCatching { dependencies.close() }
        super.onDestroy()
    }

    // ---- 语言与音色 -------------------------------------------------------

    override fun onGetLanguage(): Array<String> {
        val voices = refreshVoices()
        val locale = voices.firstOrNull { it.name == settings.narratorVoice }?.locale
            ?: voices.firstOrNull { it.name == loadedVoiceName }?.locale
            ?: voices.firstOrNull { it.name == settings.systemVoice }?.locale
            ?: voices.firstOrNull { it.locale.language == "zh" }?.locale
            ?: voices.firstOrNull()?.locale ?: Locale.SIMPLIFIED_CHINESE
        return arrayOf(locale.isO3Language, locale.isO3Country, locale.variant)
    }

    override fun onIsLanguageAvailable(lang: String?, country: String?, variant: String?): Int =
        matchLanguage(lang, country, variant)

    override fun onLoadLanguage(lang: String?, country: String?, variant: String?): Int =
        // TextToSpeechService.onCreate calls this on main and ignores its result, before binding.
        // Client queries still wait for a real, complete catalog on their Binder/synthesis thread.
        if (creating) TextToSpeech.LANG_NOT_SUPPORTED else matchLanguage(lang, country, variant)

    override fun onGetVoices(): List<Voice> = refreshVoices()

    override fun onIsValidVoiceName(voiceName: String?): Int =
        if (refreshVoices().any { it.name == voiceName }) TextToSpeech.SUCCESS else TextToSpeech.ERROR

    override fun onLoadVoice(voiceName: String?): Int = onIsValidVoiceName(voiceName).also {
        if (it == TextToSpeech.SUCCESS) loadedVoiceName = voiceName
    }

    override fun onGetDefaultVoiceNameFor(lang: String?, country: String?, variant: String?): String {
        val voices = refreshVoices()
        // System TTS default voice follows the workbench narrator voice first, falling back to legacy systemVoice.
        val preferred = listOf(settings.narratorVoice, settings.systemVoice)
            .firstOrNull { id -> id.isNotBlank() && voices.any { it.name == id && matches(it.locale, lang, country, variant) } }
        return preferred
            ?: voices.firstOrNull { matches(it.locale, lang, country, variant) }?.name
            ?: voices.firstOrNull()?.name
            ?: ""
    }

    override fun onGetFeaturesForLanguage(
        lang: String?,
        country: String?,
        variant: String?,
    ): Set<String> = emptySet()

    // ---- 合成 -------------------------------------------------------------

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        val requestId = java.util.UUID.randomUUID().toString().take(8)
        val session = SynthesisCallbackPump(requestId = requestId)
        val allowWarm = AtomicBoolean(true)
        activeWarmPolicy = allowWarm
        val generation = stopGeneration.get()
        active = session
        if (generation != stopGeneration.get()) session.stop()
        var lease: PlaybackSession.Lease? = null
        var completedBook: app.noveltts.domain.BookRoleProfile? = null
        var completedCues: app.noveltts.domain.CueProfile? = null
        var completedRolesDigest = ""
        var completedCarryover: app.noveltts.domain.DialogueCarryover? = null
        var completedPolicy = app.noveltts.domain.UnattributedPolicy.DEFAULT
        var delivered = false
        var failed = false
        val callbacks = SystemAudioCallbackStats()
        val wake = SynthesisWakeGuard.acquire(this)
        try {
            try {
                lease = prepareRequest(request, session, generation, requestId, allowWarm) { snapshot, rolesDigest, carryover, policy ->
                    completedBook = snapshot.book
                    completedCues = snapshot.cues
                    completedRolesDigest = rolesDigest
                    completedCarryover = carryover
                    completedPolicy = policy
                }
            } catch (error: Exception) {
                DiagnosticsLog.error(Category.SPEECH, "系统合成请求失败", error.message)
                if (generation == stopGeneration.get()) session.fail()
            }
            var activeSampleRate = 24000
            var activeChannels = 1
            session.drain(object : SynthesisSink {
                override val maxBufferSize get() = callback.maxBufferSize
                override fun start(sampleRate: Int, format: Int, channels: Int) = callback.start(sampleRate, format, channels).also {
                    activeSampleRate = sampleRate
                    activeChannels = channels
                }
                override fun audio(bytes: ByteArray, offset: Int, length: Int): Int {
                    val before = app.noveltts.engine.ElapsedClock.nanos()
                    return callback.audioAvailable(bytes, offset, length).also { result ->
                        callbacks.record(app.noveltts.engine.ElapsedClock.nanos() - before, result)
                        if (result == TextToSpeech.SUCCESS) {
                            app.noveltts.audio.BgmCoordinator.onSystemTtsAudio(
                                this@NovelTtsService,
                                generation = generation,
                                pcmBytes = length,
                                sampleRateHz = activeSampleRate,
                                channels = activeChannels,
                            )
                        }
                    }
                }
                override fun error(code: Int) { failed = true; callback.error(code) }
                override fun done() { delivered = callback.done() == TextToSpeech.SUCCESS }
                override fun hasFinished() = callback.hasFinished()
            })
            if (delivered && !failed && generation == stopGeneration.get()) {
                val updatedBook = if (completedBook?.discoverCharacters == true) {
                    val usable = descriptors().filter { it.usable }.associate { it.systemName to it.gender }
                    val hints = runCatching { rules.loadGenderHints() }.getOrDefault(app.noveltts.domain.GenderHintSet())
                    val globalNames = runCatching { app.noveltts.domain.RoleAliases.activeGlobalNames(rules.loadRoles()) }.getOrDefault(emptySet())
                    books.recordCompletedCandidates(completedBook, request.charSequenceText?.toString().orEmpty(), usable.keys, usable, hints, globalNames, completedCues)?.activeBook
                } else null
                val effectiveBook = updatedBook?.takeIf { it.id == completedBook?.id } ?: completedBook
                if (completedPolicy == app.noveltts.domain.UnattributedPolicy.INHERIT) {
                    app.noveltts.domain.DialogueSessionMemory.commit(
                        scope = "system",
                        bookId = effectiveBook?.id.orEmpty(),
                        bookRevision = effectiveBook?.revision.orEmpty(),
                        rolesDigest = completedRolesDigest,
                        carryover = completedCarryover,
                    )
                } else {
                    app.noveltts.domain.DialogueSessionMemory.clear("system")
                }
            }
        } catch (error: Exception) {
            session.fail()
            if (generation == stopGeneration.get()) safeError(callback)
            if (error is InterruptedException) Thread.currentThread().interrupt()
        } finally {
            if (active === session) active = null
            lease?.close(immediate = !allowWarm.get())
            if (activeWarmPolicy === allowWarm) activeWarmPolicy = null
            runCatching { wake.close() }
            DiagnosticsLog.key(Category.SPEECH, "系统请求 $requestId 回调结束",
                "done=$delivered error=$failed ${callbacks.summary()}")
        }
    }

    private fun prepareRequest(request: SynthesisRequest, session: SynthesisCallbackPump, generation: Long, requestId: String,
        allowWarm: AtomicBoolean,
        onPrepared: (SynthesisPlanBuilder.Snapshot, String, app.noveltts.domain.DialogueCarryover?, app.noveltts.domain.UnattributedPolicy) -> Unit): PlaybackSession.Lease? {
        val text = request.charSequenceText?.toString().orEmpty()
        if (text.isBlank()) { session.onComplete(); return null }
        val rate = (request.speechRate / 100f).coerceIn(0.25f, 4f)
        val pitch = (request.pitch / 100f).coerceIn(0.25f, 2f)
        // Android applies KEY_PARAM_VOLUME to playback. Role and voice gains remain in the plan.
        val volume = 1f
        DiagnosticsLog.key(Category.SPEECH, "系统请求 $requestId 已接收",
            "${DiagnosticsLog.textHint(text)} · inputRate=${request.speechRate}% inputPitch=${request.pitch}% · rate=$rate pitch=$pitch volume=$volume")
        val prepared = rules.withConfigurationLock {
            val config = settings.synthesisSnapshot()
            val descriptors = descriptors()
            check(descriptors.any { it.usable }) { "没有可用音色" }
            val narrator = descriptors.firstOrNull { it.systemName == config.narratorVoice && it.usable }
                ?: descriptors.firstOrNull { it.systemName == request.voiceName && it.usable }
                ?: descriptors.firstOrNull { it.systemName == config.systemVoice && it.usable }
                ?: descriptors.firstOrNull { it.usable && it.localeTag.startsWith("zh") }
                ?: descriptors.firstOrNull { it.usable }
            val dialogue = descriptors.firstOrNull { it.systemName == config.dialogueVoice && it.usable } ?: narrator
            val loadedRoles = rules.loadRoles()
            val library = books.prepare(descriptors.filter { it.usable }.mapTo(HashSet()) { it.systemName },
                descriptors.associate { it.systemName to it.gender }, rules.loadGenderHints())
            val activeBook = library.activeBook
            val cues = library.cues?.active
            val rolesDigest = app.noveltts.domain.DialogueSessionMemory.rolesDigest(loadedRoles, cues)
            val carryover = if (config.unattributedPolicy == app.noveltts.domain.UnattributedPolicy.INHERIT) {
                app.noveltts.domain.DialogueSessionMemory.peek(
                    scope = "system",
                    bookId = activeBook?.id.orEmpty(),
                    bookRevision = activeBook?.revision.orEmpty(),
                    rolesDigest = rolesDigest,
                )
            } else null
            Triple(SynthesisPlanBuilder.Snapshot(text,
                config.builtInRoles.withVoices(narrator?.systemName, dialogue?.systemName),
                loadedRoles, rules.loadReplacements(), config.punctuationFilter, descriptors,
                config.maxSegmentChars, config.unattributedPolicy, activeBook, carryover, cues), config, rolesDigest)
        }
        val (snapshot, config, rolesDigest) = prepared
        val plan = snapshot.build()
        if (generation != stopGeneration.get()) { session.stop(); return null }
        if (plan.segments.isEmpty()) { session.onComplete(); return null }
        val replacementTraces = plan.pipeline.replacements
        if (replacementTraces.isNotEmpty()) {
            val ruleNames = replacementTraces.map { it.ruleName.ifBlank { it.ruleId } }.distinct()
            val summary = ruleNames.take(8).joinToString("、") + if (ruleNames.size > 8) " 等 ${ruleNames.size} 条" else ""
            DiagnosticsLog.info(Category.SPEECH, "请求 $requestId 替换规则命中 ${replacementTraces.size} 次", "规则：$summary")
        }
        val attributionSummary = DiagnosticsLog.attributionSummary(
            plan.segments.asSequence().mapNotNull { it.segment.attribution },
        )
        if (attributionSummary.isNotEmpty()) {
            DiagnosticsLog.debug(
                Category.PIPELINE,
                "请求 $requestId 角色归属统计",
                attributionSummary,
            )
        }
        app.noveltts.audio.BgmCoordinator.onSystemTtsRequestStart(this, generation)
        onPrepared(snapshot, rolesDigest, plan.pipeline.nextCarryover, config.unattributedPolicy)
        dependencies.configureSynthesizer(config)
        val ruleName = snapshot.book?.name.orEmpty()
        fun isBgmCompanionActive(): Boolean {
            val bgm = app.noveltts.audio.BgmCoordinator.state.value
            return settings.bgmEnabled && bgm.isPlaying && !bgm.isPreview
        }
        fun systemNotification(
            planned: app.noveltts.engine.PlannedSegment,
            voiceName: String = planned.voice.displayName,
            fallbackReason: String? = planned.segment.fallbackReason,
        ): PlaybackNotificationState = PlaybackNotificationState(
            source = PlaybackNotificationSource.SYSTEM_TTS,
            speaker = planned.segment.roleName?.takeIf { it.isNotBlank() }
                ?: if (planned.segment.isDialogue) "默认对话" else "旁白",
            voiceName = voiceName,
            sentence = planned.segment.text,
            ruleName = ruleName,
            bgmActive = isBgmCompanionActive(),
            fallbackReason = fallbackReason,
        )
        val lease = PlaybackSession.open(
            context = this,
            requiresNetwork = plan.segments.any { it.voice.isOnline || it.standbyVoice?.isOnline == true },
            controls = PlaybackSession.Controls(onStop = {
                allowWarm.set(false)
                session.fail(TextToSpeech.ERROR_SERVICE, "notification-stop")
            }),
            mediaToken = null,
            initialNotification = systemNotification(plan.segments.first()),
        )
        try {
            session.attach(synthesizer.synthesize(plan.segments, rate, pitch, volume,
                session, options = config.options, requestId = requestId,
                systemTts = true,
                onProgress = { index, _, _ ->
                    plan.segments.getOrNull(index)?.let { lease.update(systemNotification(it)) }
                },
                onPlayback = object : app.noveltts.engine.SegmentPlaybackListener {
                    override fun onVoiceSelected(
                        index: Int,
                        voice: VoiceDescriptor,
                        fallbackReason: String?,
                    ) {
                        plan.segments.getOrNull(index)?.let {
                            lease.update(systemNotification(it, voice.displayName, fallbackReason))
                        }
                    }
                    override fun onPlaybackStart(index: Int) = Unit
                    override fun onPlaybackComplete(index: Int) = Unit
                },
                lookahead = plan.segments.any { it.voice.isOnline || it.standbyVoice?.isOnline == true },
                maxBatchChars = config.maxSegmentChars))
        } catch (error: Exception) {
            lease.close(immediate = !allowWarm.get())
            throw error
        }
        return lease
    }

    override fun onStop() {
        val nextGen = stopGeneration.incrementAndGet()
        activeWarmPolicy?.set(false)
        app.noveltts.audio.BgmCoordinator.onSystemTtsStop(nextGen)
        app.noveltts.domain.DialogueSessionMemory.clear("system")
        active?.stop()
        PlaybackSession.stop(null)
    }

    // ---- 内部辅助 ---------------------------------------------------------

    private fun invalidateVoices() { VoicePackEvents.invalidate() }

    private fun refreshVoices(): List<Voice> = descriptors().filter { it.usable }.mapNotNull { descriptor ->
        val locale = TtsLanguageProtocol.locale(descriptor.localeTag) ?: return@mapNotNull null
        runCatching { Voice(descriptor.systemName, locale, Voice.QUALITY_HIGH, Voice.LATENCY_NORMAL,
            descriptor.isOnline, emptySet()) }.getOrNull()
    }

    private fun descriptors(): List<VoiceDescriptor> = dependencies.voices()
    private fun matchLanguage(lang: String?, country: String?, variant: String?): Int {
        val voices = refreshVoices()
        if (voices.isEmpty() || lang.isNullOrBlank()) return TextToSpeech.LANG_NOT_SUPPORTED
        val matched = voices.filter { matches(it.locale, lang, country, variant) }
        if (matched.isEmpty()) return TextToSpeech.LANG_NOT_SUPPORTED
        return when {
            country.isNullOrEmpty() -> TextToSpeech.LANG_AVAILABLE
            variant.isNullOrEmpty() -> TextToSpeech.LANG_COUNTRY_AVAILABLE
            else -> TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE
        }
    }

    private fun matches(locale: Locale, lang: String?, country: String?, variant: String?): Boolean {
        return TtsLanguageProtocol.matches(locale, lang, country, variant)
    }

    private fun safeError(callback: SynthesisCallback) {
        runCatching {
            if (!callback.hasFinished()) { try { callback.error() } finally { callback.done() } }
        }.onFailure { Log.w(TAG, "callback.error failed", it) }
    }

    private companion object {
        const val TAG = "NovelTtsService"
    }
}

/** 每笔只保留最长和最后一次返回，区分长时间等待后拒收与另一次快速拒收。 */
internal class SystemAudioCallbackStats {
    private var calls = 0
    private var longest = 0
    private var maxNanos = 0L
    private var maxResult = 0
    private var lastNanos = 0L
    private var lastResult = 0

    fun record(nanos: Long, result: Int) {
        calls++
        lastNanos = nanos
        lastResult = result
        if (calls == 1 || nanos > maxNanos) {
            longest = calls
            maxNanos = nanos
            maxResult = result
        }
    }

    fun summary(): String {
        if (calls == 0) return "max-callback-ms=0 callbacks=0"
        return "max-callback-ms=${maxNanos / 1_000_000} callbacks=$calls max-callback-no=$longest max-result=$maxResult " +
            "last-callback-ms=${lastNanos / 1_000_000} last-result=$lastResult"
    }
}
