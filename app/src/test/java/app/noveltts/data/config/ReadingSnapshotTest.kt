package app.noveltts.data.config

import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.domain.PipelineSegment
import app.noveltts.engine.PlannedSegment
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingSnapshotTest {
    private fun voice(id: String) = VoiceDescriptor(
        id, "pack", "pack", "fake", id, id, id, "zh-CN",
        0, false, 24000, 1f, 1f, 1f, "", false, true, null,
    )

    @Test
    fun snapshotDecodeAndInMemoryRebindPreserveTextAndApplyVisibleFallbacks() {
        val original = voice("original")
        val changed = voice("changed")
        val plan = listOf(
            PlannedSegment(
                PipelineSegment("替换后的正文。", true, original.systemName, "角色", "segment:1:0", "role", speechRate = 1.2f, speechVolume = 0.4f),
                original,
            ),
        )
        assertEquals(plan, ReadingSnapshot.decode(ReadingSnapshot.encode(plan), listOf(original, changed), "changed", "changed"))
        assertEquals(plan, ReadingSnapshot.rebind(plan, listOf(original, changed), "changed", "changed"))

        val removed = voice("removed")
        val replacement = voice("available")
        val missingPlan = listOf(PlannedSegment(PipelineSegment("原计划正文", false, removed.systemName, id = "stable"), removed))
        for (resolved in listOf(
            ReadingSnapshot.decode(ReadingSnapshot.encode(missingPlan), listOf(replacement), "available", ""),
            ReadingSnapshot.rebind(missingPlan, listOf(replacement), "available", ""),
        )) {
            assertEquals("原计划正文", resolved.single().segment.text)
            assertEquals("stable", resolved.single().segment.id)
            assertEquals("available", resolved.single().voice.systemName)
            assertNotNull(resolved.single().segment.fallbackReason)
        }
    }

    @Test
    fun writeQueueOrdersSessionsSkipsDuplicatesAndIsolatesFailures() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val events = mutableListOf<String>()
        val errors = mutableListOf<Exception>()
        ReadingWriteQueue(errors::add).use { queue ->
            queue.replace { entered.countDown(); check(release.await(3, TimeUnit.SECONDS)); events += "old" }
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            queue.progress(1, false) { events += "old:1" }
            queue.update { events += "standby" }
            queue.clear { events += "clear" }
            queue.replace { events += "new" }
            repeat(5) { queue.progress(1, false) { events += "new:1" } }
            queue.progress(1, true) { events += "new:error" }
            release.countDown()
            queue.awaitIdle()
            assertEquals(listOf("old", "old:1", "standby", "clear", "new", "new:1", "new:error"), events)
            assertTrue(errors.isEmpty())
        }

        val failEvents = mutableListOf<String>()
        val failErrors = mutableListOf<Exception>()
        ReadingWriteQueue(failErrors::add).use { queue ->
            queue.replace { error("snapshot commit failed") }
            queue.progress(4, false) { failEvents += "stale index" }
            queue.replace { failEvents += "new" }
            queue.progress(4, false) { failEvents += "new index" }
            queue.awaitIdle()
            assertEquals(listOf("new", "new index"), failEvents)
            assertEquals(1, failErrors.size)
        }
    }
}
