package app.noveltts.runtime

import android.content.Context
import app.noveltts.data.cache.AudioCache
import app.noveltts.data.config.BookRolesRepository
import app.noveltts.data.config.RulesRepository
import app.noveltts.data.settings.SettingsStore
import app.noveltts.data.voicepack.VoiceOverrides
import app.noveltts.data.voicepack.VoicePackStore
import app.noveltts.data.voicepack.VoiceRegistry
import app.noveltts.engine.EngineManager
import app.noveltts.engine.MultiSegmentSynthesizer
import java.io.File

/** One owner per app player, system service or HTTP backend; never a shared synthesis session. */
class EntryDependencies private constructor(context: Context, suppliedSettings: SettingsStore?) : AutoCloseable {
    private val app = context.applicationContext
    val settings by lazy { suppliedSettings ?: SettingsStore(app) }
    val packs by lazy { VoicePackStore(app) }
    val registry by lazy { VoiceRegistry(app, packs) }
    val rules by lazy { RulesRepository(app) }
    val books by lazy { BookRolesRepository(app) }
    val overrides by lazy { VoiceOverrides(app) }
    private val enginesDelegate = lazy { EngineManager(app, settings) }
    val engines by enginesDelegate
    private val synthesizerDelegate = lazy {
        MultiSegmentSynthesizer(engines, spoolDir = File(app.cacheDir, "spool"),
            cacheDir = File(app.cacheDir, AudioCache.DIR_NAME),
            cacheMaxMb = settings.cacheMaxMb, cacheEnabled = settings.cacheEnabled)
    }
    val synthesizer by synthesizerDelegate

    fun usableVoiceIds(): Set<String> = registry.voices(settings.hasLicense(), settings.localTtsEnginePackage)
        .filter { it.usable }.mapTo(HashSet()) { it.systemName }

    override fun close() {
        if (synthesizerDelegate.isInitialized()) synthesizer.shutdown()
        else if (enginesDelegate.isInitialized()) engines.shutdown()
    }

    companion object {
        fun create(context: Context, settings: SettingsStore? = null) = EntryDependencies(context, settings)
    }
}
