package com.music.bitchord.data

import android.content.Context
import android.util.AtomicFile
import com.music.bitchord.data.model.Song
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException

/**
 * Small persistent snapshot of the phone's MediaStore audio rows.
 *
 * The cache contains only the columns LocalMediaRepository reads from MediaStore;
 * download IDs are deliberately re-bound on each read because Downloads can change
 * without any MediaStore row changing. Writes are atomic so a process death never
 * leaves a half-written library index.
 */
internal object LocalMusicIndexCache {
    private const val FILE_NAME = "local-music-index-v1.bin"
    private const val MAGIC = 0x4D4B4C49 // "MKLI"
    private const val VERSION = 1
    private const val MAX_RECORDS = 100_000
    private const val MAX_FIELD_BYTES = 1_048_576
    private const val MAX_FILE_BYTES = 32L * 1024L * 1024L

    private data class MemorySnapshot(
        val key: String,
        val fingerprint: Long,
        val songs: List<Song>,
    )

    @Volatile
    private var memory: MemorySnapshot? = null

    @Synchronized
    fun load(context: Context, key: String, fingerprint: Long): List<Song>? {
        memory?.takeIf { it.key == key && it.fingerprint == fingerprint }?.let { return it.songs }
        val baseFile = File(context.applicationContext.filesDir, FILE_NAME)
        if (baseFile.length() !in 1..MAX_FILE_BYTES) return null
        val atomic = AtomicFile(baseFile)
        val songs = runCatching {
            DataInputStream(BufferedInputStream(atomic.openRead())).use { input ->
                if (input.readInt() != MAGIC || input.readInt() != VERSION) return null
                if (readString(input) != key || input.readLong() != fingerprint) return null
                val count = input.readInt()
                if (count !in 0..MAX_RECORDS) throw IOException("Invalid local library size: $count")
                buildList(count) {
                    repeat(count) {
                        val uri = readString(input) ?: throw IOException("Missing local media URI")
                        add(
                            Song(
                                videoId = uri,
                                title = readString(input).orEmpty(),
                                artist = readString(input).orEmpty(),
                                thumbnailUrl = readString(input),
                                durationText = readString(input),
                                albumName = readString(input),
                                localUri = uri,
                                localPath = readString(input),
                                localDateAddedSeconds = readNullableLong(input),
                                localDateModifiedSeconds = readNullableLong(input),
                                trackNumber = readNullableInt(input),
                            ),
                        )
                    }
                }
            }
        }.getOrNull() ?: return null
        memory = MemorySnapshot(key, fingerprint, songs)
        return songs
    }

    @Synchronized
    fun save(context: Context, key: String, fingerprint: Long, songs: List<Song>) {
        val rows = songs.filter { !it.localUri.isNullOrBlank() }
        if (rows.size > MAX_RECORDS) return

        val atomic = AtomicFile(File(context.applicationContext.filesDir, FILE_NAME))
        val stream = runCatching { atomic.startWrite() }.getOrNull() ?: return
        try {
            val output = DataOutputStream(BufferedOutputStream(stream))
            output.writeInt(MAGIC)
            output.writeInt(VERSION)
            writeString(output, key)
            output.writeLong(fingerprint)
            output.writeInt(rows.size)
            rows.forEach { song ->
                writeString(output, song.localUri)
                writeString(output, song.title)
                writeString(output, song.artist)
                writeString(output, song.thumbnailUrl)
                writeString(output, song.durationText)
                writeString(output, song.albumName)
                writeString(output, song.localPath)
                writeNullableLong(output, song.localDateAddedSeconds)
                writeNullableLong(output, song.localDateModifiedSeconds)
                writeNullableInt(output, song.trackNumber)
            }
            output.flush()
            atomic.finishWrite(stream)
            if (File(context.applicationContext.filesDir, FILE_NAME).length() > MAX_FILE_BYTES) {
                atomic.delete()
                memory = null
                return
            }
            memory = MemorySnapshot(key, fingerprint, rows.map { song ->
                song.copy(videoId = song.localUri ?: song.videoId)
            })
        } catch (_: Exception) {
            atomic.failWrite(stream)
        }
    }

    private fun writeString(output: DataOutputStream, value: String?) {
        if (value == null) {
            output.writeInt(-1)
            return
        }
        val bytes = value.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_FIELD_BYTES) { "Local media field is too large" }
        output.writeInt(bytes.size)
        output.write(bytes)
    }

    private fun readString(input: DataInputStream): String? {
        val size = input.readInt()
        if (size == -1) return null
        if (size !in 0..MAX_FIELD_BYTES) throw IOException("Invalid local media field size: $size")
        val bytes = ByteArray(size)
        input.readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    private fun writeNullableLong(output: DataOutputStream, value: Long?) {
        output.writeBoolean(value != null)
        if (value != null) output.writeLong(value)
    }

    private fun readNullableLong(input: DataInputStream): Long? =
        if (input.readBoolean()) input.readLong() else null

    private fun writeNullableInt(output: DataOutputStream, value: Int?) {
        output.writeBoolean(value != null)
        if (value != null) output.writeInt(value)
    }

    private fun readNullableInt(input: DataInputStream): Int? =
        if (input.readBoolean()) input.readInt() else null
}

/** Stable, order-sensitive fingerprint of MediaStore's row IDs and mtimes. */
internal object LocalMusicIndexFingerprint {
    private const val OFFSET_BASIS = -3750763034362895579L
    private const val PRIME = 1099511628211L

    fun start(): Long = OFFSET_BASIS

    fun add(current: Long, id: Long, modifiedSeconds: Long): Long =
        ((current xor id) * PRIME xor modifiedSeconds) * PRIME

    fun finish(current: Long, rowCount: Long): Long =
        (current xor rowCount) * PRIME
}
