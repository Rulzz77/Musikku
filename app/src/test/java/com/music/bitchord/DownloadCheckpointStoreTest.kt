package com.music.bitchord

import com.music.bitchord.download.DownloadCheckpointStore
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadCheckpointStoreTest {

    @Test
    fun `matching rendition resumes from the saved file length`() {
        val root = Files.createTempDirectory("musikku-download-checkpoint").toFile()
        try {
            val first = DownloadCheckpointStore.open(root, "video-1", "youtube:140:webm")
            first.file.writeBytes(ByteArray(128))
            DownloadCheckpointStore.recordTotal(root, "video-1", "youtube:140:webm", 1_024L)

            val resumed = DownloadCheckpointStore.open(root, "video-1", "youtube:140:webm")
            assertEquals(128L, resumed.offset)
            assertEquals(1_024L, resumed.expectedTotal)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `changed rendition discards bytes rather than splicing streams`() {
        val root = Files.createTempDirectory("musikku-download-checkpoint").toFile()
        try {
            val first = DownloadCheckpointStore.open(root, "video-2", "youtube:140:webm")
            first.file.writeBytes(ByteArray(64))
            DownloadCheckpointStore.recordTotal(root, "video-2", "youtube:140:webm", 512L)

            val changed = DownloadCheckpointStore.open(root, "video-2", "youtube:251:webm")
            assertEquals(0L, changed.offset)
            assertNull(changed.expectedTotal)
            assertEquals(0L, changed.file.length())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `completed checkpoint remains available for final tagging and publish`() {
        val root = Files.createTempDirectory("musikku-download-checkpoint").toFile()
        try {
            val first = DownloadCheckpointStore.open(root, "video-3", "youtube:140:webm")
            first.file.writeBytes(ByteArray(256))
            DownloadCheckpointStore.recordTotal(root, "video-3", "youtube:140:webm", 256L)

            val complete = DownloadCheckpointStore.open(root, "video-3", "youtube:140:webm")
            assertEquals(256L, complete.offset)
            assertEquals(256L, complete.expectedTotal)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `non resumable sources never reuse previous partial bytes`() {
        val root = Files.createTempDirectory("musikku-download-checkpoint").toFile()
        try {
            val first = DownloadCheckpointStore.open(root, "source-track", null)
            first.file.writeBytes(ByteArray(80))
            val restarted = DownloadCheckpointStore.open(root, "source-track", null)
            assertEquals(0L, restarted.offset)
            assertEquals(0L, restarted.file.length())
            assertFalse(first.file.length() > 0L)
            assertTrue(restarted.file.exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
