package app.noveltts.audio

import app.noveltts.data.config.BgmPlayMode
import app.noveltts.data.config.BgmTrack
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BgmQueueTest {

    private val sampleTracks = listOf(
        BgmTrack(id = "t1", uri = "content://bgm/1", displayName = "一.mp3"),
        BgmTrack(id = "t2", uri = "content://bgm/2", displayName = "二.mp3"),
        BgmTrack(id = "t3", uri = "content://bgm/3", displayName = "三.mp3"),
    )

    @Test
    fun sequentialWrapsForwardAndBackward() {
        val queue = BgmQueue(Random(1))
        assertEquals("t1", queue.update(sampleTracks, BgmPlayMode.SEQUENTIAL)?.id)
        assertEquals("t2", queue.onTrackCompleted()?.id)
        assertEquals("t3", queue.onTrackCompleted()?.id)
        assertEquals("t1", queue.onTrackCompleted()?.id)
        assertEquals("t3", queue.previous()?.id)
    }

    @Test
    fun singleLoopRepeatsOnCompleteButManualNextAdvances() {
        val queue = BgmQueue(Random(2))
        assertEquals("t1", queue.update(sampleTracks, BgmPlayMode.SINGLE_LOOP)?.id)
        assertEquals("t1", queue.onTrackCompleted()?.id)
        assertEquals("t2", queue.next()?.id)
        assertEquals("t2", queue.onTrackCompleted()?.id)
    }

    @Test
    fun shuffleVisitsEveryTrackAndAvoidsImmediateRepeatAcrossRounds() {
        val queue = BgmQueue(Random(42))
        val first = queue.update(sampleTracks, BgmPlayMode.SHUFFLE)!!
        val round1 = listOf(first.id, queue.onTrackCompleted()!!.id, queue.onTrackCompleted()!!.id)
        assertEquals(setOf("t1", "t2", "t3"), round1.toSet())
        val firstOfRound2 = queue.onTrackCompleted()!!
        assertNotEquals(round1.last(), firstOfRound2.id)
    }

    @Test
    fun skipFailedStopsAfterAllTracksFail() {
        val queue = BgmQueue(Random(3))
        queue.update(sampleTracks, BgmPlayMode.SEQUENTIAL)
        assertEquals("t2", queue.skipFailed()?.id)
        assertEquals("t3", queue.skipFailed()?.id)
        assertNull(queue.skipFailed())
    }

    @Test
    fun shuffleSkipFailedVisitsEveryDistinctTrackBeforeGivingUp() {
        val queue = BgmQueue(Random(7))
        val first = queue.update(sampleTracks, BgmPlayMode.SHUFFLE)!!
        val second = queue.skipFailed()!!
        val third = queue.skipFailed()!!
        assertEquals(setOf("t1", "t2", "t3"), setOf(first.id, second.id, third.id))
        assertNull(queue.skipFailed())
    }
}
