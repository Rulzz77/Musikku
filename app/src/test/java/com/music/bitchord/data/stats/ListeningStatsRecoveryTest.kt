package com.music.bitchord.data.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ListeningStatsRecoveryTest {

    @Test
    fun `preserves exact unreadable bucket bytes and is idempotent`() {
        val root = Files.createTempDirectory("musikku-listening-recovery").toFile()
        try {
            val source = File(root, "2026-12.json").apply {
                writeText("""{"month":"2026-12","broken":""")
            }
            val recovery = File(root, "listening.recovery")

            assertTrue(preserveUnreadableBucket(source, recovery))
            assertTrue(preserveUnreadableBucket(source, recovery))

            val snapshots = recovery.listFiles().orEmpty().filter { it.name.endsWith(".corrupt") }
            assertEquals(1, snapshots.size)
            assertEquals(source.readBytes().toList(), snapshots.single().readBytes().toList())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `keeps distinct damaged revisions instead of overwriting recovery data`() {
        val root = Files.createTempDirectory("musikku-listening-recovery-revisions").toFile()
        try {
            val source = File(root, "2026-12.json")
            val recovery = File(root, "listening.recovery")
            source.writeText("first damaged payload")
            assertTrue(preserveUnreadableBucket(source, recovery))

            source.writeText("second damaged payload")
            assertTrue(preserveUnreadableBucket(source, recovery))

            val snapshots = recovery.listFiles().orEmpty().filter { it.name.endsWith(".corrupt") }
            assertEquals(2, snapshots.size)
            assertTrue(snapshots.any { it.readText() == "first damaged payload" })
            assertTrue(snapshots.any { it.readText() == "second damaged payload" })
        } finally {
            root.deleteRecursively()
        }
    }
}
