package app.noveltts.runtime

import android.content.Context
import app.noveltts.audio.ChapterSfx
import app.noveltts.audio.ChapterSfxPreset
import app.noveltts.data.cache.AudioCache
import app.noveltts.data.config.BookRolesRepository
import app.noveltts.data.config.RulesRepository
import app.noveltts.data.config.configurationLazy
import app.noveltts.data.settings.SettingsStore
import app.noveltts.data.settings.SynthesisSettings
import app.noveltts.data.voicepack.VoiceCatalog
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.data.voicepack.VoiceOverrides
import app.noveltts.data.voicepack.VoicePackStore
import app.noveltts.data.voicepack.VoiceRegistry
import app.noveltts.engine.EngineManager
import app.noveltts.engine.MultiSegmentSynthesizer
import app.noveltts.engine.RetryPolicy
import app.noveltts.service.SynthesisWakeGuard
import java.io.File

/** One owner per app player, system service or HTTP backend; never a shared synthesis session. */
class EntryDependencies private constructor(context: Context, suppliedSettings: SettingsStore?) : AutoCloseable {
    private val app = context.applicationContext
    // 统一与 CONFIGURATION_LOCK 共享可重入锁，杜绝 settings/registry 初始化与 VoiceCatalog 反向加锁死锁。
    val settings by configurationLazy { suppliedSettings ?: SettingsStore(app) }
    val packs by configurationLazy { VoicePackStore(app) }
    val registry by configurationLazy { VoiceRegistry(app, packs) }
    val rules by configurationLazy { RulesRepository(app) }
    val books by configurationLazy { BookRolesRepository(app) }
    val overrides by configurationLazy { VoiceOverrides(app) }
    private val enginesDelegate = configurationLazy { EngineManager(app, settings) }
    val engines by enginesDelegate
    private val synthesizerDelegate = configurationLazy {
        MultiSegmentSynthesizer(engines, spoolDir = File(app.cacheDir, "spool"),
            cacheDir = File(app.cacheDir, AudioCache.DIR_NAME),
            cacheMaxMb = settings.cacheMaxMb, cacheEnabled = settings.cacheEnabled,
            wakeLease = { SynthesisWakeGuard.acquire(app) })
    }
    val synthesizer by synthesizerDelegate
    internal val catalog by configurationLazy { VoiceCatalog(load = { registry.voices(settings.hasLicense()) }) }

    fun voices(): List<VoiceDescriptor> = catalog.voices()

    fun configureSynthesizer(config: SynthesisSettings) {
        synthesizer.configure(RetryPolicy(config.maxRetryCount + 1), config.silenceBetweenSegmentsMs, config.options.timeoutSec)
        synthesizer.configureCache(config.cacheEnabled, config.cacheMaxMb)
        synthesizer.configureChapterSfx(
            enabled = settings.chapterSfxEnabled,
            preset = ChapterSfxPreset.fromStorage(settings.chapterSfxPreset),
            volumePercent = settings.chapterSfxVolume,
            customFile = ChapterSfx.customFile(app),
        )
    }

    override fun close() {
        if (synthesizerDelegate.isInitialized()) synthesizer.shutdown()
        else if (enginesDelegate.isInitialized()) engines.shutdown()
    }

    companion object {
        fun create(context: Context, settings: SettingsStore? = null) = EntryDependencies(context, settings)
    }
}
