package app.noveltts.rules

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import app.noveltts.domain.BuiltInRoleSettings
import app.noveltts.domain.PipelineLimitException
import app.noveltts.domain.ReplacementRule
import app.noveltts.domain.RuleRuntime
import app.noveltts.domain.TextPipeline
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Run explicitly with am instrument only after device installation is authorized. */
class RulesProcessProbe : Instrumentation() {
    private var probeArguments = Bundle()

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        probeArguments = arguments ?: Bundle()
        start()
    }

    override fun onStart() {
        val mode = probeArguments.getString("mode")
        if (mode == "audit") {
            val result = AuditDeviceProbe.run(targetContext)
            finish(if (result.getBoolean("ok")) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
            return
        }
        val report = Bundle()
        try {
            if (mode == "forward-admission") {
                report.putString("stage", mode)
                AuditDeviceProbe.checkForwardAdmission(targetContext)
                report.putBoolean("forwardAdmissionPassed", true)
                report.putBoolean("ok", true)
                finish(Activity.RESULT_OK, report)
                return
            }
            val roles = BuiltInRoleSettings()
            report.putString("stage", "initial")
            val initial = TextPipeline.build("worker healthy", roles, emptyList(), emptyList(), false)
            check(initial.segments.isNotEmpty())
            report.putBoolean("initialPassed", true)

            report.putString("stage", "preview-timeout")
            val started = System.nanoTime()
            val slow = ReplacementRule(name = "deadline-probe", find = "a+a+a+a+a+a+a+a+b", replaceWith = "x", isRegex = true)
            val failed = runCatching {
                RuleRuntime.preview { TextPipeline.build("a".repeat(30_000), roles, emptyList(), listOf(slow), false) }
            }
            val elapsed = (System.nanoTime() - started) / 1_000_000
            check(failed.isFailure && elapsed < 5_000) { "Preview was not bounded: ${elapsed}ms" }
            report.putLong("timeoutElapsedMs", elapsed)

            report.putString("stage", "preview-recovery")
            val recovered = TextPipeline.build("worker recovered", roles, emptyList(), emptyList(), false)
            check(recovered.segments.single().text == "worker recovered")
            report.putBoolean("previewRecoveryPassed", true)

            report.putString("stage", "planning-timeout")
            val planStarted = System.nanoTime()
            val planFailed = runCatching { TextPipeline.build("a".repeat(30_000), roles, emptyList(), listOf(slow), false) }
            val planElapsed = (System.nanoTime() - planStarted) / 1_000_000
            check(planFailed.isFailure && planElapsed < 13_000) { "Planning was not bounded: ${planElapsed}ms" }
            report.putLong("planningTimeoutElapsedMs", planElapsed)

            report.putString("stage", "planning-recovery")
            check(TextPipeline.build("planning recovered", roles, emptyList(), emptyList(), false).segments.isNotEmpty())

            report.putString("stage", "interruption-recovery")
            val cancelled = CountDownLatch(1)
            val interrupted = AtomicBoolean()
            val request = Thread {
                try {
                    TextPipeline.build("a".repeat(30_000), roles, emptyList(), listOf(slow), false)
                } catch (_: PipelineLimitException) {
                    interrupted.set(Thread.currentThread().isInterrupted)
                } finally {
                    cancelled.countDown()
                }
            }
            request.start()
            Thread.sleep(500)
            request.interrupt()
            check(cancelled.await(3, TimeUnit.SECONDS) && interrupted.get()) { "Cancellation did not preserve interruption" }
            check(TextPipeline.build("cancellation recovered", roles, emptyList(), emptyList(), false).segments.isNotEmpty())
            report.putBoolean("interruptionRecoveryPassed", true)

            report.putString("stage", "complete")
            report.putBoolean("ok", true)
            finish(Activity.RESULT_OK, report)
        } catch (error: Throwable) {
            report.putBoolean("ok", false)
            report.putString("error", error.stackTraceToString().take(3000))
            finish(Activity.RESULT_CANCELED, report)
        }
    }
}
