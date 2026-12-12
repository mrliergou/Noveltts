package app.noveltts.data.config

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BgmPlaylistRepositoryTest {

    @Test
    fun roundTripsTracksFoldersAndClampsVolume() {
        val dir = Files.createTempDirectory("bgm-repo-test").toFile()
        try {
            val repo = BgmPlaylistRepository(dir)
            val saved = repo.save(
                BgmPlaylist(
                    tracks = listOf(
                        BgmTrack(id = "a", uri = "content://bgm/a", displayName = "雨声.mp3", volumePercent = 250),
                        BgmTrack(id = "b", uri = "content://bgm/b", displayName = "钢琴.flac", volumePercent = -5, treeUri = "content://tree/1"),
                    ),
                    folders = listOf(BgmFolder(uri = "content://tree/1", displayName = "配乐")),
                ),
            )
            assertEquals(200, saved.tracks[0].volumePercent)
            assertEquals(0, saved.tracks[1].volumePercent)

            val loaded = repo.load()
            assertEquals(saved, loaded)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun migratesLegacySingleUriWhenPlaylistMissing() {
        val dir = Files.createTempDirectory("bgm-legacy-test").toFile()
        try {
            val repo = BgmPlaylistRepository(dir)
            val migrated = repo.load(legacyUri = "content://com.android.externalstorage/document/primary%3AMusic%2Ftheme.mp3")
            assertEquals(1, migrated.tracks.size)
            assertEquals("theme.mp3", migrated.tracks.single().displayName)
            assertTrue(dir.resolve(BgmPlaylistRepository.FILE).exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
