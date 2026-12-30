package app.noveltts.rules

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import app.noveltts.data.settings.SettingsStore
import app.noveltts.data.voicepack.VoicePackStore
import app.noveltts.data.voicepack.VoiceRegistry
import app.noveltts.forward.ForwardConfig
import app.noveltts.forward.ForwardServer
import app.noveltts.service.PlaybackSession
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject

/** Explicit, reversible system-framework regression probe; no rule, package or credential writes. */
internal object AuditDeviceProbe {
    fun checkForwardAdmission(context: Context, store: SettingsStore = SettingsStore(context)) {
        val loopback = InetAddress.getByName("127.0.0.1")
        val port = ServerSocket(0, 1, loopback).use { it.localPort }
        val server = ForwardServer(context)
        try {
            check(server.start(ForwardConfig(enabled = true, port = port, token = UUID.randomUUID().toString()))) {
                server.lastError.orEmpty()
            }
            store.withConfigurationLock {
                // Keep the first socket open. The second must be served and stop must close the first before unlock.
                Socket(loopback, port).use { first ->
                    first.soTimeout = 2_000
                    Socket(loopback, port).use { second ->
                        second.soTimeout = 2_000
                        second.getOutputStream().write("GET /audit-probe HTTP/1.1\r\n\r\n".toByteArray())
                        val status = second.getInputStream().bufferedReader().readLine()
                        check(status?.startsWith("HTTP/1.1 404 ") == true) { "Second client received $status" }
                    }
                    server.stop()
                    val closed = try { first.getInputStream().read() == -1 } catch (_: SocketException) { true }
                    check(closed) { "Pending client survived stop" }
                }
            }
        } finally {
            server.shutdown()
        }
    }

    fun run(context: Context): Bundle {
        val report = JSONObject().put("startedAt", System.currentTimeMillis())
        val store = SettingsStore(context)
        val keys = listOf("edgeEndpoint", "maxRetryCount", "cacheEnabled", "silenceBetweenSegmentsMs", "narratorVoice", "dialogueVoice")
        val original = store.snapshot().filterKeys { it in keys }
        var client: TextToSpeech? = null
        val cases = JSONArray()
        report.put("cases", cases)
        val output = File(context.filesDir, "audit-probe-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            checkForwardAdmission(context, store)
            report.put("forwardAdmissionPassed", true)
            val ready = CountDownLatch(1)
            var initialized = false
            client = TextToSpeech(context, { initialized = it == TextToSpeech.SUCCESS; ready.countDown() }, context.packageName)
            check(ready.await(20, TimeUnit.SECONDS) && initialized) { "TTS initialization failed" }
            val tts = client
            check(tts.setSpeechRate(1f) == TextToSpeech.SUCCESS)
            check(tts.setPitch(1f) == TextToSpeech.SUCCESS)
            val descriptors = VoiceRegistry(context, VoicePackStore(context)).voices(store.hasLicense())
            val edge = descriptors.first { it.usable && it.engineCode == "edgetts" }
            val offline = descriptors.first { it.usable && it.engineCode == "microsoft" }
            store.commitValues(mapOf("cacheEnabled" to false, "maxRetryCount" to 0))
            fun voice(id: String) {
                check(tts.setVoice(tts.voices.first { it.name == id }) == TextToSpeech.SUCCESS)
                store.commitValues(mapOf("narratorVoice" to id, "dialogueVoice" to id))
            }
            fun request(name: String, text: String, mode: String = "file", volume: Float = 1f): JSONObject {
                val completed = CountDownLatch(1)
                val began = CountDownLatch(1)
                val events = java.util.Collections.synchronizedList(mutableListOf<String>())
                val terminal = AtomicReference<String?>()
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String) { events += "start"; began.countDown() }
                    override fun onDone(id: String) { events += "done"; terminal.set("done"); completed.countDown() }
                    @Deprecated("Platform callback") override fun onError(id: String) { onError(id, -1) }
                    override fun onError(id: String, code: Int) { events += "error:$code"; terminal.set("error"); completed.countDown() }
                    override fun onStop(id: String, interrupted: Boolean) { events += "stop:$interrupted"; terminal.set("stop"); completed.countDown() }
                })
                val file = File(output, "$name.wav")
                val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume) }
                val start = android.os.SystemClock.elapsedRealtime()
                val accepted = if (mode == "file") tts.synthesizeToFile(text, params, file, name)
                    else tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, name)
                check(accepted == TextToSpeech.SUCCESS) { "$name rejected by client" }
                if (mode == "stop" || mode == "notification") {
                    check(began.await(30, TimeUnit.SECONDS)) { "$name did not start" }
                    if (mode == "stop") tts.stop() else PlaybackSession.stop(PlaybackSession.currentId())
                }
                check(completed.await(40, TimeUnit.SECONDS)) { "$name never received a terminal callback" }
                val result = JSONObject().put("name", name).put("terminal", terminal.get())
                    .put("events", JSONArray(events.toList())).put("elapsedMs", android.os.SystemClock.elapsedRealtime() - start)
                    .put("bytes", file.length())
                cases.put(result)
                return result
            }
            voice(edge.systemName)
            store.commitValues(mapOf("edgeEndpoint" to "wss://127.0.0.1:1", "silenceBetweenSegmentsMs" to 0))
            check(request("failure-before-start", "系统错误回调验证。").getString("terminal") == "error")
            store.commitValues(mapOf("edgeEndpoint" to SettingsStore.DEFAULT_EDGE_ENDPOINT))
            voice(offline.systemName)
            val text = "系统回调验证第一句。系统回调验证第二句。"
            val baseline = request("silence-zero", text)
            check(baseline.getString("terminal") == "done")
            store.commitValues(mapOf("silenceBetweenSegmentsMs" to 2000))
            val silence = request("silence-2000", text)
            check(silence.getString("terminal") == "done")
            check(silence.getLong("bytes") - baseline.getLong("bytes") == 96_000L) { "Incorrect two-second silence size" }
            val half = request("framework-volume-half", text, volume = 0.5f)
            check(half.getString("terminal") == "done")
            check(File(output, "silence-2000.wav").readBytes().contentEquals(File(output, "framework-volume-half.wav").readBytes())) { "Framework volume leaked into synthesized PCM" }
            check(request("empty", "   ").getString("terminal") == "done")
            check(request("platform-stop", text.repeat(3), "stop").getString("terminal") == "stop")
            check(request("notification-stop", text.repeat(3), "notification").getString("terminal") == "error")
            check(request("after-stop-recovery", text).getString("terminal") == "done")
            report.put("ok", true)
        } catch (error: Throwable) {
            report.put("ok", false).put("error", error.stackTraceToString().take(2500))
        } finally {
            client?.stop(); client?.shutdown()
            runCatching {
                store.commitValues(keys.associateWith { original[it] })
                check(store.snapshot().filterKeys { it in keys } == original)
            }.onFailure { report.put("restoreError", it.javaClass.simpleName).put("ok", false) }
            File(output, "report.json").writeText(report.toString(2))
        }
        return Bundle().apply {
            putBoolean("ok", report.optBoolean("ok"))
            putString("report", "${output.name}/report.json")
            putString("summary", report.toString())
        }
    }
}
