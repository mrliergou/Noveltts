package app.noveltts.data.cache

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AudioCacheTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var root: File
    private lateinit var cache: AudioCache

    @Before
    fun setUp() {
        root = temp.newFolder(AudioCache.DIR_NAME)
        cache = AudioCache(root, maxBytes = 1_000L)
    }

    private fun commit(key: String, bytes: Int, modified: Long? = null): File {
        val tmp = cache.beginWrite(key)
        tmp.writeBytes(ByteArray(bytes) { index -> index.toByte() })
        assertTrue(cache.commitWrite(tmp, key))
        val file = File(root, "$key.pcm")
        if (modified != null) assertTrue(file.setLastModified(modified))
        return file
    }

    @Test
    fun cacheKeyIncludesEveryInputAndRevisionWithoutBoundaryCollision() {
        val base = cacheKey("voice-1", 50, 25, 80, "你好", "m1:a1")
        assertEquals(base, cacheKey("voice-1", 50, 25, 80, "你好", "m1:a1"))
        assertEquals(64, base.length)
        assertNotEquals(base, cacheKey("voice-2", 50, 25, 80, "你好", "m1:a1"))
        assertNotEquals(base, cacheKey("voice-1", 51, 25, 80, "你好", "m1:a1"))
        assertNotEquals(base, cacheKey("voice-1", 50, 25, 80, "你好", "m2:a1"))
        assertNotEquals(cacheKey("a", 1, 2, 3, "\u0000b"), cacheKey("a\u0000b", 1, 2, 3, ""))
    }

    @Test
    fun writeLookupInvalidateEvictAndDisabledModesBehaveAtomically() {
        val audio = ByteArray(480) { (it % 256).toByte() }
        val tmp = cache.beginWrite("key-a")
        tmp.writeBytes(audio)
        assertTrue(cache.commitWrite(tmp, "key-a"))
        assertTrue(audio.contentEquals(requireNotNull(cache.lookup("key-a")).readBytes()))
        assertTrue(cache.invalidate("key-a"))
        assertNull(cache.lookup("key-a"))

        val broken = File(root, "broken.pcm").apply { writeBytes(ByteArray(3)) }
        assertNull(cache.lookup("broken"))
        assertFalse(broken.exists())

        val oldest = commit("oldest", 500, modified = 1_000L)
        val middle = commit("middle", 400, modified = 2_000L)
        val newest = commit("newest", 300, modified = 3_000L)
        cache.evictIfNeeded()
        assertFalse(oldest.exists())
        assertTrue(middle.exists() && newest.exists())
        assertEquals(700L, cache.totalBytes())

        cache.enabled = false
        val offTmp = cache.beginWrite("off").apply { writeBytes(ByteArray(64)) }
        assertFalse(cache.commitWrite(offTmp, "off"))
        assertFalse(offTmp.exists())
    }

    @Test
    fun activeReadsPendingWritesAndCacheManagerProtectVoicepacksAndSpool() {
        val cacheRoot = temp.newFolder("cache-root")
        val audioDir = File(cacheRoot, AudioCache.DIR_NAME).apply { mkdirs() }
        File(cacheRoot, "legacy.mp3").writeBytes(ByteArray(10))
        File(cacheRoot, "half.tmp").writeBytes(ByteArray(20))
        val spool = File(cacheRoot, "spool/segment-1.pcm").apply { parentFile?.mkdirs(); writeBytes(ByteArray(40)) }
        val pack = File(cacheRoot, "voicepacks/pack-a/audio.pcm").apply { parentFile?.mkdirs(); writeBytes(ByteArray(50)) }

        val writer = AudioCache(audioDir, 1024)
        val tmp = writer.beginWrite("audio").apply { writeBytes(ByteArray(128) { it.toByte() }) }
        assertTrue(writer.commitWrite(tmp, "audio"))

        val reader = requireNotNull(writer.acquireRead("audio"))
        AudioCache(audioDir, 0).evictIfNeeded()
        assertEquals(2, CacheManager.clear(cacheRoot).fileCount) // deletes legacy.mp3 + half.tmp, keeps active audio.pcm
        assertEquals(128, reader.input.readBytes().size)
        reader.close()
        assertEquals(1, CacheManager.clear(cacheRoot).fileCount)
        assertTrue(spool.exists() && pack.exists())

        val pending = writer.beginWrite("pending").apply { writeBytes(ByteArray(64)) }
        AudioCache(audioDir, 0).evictIfNeeded()
        assertTrue(pending.exists())
        writer.abortWrite(pending)
        assertFalse(pending.exists())
    }
}
