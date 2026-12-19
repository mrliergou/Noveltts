package app.noveltts.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import app.noveltts.data.AtomicFiles
import app.noveltts.engine.Category
import app.noveltts.engine.DiagnosticsLog
import app.noveltts.engine.edge.Mp3PcmDecoder
import app.noveltts.engine.online.OnlineWav
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/** 切章音效预设。 */
enum class ChapterSfxPreset(val label: String) {
    PAGE_TURN("纸张翻页"),
    WIND_CHIME("清脆风铃"),
    WOOD_BLOCK("木鱼轻敲"),
    PIANO_FINALE("钢琴落幕"),
    OLD_BOOKSHOP("旧日书店"),
    STAGE_CURTAIN("戏台散场"),
    STORYTELLER_BLOCK("说书惊堂木"),
    CUSTOM("自定义音频");

    companion object {
        val DEFAULT: ChapterSfxPreset = PAGE_TURN

        fun fromStorage(raw: String?): ChapterSfxPreset =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: DEFAULT
    }
}

/**
 * 24 kHz 16-bit 单声道切章音效生成器、自定义短音频转码器与冷却守卫。
 */
object ChapterSfx {
    const val SAMPLE_RATE = 24_000
    const val MAX_CUSTOM_BYTES = SAMPLE_RATE * 2 * 3 // 最长 3 秒（144,000 字节）
    const val TRAILING_SILENCE_BYTES = SAMPLE_RATE * 2 * 80 / 1000 // 80 ms 间隔
    private const val COOLDOWN_MS = 10_000L

    private val lastTriggeredAtMs = AtomicLong(0L)

    fun customFile(context: Context): File = File(File(context.applicationContext.filesDir, "sfx"), "chapter.pcm")

    /** 冷却防连发：10 秒内只触发一次。 */
    fun tryAcquireCooldown(nowMs: Long = System.currentTimeMillis()): Boolean {
        while (true) {
            val prev = lastTriggeredAtMs.get()
            if (prev > 0L && nowMs - prev in 0 until COOLDOWN_MS) return false
            if (lastTriggeredAtMs.compareAndSet(prev, nowMs)) return true
        }
    }

    /** 加载并按音量缩放（支持 0–200% 增益并做 16-bit 防溢出限幅）24 kHz 16-bit mono PCM（含末尾 80 ms 静音缓冲）。 */
    fun loadPcm(preset: ChapterSfxPreset, volumePercent: Int, customFile: File? = null): ByteArray {
        val gain = volumePercent.coerceIn(0, 200) / 100f
        if (gain <= 0f) return ByteArray(0)
        val raw = when (preset) {
            ChapterSfxPreset.PAGE_TURN -> generatePageTurn()
            ChapterSfxPreset.WIND_CHIME -> generateWindChime()
            ChapterSfxPreset.WOOD_BLOCK -> generateWoodBlock()
            ChapterSfxPreset.PIANO_FINALE,
            ChapterSfxPreset.OLD_BOOKSHOP,
            ChapterSfxPreset.STAGE_CURTAIN,
            ChapterSfxPreset.STORYTELLER_BLOCK -> loadRecording(preset)
            ChapterSfxPreset.CUSTOM -> {
                if (customFile != null && customFile.isFile && customFile.length() in 2..MAX_CUSTOM_BYTES) {
                    runCatching { customFile.readBytes() }.getOrElse { generatePageTurn() }
                } else {
                    generatePageTurn()
                }
            }
        }
        val out = ByteArray(raw.size + TRAILING_SILENCE_BYTES)
        var i = 0
        while (i + 1 < raw.size) {
            val lo = raw[i].toInt() and 0xFF
            val hi = raw[i + 1].toInt() shl 8
            val sample = (hi or lo).toShort().toInt()
            val scaled = (sample * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[i] = (scaled and 0xFF).toByte()
            out[i + 1] = ((scaled shr 8) and 0xFF).toByte()
            i += 2
        }
        return out
    }

    private fun loadRecording(preset: ChapterSfxPreset): ByteArray {
        val path = "/chapter_sfx/${preset.name.lowercase()}.wav"
        return try {
            val wav = ChapterSfx::class.java.getResourceAsStream(path)?.use { it.readBytes() }
                ?: error("缺少内置音效 $path")
            OnlineWav.decode(wav, volume = 1f, checkActive = {})
        } catch (e: Exception) {
            DiagnosticsLog.warn(Category.SPEECH, "无法读取「${preset.label}」，暂用翻页声", e.message)
            generatePageTurn()
        }
    }

    /** 从 SAF URI 导入短音频（WAV/MP3），一次性转码为 24 kHz 16-bit mono PCM（最长 3 秒）落盘。 */
    fun importCustomAudio(context: Context, uri: Uri): File {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val buf = ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            var total = 0
            while (true) {
                val n = input.read(chunk)
                if (n <= 0) break
                total += n
                require(total <= 5 * 1024 * 1024) { "自定义音效文件不能超过 5 MB" }
                buf.write(chunk, 0, n)
            }
            buf.toByteArray()
        } ?: error("无法读取所选音频文件")
        require(bytes.size >= 16) { "音频文件内容为空" }

        val pcm = if (bytes.size >= 4 && bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte()
        ) {
            val out = ByteArrayOutputStream()
            val stream = OnlineWav.Stream(volume = 1f, checkActive = {}) { chunk ->
                val remaining = MAX_CUSTOM_BYTES - out.size()
                if (remaining > 0) out.write(chunk, 0, minOf(remaining, chunk.size))
            }
            stream.feed(bytes, 0, bytes.size)
            stream.finish()
            out.toByteArray()
        } else {
            val out = ByteArrayOutputStream()
            val decoder = Mp3PcmDecoder.Stream(
                gain = 1f,
                deadlineNanos = app.noveltts.engine.ElapsedClock.nanos() + 10_000_000_000L,
                cancelled = { out.size() >= MAX_CUSTOM_BYTES },
            ) { chunk ->
                val remaining = MAX_CUSTOM_BYTES - out.size()
                if (remaining > 0) out.write(chunk, 0, minOf(remaining, chunk.size))
            }
            try {
                decoder.feed(bytes)
                decoder.finish()
            } finally {
                decoder.close()
            }
            out.toByteArray()
        }
        require(pcm.size >= 480) { "未能从所选文件解码出有效音频，请选择 WAV 或 MP3 短音频" }
        val evenSize = pcm.size and 1.inv()
        val trimmed = if (evenSize == pcm.size) pcm else pcm.copyOf(evenSize)
        val target = customFile(context)
        AtomicFiles.writeBytes(target, trimmed)
        return target
    }

    /** 在后台线程试听一次切章音效。 */
    fun previewSync(preset: ChapterSfxPreset, volumePercent: Int, customFile: File?) {
        val pcm = loadPcm(preset, volumePercent, customFile)
        if (pcm.isEmpty()) return
        val minBuf = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(maxOf(minBuf, pcm.size))
            .build()
        try {
            track.write(pcm, 0, pcm.size)
            track.play()
            val durationMs = (pcm.size.toLong() * 1000L) / (SAMPLE_RATE * 2L) + 120L
            Thread.sleep(durationMs)
        } finally {
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    /** 纸张翻页：~420 ms 柔和带通滤波噪声 + 柔和起落包络。 */
    internal fun generatePageTurn(): ByteArray {
        val samples = SAMPLE_RATE * 420 / 1000
        val out = ByteArray(samples * 2)
        val rng = Random(20261212)
        var lp = 0.0
        var prev = 0.0
        for (i in 0 until samples) {
            val t = i.toDouble() / samples
            val env = sin(PI * t) * exp(-2.2 * (t - 0.35) * (t - 0.35) / 0.18)
            val white = rng.nextDouble(-1.0, 1.0)
            lp += 0.22 * (white - lp)
            val bp = lp - prev * 0.85
            prev = lp
            val v = (bp * env * 14000.0).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return out
    }

    /** 清脆风铃：~520 ms 双音高泛音衰减正弦。 */
    internal fun generateWindChime(): ByteArray {
        val samples = SAMPLE_RATE * 520 / 1000
        val out = ByteArray(samples * 2)
        for (i in 0 until samples) {
            val sec = i.toDouble() / SAMPLE_RATE
            val attack = minOf(1.0, sec / 0.008)
            val decay = exp(-sec * 7.5)
            val wave = 0.65 * sin(2.0 * PI * 1046.5 * sec) +
                0.25 * sin(2.0 * PI * 1567.98 * sec) +
                0.10 * sin(2.0 * PI * 2093.0 * sec)
            val v = (wave * attack * decay * 12000.0).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return out
    }

    /** 木鱼轻敲：~320 ms 温暖低频共振。 */
    internal fun generateWoodBlock(): ByteArray {
        val samples = SAMPLE_RATE * 320 / 1000
        val out = ByteArray(samples * 2)
        for (i in 0 until samples) {
            val sec = i.toDouble() / SAMPLE_RATE
            val attack = minOf(1.0, sec / 0.004)
            val decay = exp(-sec * 14.0)
            val wave = 0.75 * sin(2.0 * PI * 420.0 * sec) + 0.25 * sin(2.0 * PI * 840.0 * sec)
            val v = (wave * attack * decay * 14000.0).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return out
    }
}
