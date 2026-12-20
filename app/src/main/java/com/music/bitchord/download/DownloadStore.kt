package com.music.bitchord.download

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.settings.AppSettings
import androidx.annotation.RequiresApi
import com.music.bitchord.data.model.Song
import java.io.File
import java.io.OutputStream
import java.util.UUID
import java.util.Locale

/**
 * Where a downloaded track goes, and how it gets there.
 *
 * The destination is the device's own Music folder, in a `BitChord`
 * subfolder — somewhere the file manager lists, other players can open, and a
 * user can back up or delete without going through this app. That choice is
 * what makes this class necessary at all: an app-private directory would be
 * four lines of [File], but a shared one crosses the scoped-storage line and
 * the two sides of that line have nothing in common.
 *
 * It goes through the audio collection rather than Downloads because that is
 * where audio belongs and where every other player on the device looks. What
 * first ruled Downloads out was narrower and is worth keeping on the record:
 * the files were `.webm` then — a container extension Android's own mime table
 * ties to video regardless of what MIME type this class declares for it — and a
 * Gallery app crawling Downloads for video-looking files does not care what a
 * column says otherwise. Nothing writes `.webm` any more (see [storable] and
 * `StreamResolver.resolveForDownload`), so that particular trap is behind us;
 * the conclusion it led to is still the right one.
 *
 *  - **API 29+** goes through [MediaStore]. There is no filesystem path to
 *    write to; the store mints a row, hands back a content uri, and the file
 *    exists at a location it chooses. `IS_PENDING` keeps the row invisible to
 *    everything else until the bytes are all there, so a cancelled download is
 *    never a half-file somebody can find and play.
 *  - **API 26–28** is a real path and a runtime permission. The file is written
 *    beside its final name with a `.part` suffix and renamed on completion,
 *    which is the same guarantee `IS_PENDING` gives for free above, and the
 *    media scanner is told afterwards or the file stays invisible to everything
 *    that reads the index rather than the disk.
 *
 * Neither side writes tags — this class only ever copies the bytes the server
 * on the other end sent. [MediaTagger] rewrites the finished file afterwards to
 * add them; the filename below is what every downloaded track carries
 * regardless of whether that rewrite finds a layout it recognises.
 */
object DownloadStore {

    private const val TAG = "BitChord"

    /** The subfolder of Music that everything lands in. */
    const val FOLDER = "BitChord"

    private val relativePath = "${Environment.DIRECTORY_MUSIC}/$FOLDER"

    /**
     * Whether saving needs `WRITE_EXTERNAL_STORAGE` asked for at runtime.
     *
     * Only below API 29. From there on the app writes through the media store,
     * which grants access to rows it created and needs no permission for them —
     * and the permission it would ask for isn't grantable anyway.
     *
     * Every version check in this file is written out inline rather than
     * routed through this, deliberately: lint reads an inline `SDK_INT`
     * comparison as a guard around the API-29 calls beside it and does not
     * read a boolean property the same way, so hiding the check behind a name
     * costs a `NewApi` error on the release build.
     */
    fun needsLegacyPermission(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    // ---- Naming -------------------------------------------------------------

    /**
     * What the file is called: `Artist - Title.ext`.
     *
     * Artist first because a Music folder is sorted by name and nothing
     * else — no tags to group by — so leading with the artist is the only thing
     * that puts an album back together in the listing.
     */
    fun fileNameFor(song: Song, extension: String): String {
        val artist = sanitise(song.artist)
        val title = sanitise(song.title)
        val stem = when {
            artist.isEmpty() -> title
            title.isEmpty() -> artist
            else -> "$artist - $title"
        }.ifEmpty { song.videoId }
        return "${stem.take(MAX_STEM_CHARS).trimEnd()}.$extension"
    }

    /**
     * Everything a FAT32 volume, the media store or a shell would each object
     * to for its own reasons, plus the whitespace that survives them.
     */
    private fun sanitise(raw: String): String = raw
        .replace(ILLEGAL, " ")
        .replace(WHITESPACE, " ")
        .trim()
        .trim('.')

    private val ILLEGAL = Regex("""[\\/:*?"<>|\x00-\x1F]""")
    private val WHITESPACE = Regex("""\s+""")

    /** Long enough for anything real, short of the 255-byte filename ceiling. */
    private const val MAX_STEM_CHARS = 120

    /** What a file of some codec is called and what the store is told it is. */
    class Storable(val extension: String, val mimeType: String)

    /**
     * How to file a track of [codec], or null if this device won't have it.
     *
     * A source that can serve lossless does not thereby serve something Android
     * will keep: the media store's audio collection accepts a closed list of
     * MIME types, and one it doesn't recognise is refused outright at [begin] —
     * which is a download that cannot start rather than one that sounds worse
     * than hoped.
     *
     * Only asked of manifests now, whose segments [ManifestFile] joins into one
     * of these. A plain file is named for what its opening bytes are — see
     * [Downloader.Container] — because a codec label alone can't tell raw ADTS
     * from AAC-in-MP4, and this table used to send every addon `aac` and `mp3`
     * to YouTube for want of an entry.
     *
     * Kept as a table rather than derived from the codec string because two of
     * these are not the identity mapping they look like. WAV's registered type
     * is `audio/x-wav` on Android, and ALAC ships inside an MP4 container, so an
     * ALAC file is an `.m4a` as far as both the store and [Mp4Tagger] are
     * concerned — the tagger works on the box tree and never asks what the
     * samples inside are.
     */
    fun storable(codec: String?): Storable? = when (codec?.lowercase(Locale.ROOT)?.trim()) {
        "flac", "x-flac" -> Storable("flac", "audio/flac")
        "wav", "x-wav", "wave" -> Storable("wav", "audio/x-wav")
        "alac", "m4a", "mp4", "eac3-joc", "ec3-joc", "dolby-atmos" -> Storable("m4a", "audio/mp4")
        else -> null
    }

    // ---- Lookup -------------------------------------------------------------

    /**
     * The uri of a file already saved under this name, or null.
     *
     * Worth asking before every download because the media store does not
     * refuse a duplicate — it silently renames it to `… (1)`, and a user who
     * taps download twice gets two copies rather than being told they already
     * have one.
     */
    fun existing(context: Context, name: String): Uri? =
        if (!AppSettings.exportDownloads.value) {
            privateFile(context, name).takeIf { it.exists() }?.let(Uri::fromFile)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            mediaStoreEntry(context, name)
        } else {
            legacyFile(name).takeIf { it.exists() }?.let(Uri::fromFile)
        }

    /**
     * A pending MediaStore row belongs to an unfinished transfer. Run this
     * once during process startup, when no transfer from the previous process
     * can still be active. Doing this per filename during begin() could delete
     * another worker's live pending row when two different ids share a title.
     */
    fun cleanupInterruptedPendingRows(context: Context) {
        // App-private .part files and incomplete HLS packages are not
        // byte-resumable. A process restart means no previous writer owns them.
        deleteInterruptedPartFiles(File(context.filesDir, "downloads"))
        deleteInterruptedPartFiles(runCatching { legacyDirectory() }.getOrNull())
        deleteIncompleteOfflineHlsPackages(File(context.filesDir, "offline-hls"))
        deleteInterruptedManifestTemps(context.cacheDir)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val stale = mutableListOf<Uri>()
        runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.MediaColumns._ID),
                "(${MediaStore.MediaColumns.RELATIVE_PATH} = ? OR " +
                    "${MediaStore.MediaColumns.RELATIVE_PATH} = ?) AND " +
                    "${MediaStore.MediaColumns.IS_PENDING} = 1",
                arrayOf(relativePath, "$relativePath/"),
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    stale += MediaStore.Audio.Media.EXTERNAL_CONTENT_URI.buildUpon()
                        .appendPath(cursor.getLong(0).toString())
                        .build()
                }
            }
        }.onFailure { Log.w(TAG, "could not inspect interrupted download rows: ${it.message}") }
        stale.forEach { uri ->
            runCatching { context.contentResolver.delete(uri, null, null) }
                .onFailure { Log.w(TAG, "could not discard interrupted download $uri: ${it.message}") }
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun mediaStoreEntry(context: Context, name: String): Uri? = runCatching {
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.IS_PENDING} = 0 AND " +
                "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND " +
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
            arrayOf(name, "%$FOLDER%"),
            null,
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI.buildUpon()
                .appendPath(cursor.getLong(0).toString())
                .build()
        }
    }.onFailure { Log.w(TAG, "media store lookup failed for $name: ${it.message}") }.getOrNull()

    /**
     * Whether [uri] still names a file that is there.
     *
     * The record of what has been downloaded is kept by this app, but the files
     * are not this app's to keep: they sit in a folder built for the user to
     * manage, and one deleted from a file manager leaves the record behind
     * claiming a download that no longer exists. Cheap to ask, and the answer
     * is what stops the menu offering to delete nothing.
     */
    fun exists(context: Context, uri: Uri): Boolean = runCatching {
        if (uri.scheme == "file") return uri.path?.let { File(it).exists() } == true
        context.contentResolver.openFileDescriptor(uri, "r")?.use { true } == true
    }.getOrDefault(false)

    fun delete(context: Context, uri: Uri): Boolean = runCatching {
        if (uri.scheme == "file") {
            uri.path?.let { path ->
                val file = File(path)
                if (file.name == "playlist.m3u8" && file.parentFile?.parentFile?.name == "offline-hls") {
                    file.parentFile?.deleteRecursively() == true
                } else file.delete()
            } == true
        } else {
            context.contentResolver.delete(uri, null, null) > 0
        }
    }.onFailure { Log.w(TAG, "could not delete $uri: ${it.message}") }.getOrDefault(false)

    // ---- Writing ------------------------------------------------------------

    /**
     * A destination that exists but is not yet a file anyone else can see.
     *
     * Every path out of here is either [commit] or [abort]; there is no third
     * option, because the thing being protected against is a partial file
     * surviving a failure and looking like a whole one.
     */
    class Pending internal constructor(
        private val context: Context,
        val uri: Uri,
        val name: String,
        private val stagingFile: File?,
        private val directPart: File?,
        private val destination: File?,
        private val mediaStore: Boolean,
        private val scanLegacy: Boolean,
    ) {
        /** Tag the staged file or the hidden destination before it is published. */
        val tagUri: Uri
            get() = (stagingFile ?: directPart)?.let(Uri::fromFile) ?: uri

        /**
         * Resumable YouTube streams and direct sources with a strong ETag write
         * to a durable private checkpoint. Other routes retain the original
         * direct pending-row/.part behaviour, avoiding an extra full-size copy
         * where no safe byte checkpoint is possible.
         */
        fun openStream(append: Boolean = false): OutputStream {
            val file = stagingFile ?: directPart
            if (file != null) {
                val parent = file.parentFile ?: error("No download directory")
                if (!parent.exists() && !parent.mkdirs()) error("Could not create download directory")
                return java.io.FileOutputStream(file, append)
            }
            return context.contentResolver.openOutputStream(uri)
                ?: error("Could not open $name for writing")
        }

        /** Publish a complete, tagged file; never expose a partial export. */
        fun commit(): Uri {
            val stage = stagingFile
            if (stage != null) {
                if (!stage.isFile || stage.length() <= 0L) error("The downloaded file is empty")
                val result = when {
                    mediaStore -> {
                        val output = context.contentResolver.openOutputStream(uri, "w")
                            ?: error("Could not publish $name to Music")
                        stage.inputStream().use { input -> output.use { input.copyTo(it) } }
                        context.contentResolver.update(
                            uri,
                            ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                            null,
                            null,
                        )
                        uri
                    }
                    destination != null -> {
                        val parent = destination.parentFile ?: error("No destination folder")
                        if (!parent.exists() && !parent.mkdirs()) error("Could not create ${parent.path}")
                        val temporary = File(parent, ".${destination.name}.${UUID.randomUUID()}.part")
                        try {
                            stage.inputStream().use { input ->
                                temporary.outputStream().use { output -> input.copyTo(output) }
                            }
                            if (destination.exists() && !destination.delete()) {
                                error("Could not replace ${destination.name}")
                            }
                            if (!temporary.renameTo(destination)) {
                                error("Could not finish writing ${destination.name}")
                            }
                        } finally {
                            temporary.delete()
                        }
                        if (scanLegacy) {
                            MediaScannerConnection.scanFile(
                                context,
                                arrayOf(destination.absolutePath),
                                null,
                                null,
                            )
                        }
                        Uri.fromFile(destination)
                    }
                    else -> error("No download destination")
                }
                stage.delete()
                return result
            }

            val part = directPart
            if (part != null && destination != null) {
                if (!part.isFile || part.length() <= 0L) error("The downloaded file is empty")
                if (!part.renameTo(destination)) error("Could not finish writing $name")
                if (scanLegacy) {
                    MediaScannerConnection.scanFile(
                        context,
                        arrayOf(destination.absolutePath),
                        null,
                        null,
                    )
                }
                return Uri.fromFile(destination)
            }

            if (mediaStore) {
                context.contentResolver.update(
                    uri,
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                    null,
                    null,
                )
                return uri
            }
            error("No download destination")
        }

        /** A retry keeps resumable checkpoint bytes; direct non-resumable .part files are discarded. */
        fun abort() {
            if (stagingFile == null) directPart?.delete()
            if (mediaStore) {
                runCatching { context.contentResolver.delete(uri, null, null) }
            }
        }
    }

    /**
     * Reserve [name] and return somewhere to write it.
     *
     * @throws IllegalStateException if the folder or the store row can't be
     *   made — a failure worth surfacing, since every one of them means the
     *   download cannot start rather than that it might not finish.
     */
    /** Reserve a destination for a resumable transfer's private checkpoint file. */
    fun begin(
        context: Context,
        name: String,
        mimeType: String,
        stagingFile: File,
    ): Pending {
        val stagingParent = stagingFile.parentFile ?: error("No staging directory")
        if (!stagingParent.exists() && !stagingParent.mkdirs()) {
            error("Could not create download staging directory")
        }
        val exporting = AppSettings.exportDownloads.value
        if (!exporting) {
            return Pending(
                context, Uri.fromFile(privateFile(context, name)), name,
                stagingFile, null, privateFile(context, name), mediaStore = false, scanLegacy = false,
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val uri = createMediaStoreRow(context, name, mimeType)
            return Pending(context, uri, name, stagingFile, null, null, mediaStore = true, scanLegacy = false)
        }
        val target = legacyFile(name)
        val parent = target.parentFile ?: error("No Music folder on this device")
        if (!parent.exists() && !parent.mkdirs()) error("Could not create ${parent.path}")
        return Pending(
            context, Uri.fromFile(target), name,
            stagingFile, null, target, mediaStore = false, scanLegacy = true,
        )
    }

    /**
     * Reserve a destination without byte checkpoints. This keeps the original
     * low-storage path for add-on streams and local-cache copies: they write
     * directly to the hidden MediaStore row or a sibling .part file.
     */
    fun begin(context: Context, name: String, mimeType: String): Pending {
        if (!AppSettings.exportDownloads.value) {
            val target = privateFile(context, name)
            val parent = target.parentFile ?: error("No download folder")
            if (!parent.exists() && !parent.mkdirs()) error("Could not create ${parent.path}")
            val part = File(parent, ".${name}.part")
            part.delete()
            return Pending(
                context, Uri.fromFile(target), name,
                null, part, target, mediaStore = false, scanLegacy = false,
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val uri = createMediaStoreRow(context, name, mimeType)
            return Pending(context, uri, name, null, null, null, mediaStore = true, scanLegacy = false)
        }

        val target = legacyFile(name)
        val parent = target.parentFile ?: error("No Music folder on this device")
        if (!parent.exists() && !parent.mkdirs()) error("Could not create ${parent.path}")
        val part = File(parent, "${name}.part")
        part.delete()
        return Pending(
            context, Uri.fromFile(target), name,
            null, part, target, mediaStore = false, scanLegacy = true,
        )
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun createMediaStoreRow(context: Context, name: String, mimeType: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return runCatching {
            context.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
        }.getOrElse { cause ->
            Log.w(TAG, "the media store refused $mimeType for $name: ${cause.message}")
            error("Android won't store ${name.substringAfterLast('.', mimeType)} files in Music")
        } ?: error("Could not create $name in Music")
    }

    @Suppress("DEPRECATION")
    private fun legacyDirectory() =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), FOLDER)

    private fun legacyFile(name: String) = File(legacyDirectory(), name)

    private fun privateFile(context: Context, name: String) =
        File(File(context.filesDir, "downloads"), name)
}

/** Removes only unfinished transfer files; complete saved audio is never touched. */
internal fun deleteInterruptedPartFiles(directory: File?): Int {
    if (directory == null || !directory.isDirectory) return 0
    return directory.listFiles()
        .orEmpty()
        .filter { it.isFile && it.name.endsWith(".part", ignoreCase = true) }
        .count { file -> runCatching { file.delete() }.getOrDefault(false) }
}

/** Incomplete HLS packages have no final local playlist and cannot be played. */
internal fun deleteIncompleteOfflineHlsPackages(directory: File?): Int {
    if (directory == null || !directory.isDirectory) return 0
    return directory.listFiles()
        .orEmpty()
        .filter {
            it.isDirectory &&
                !File(it, "playlist.m3u8").isFile &&
                !File(it, ".resume-manifest").isFile
        }
        .count { packageDir -> runCatching { packageDir.deleteRecursively() }.getOrDefault(false) }
}

/** Manifest FLAC assembly uses unique cacheDir temp files that cannot be resumed. */
internal fun deleteInterruptedManifestTemps(cacheDir: File?): Int {
    if (cacheDir == null || !cacheDir.isDirectory) return 0
    return cacheDir.listFiles()
        .orEmpty()
        .filter { it.isFile && it.name.startsWith("manifest-") && it.name.endsWith(".flac") }
        .count { file -> runCatching { file.delete() }.getOrDefault(false) }
}
