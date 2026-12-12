package com.music.bitchord

import com.music.bitchord.data.lyrics.CustomLyricsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class CustomLyricsStoreTest {
    @Test
    fun `saves reads and removes lyrics under a hashed track id`() {
        val root = Files.createTempDirectory("musikku-custom-lyrics").toFile()
        try {
            val trackId = "content://local/music/track:one"
            val raw = "[00:01.00]Hello\n[00:02.00]world"

            assertTrue(CustomLyricsStore.save(root, trackId, raw))
            assertTrue(CustomLyricsStore.has(root, trackId))
            assertEquals(raw, CustomLyricsStore.readRaw(root, trackId))
            assertEquals(listOf("Hello", "world"), CustomLyricsStore.read(root, trackId)?.map { it.text })
            assertNotEquals(trackId, CustomLyricsStore.fileFor(root, trackId).name)

            assertTrue(CustomLyricsStore.remove(root, trackId))
            assertFalse(CustomLyricsStore.has(root, trackId))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `rejects unparseable and over limit data`() {
        val root = Files.createTempDirectory("musikku-custom-lyrics-invalid").toFile()
        try {
            assertFalse(CustomLyricsStore.save(root, "track", ""))
            assertFalse(CustomLyricsStore.save(root, "track", "x".repeat(512 * 1024 + 1)))
            assertFalse(CustomLyricsStore.has(root, "track"))
        } finally {
            root.deleteRecursively()
        }
    }
}
