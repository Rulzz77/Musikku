package com.music.bitchord.download

import android.content.Context
import java.io.File
import java.security.MessageDigest

/**
 * A private, durable checkpoint for one in-flight audio transfer.
 *
 * Only stable stream identity and byte counts are persisted; signed stream
 * URLs and request headers are deliberately never written to disk.
 */
internal data class DownloadCheckpoint(
    val file: File,
    val offset: Long,
    val expectedTotal: Long?,
)

internal object DownloadCheckpointStore {
    private const val DIRECTORY = "download-checkpoints"

    fun open(context: Context, videoId: String, identity: String?): DownloadCheckpoint =
        open(File(context.filesDir, DIRECTORY), videoId, identity)

    internal fun open(directory: File, videoId: String, identity: String?): DownloadCheckpoint {
        val (part, metadata) = files(directory, videoId)
        if (!directory.exists() && !directory.mkdirs()) {
            error("Could not create download checkpoint directory")
        }

        // A source without a stable identity cannot safely reuse old bytes.
        if (identity.isNullOrBlank()) {
            part.delete()
            metadata.delete()
            if (!part.exists() && !part.createNewFile()) error("Could not create partial download")
            return DownloadCheckpoint(part, 0L, null)
        }

        val identityHash = digest(identity)
        val lines = runCatching { metadata.readLines() }.getOrDefault(emptyList())
        var expectedTotal = lines.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0L }
        val matchingIdentity = lines.firstOrNull() == identityHash
        var offset = part.takeIf { matchingIdentity && it.isFile }?.length() ?: 0L

        if (!matchingIdentity || !part.isFile || (offset > 0L && expectedTotal == null) ||
            (expectedTotal != null && offset > expectedTotal)
        ) {
            part.delete()
            offset = 0L
            expectedTotal = null
            writeMetadata(metadata, identityHash, null)
        }

        if (!part.exists() && !part.createNewFile()) error("Could not create partial download")
        return DownloadCheckpoint(part, offset, expectedTotal)
    }

    fun recordTotal(context: Context, videoId: String, identity: String?, total: Long) =
        recordTotal(File(context.filesDir, DIRECTORY), videoId, identity, total)

    internal fun recordTotal(directory: File, videoId: String, identity: String?, total: Long) {
        if (identity.isNullOrBlank() || total <= 0L) return
        val (_, metadata) = files(directory, videoId)
        writeMetadata(metadata, digest(identity), total)
    }

    fun reset(context: Context, videoId: String, identity: String?): DownloadCheckpoint =
        reset(File(context.filesDir, DIRECTORY), videoId, identity)

    internal fun reset(directory: File, videoId: String, identity: String?): DownloadCheckpoint {
        if (!directory.exists() && !directory.mkdirs()) {
            error("Could not create download checkpoint directory")
        }
        val (part, metadata) = files(directory, videoId)
        part.delete()
        metadata.delete()
        if (!part.createNewFile()) error("Could not create partial download")
        if (!identity.isNullOrBlank()) writeMetadata(metadata, digest(identity), null)
        return DownloadCheckpoint(part, 0L, null)
    }

    fun discard(context: Context, videoId: String) =
        discard(File(context.filesDir, DIRECTORY), videoId)

    internal fun discard(directory: File, videoId: String) {
        val (part, metadata) = files(directory, videoId)
        part.delete()
        metadata.delete()
    }

    private fun files(directory: File, videoId: String): Pair<File, File> {
        val key = digest(videoId)
        return File(directory, "$key.part") to File(directory, "$key.meta")
    }

    private fun writeMetadata(file: File, identityHash: String, total: Long?) {
        val temporary = File(file.parentFile, "${file.name}.tmp")
        temporary.writeText("$identityHash\n${total ?: -1L}\n")
        if (file.exists() && !file.delete()) {
            temporary.delete()
            error("Could not replace download checkpoint metadata")
        }
        if (!temporary.renameTo(file)) {
            temporary.delete()
            error("Could not save download checkpoint metadata")
        }
    }

    private fun digest(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }
}
