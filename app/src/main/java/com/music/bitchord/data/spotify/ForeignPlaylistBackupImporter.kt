package com.music.bitchord.data.spotify

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

/**
 * Reads playlist rows from supported music-app SQLite backups.
 *
 * Only playlist names and track metadata are read. Account tokens, downloads,
 * playback history, settings, and local file paths are never imported.
 */
internal object ForeignPlaylistBackupImporter {
    data class ExportedPlaylist(
        val title: String,
        val tracks: List<SpotifyImportTrack>,
    )

    data class Result(
        val sourceName: String,
        val playlists: List<ExportedPlaylist>,
    )

    private const val MAX_ARCHIVE_BYTES = 256L * 1024L * 1024L
    private const val MAX_DATABASE_BYTES = 256L * 1024L * 1024L
    private const val MAX_ARCHIVE_ENTRIES = 128
    private const val MAX_PLAYLISTS = 2_000
    private const val MAX_TRACKS = 20_000
    private val videoIdPattern = Regex("^[A-Za-z0-9_-]{11}$")

    fun parse(context: Context, uri: Uri, fileName: String): Result {
        val databaseFile = materializeDatabase(context, uri, fileName)
        return try {
            SQLiteDatabase.openDatabase(
                databaseFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY,
            ).use { database ->
                val columns = tableColumns(database)
                val family = detectFamily(columns)
                    ?: throw IllegalArgumentException(
                        "This database backup is not from a supported InnerTune, ViMusic, Kreate, SimpMusic, or Prism export.",
                    )
                val songs = readSongs(database, family, columns)
                val playlists = readPlaylists(database, family, columns, songs)
                require(playlists.size <= MAX_PLAYLISTS) {
                    "This backup contains more than $MAX_PLAYLISTS playlists."
                }
                val normalized = playlists
                    .mapNotNull { playlist ->
                        val tracks = playlist.tracks
                            .filter { it.title.isNotBlank() }
                            .distinctBy { it.title.trim().lowercase() to it.artist.trim().lowercase() }
                        tracks.takeIf(List<SpotifyImportTrack>::isNotEmpty)
                            ?.let { playlist.copy(tracks = it) }
                    }
                    .take(MAX_PLAYLISTS)
                require(normalized.isNotEmpty()) {
                    "No importable playlists or liked songs were found in this backup."
                }
                Result(sourceName = family, playlists = normalized)
            }
        } finally {
            databaseFile.delete()
        }
    }

    private fun materializeDatabase(context: Context, uri: Uri, fileName: String): File {
        val isArchive = fileName.substringAfterLast('.', "").lowercase() == "zip"
        val input = context.contentResolver.openInputStream(uri)
            ?: error("MusikKu could not open the selected backup.")
        val source = File(context.cacheDir, "playlist-import-${System.nanoTime()}.source")
        try {
            input.use { stream ->
                FileOutputStream(source).use { output ->
                    copyLimited(stream, output, MAX_ARCHIVE_BYTES)
                }
            }

            val target = File(context.cacheDir, "playlist-import-${System.nanoTime()}.db")
            try {
                if (!isArchive) {
                    source.copyTo(target, overwrite = true)
                    require(target.length() <= MAX_DATABASE_BYTES) { "The database backup is too large." }
                    return target
                }

                var found = false
                ZipInputStream(FileInputStream(source)).use { zip ->
                    var entries = 0
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        entries++
                        require(entries <= MAX_ARCHIVE_ENTRIES) {
                            "The backup archive contains too many files."
                        }
                        if (!entry.isDirectory &&
                            entry.name.substringAfterLast('/').substringAfterLast('\\')
                                .lowercase().let { it.endsWith(".db") || it.endsWith(".sqlite") }
                        ) {
                            FileOutputStream(target).use { output ->
                                copyLimited(zip, output, MAX_DATABASE_BYTES)
                            }
                            found = true
                            break
                        }
                        zip.closeEntry()
                    }
                }
                require(found) { "No SQLite database was found inside this ZIP backup." }
                return target
            } catch (error: Throwable) {
                target.delete()
                throw error
            }
        } finally {
            source.delete()
        }
    }

    private fun copyLimited(input: java.io.InputStream, output: java.io.OutputStream, limit: Long) {
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= limit) { "The selected backup exceeds the supported size limit." }
            output.write(buffer, 0, count)
        }
    }

    private fun tableColumns(database: SQLiteDatabase): Map<String, Set<String>> {
        val tables = mutableListOf<String>()
        database.rawQuery(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) tables += cursor.getString(0)
        }
        return tables.associate { table ->
            val columns = mutableSetOf<String>()
            database.rawQuery("PRAGMA table_info(${identifier(table)})", null).use { cursor ->
                while (cursor.moveToNext()) columns += cursor.getString(1).lowercase()
            }
            table.lowercase() to columns
        }
    }

    private fun detectFamily(tables: Map<String, Set<String>>): String? {
        fun has(table: String, vararg columns: String): Boolean =
            tables[table.lowercase()]?.containsAll(columns.map(String::lowercase)) == true

        return when {
            has("song", "id", "title", "liked") &&
                has("playlist", "id", "name") &&
                has("playlist_song_map", "playlistId", "songId", "position") -> "InnerTune"

            has("song", "id", "title", "likedAt", "totalPlayTimeMs") &&
                has("playlist", "id", "name") &&
                has("songplaylistmap", "songId", "playlistId", "position") -> "ViMusic"

            has("song", "id", "name", "origin", "duration") &&
                has("user", "id", "active_since") &&
                has("user_song", "user_id", "song_id", "liked_at") &&
                has("user_playlist", "user_id", "playlist_id", "name") &&
                has("song_playlist_map", "song_id", "playlist_id", "position") -> "Kreate"

            has("songs", "id", "title", "liked_at", "total_playtime") &&
                has("playlists", "id", "name") &&
                has("song_playlist_map", "song_id", "playlist_id", "position") -> "Kreate"

            has("song", "videoId", "title", "liked") &&
                has("local_playlist", "id", "title") &&
                (has("pair_song_local_playlist", "playlistId", "songId", "position") ||
                    has("local_playlist", "tracks")) -> "SimpMusic"

            has("songs", "id", "title", "artistName", "durationSec", "liked", "likedAt", "lastPlayed") &&
                has("play_events", "id", "songId", "timestamp", "playedMs") -> "Prism"

            else -> null
        }
    }

    private fun readSongs(
        database: SQLiteDatabase,
        family: String,
        tables: Map<String, Set<String>>,
    ): Map<String, SpotifyImportTrack> {
        val songs = LinkedHashMap<String, SpotifyImportTrack>()
        if (family == "Kreate" && "user_song" in tables && "song" in tables) {
            val userId = database.rawQuery(
                "SELECT id FROM user ORDER BY active_since DESC, last_seen DESC, id LIMIT 1",
                null,
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                ?: error("The Kreate backup has no active profile.")
            val sql = """
                SELECT s.id AS id, COALESCE(u.name, s.name) AS title, u.artists AS artists,
                       s.duration AS duration, s.is_explicit AS is_explicit
                FROM song s
                LEFT JOIN user_song u ON u.song_id = s.id AND u.user_id = ?
                WHERE s.origin = 'YOUTUBE'
            """.trimIndent()
            database.rawQuery(sql, arrayOf(userId)).use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.text("id") ?: continue
                    val title = cursor.text("title").orEmpty().trim()
                    if (title.isBlank()) continue
                    val artist = normalizeArtistField(cursor.text("artists").orEmpty())
                    val duration = cursor.text("duration")
                    require(songs.size < 100_000) { "This backup contains too many songs to import safely." }
                    songs[id] = SpotifyImportTrack(
                        title = title,
                        artist = artist,
                        durationMs = parseDuration(duration),
                    )
                }
            }
            return songs
        }

        val table = if (family == "Prism" || family == "Kreate" && "songs" in tables) "songs" else "song"
        readRows(database, table) { cursor ->
            val id = cursor.text("id", "videoId") ?: return@readRows
            val title = cursor.text("title", "name").orEmpty().trim()
            if (title.isBlank()) return@readRows
            val artist = cursor.text(
                "artistName", "artistsText", "artist", "artist_name", "artists",
            ).orEmpty().trim().let(::normalizeArtistField)
            val album = cursor.text("albumName", "albumTitle", "album_name", "album")
            val duration = cursor.text("durationText", "duration", "durationSec", "durationSeconds")
            require(songs.size < 100_000) { "This backup contains too many songs to import safely." }
            songs[id] = SpotifyImportTrack(
                title = title,
                artist = artist,
                durationMs = parseDuration(duration),
                album = album?.takeIf(String::isNotBlank),
            )
        }
        return songs
    }

    private fun readPlaylists(
        database: SQLiteDatabase,
        family: String,
        tables: Map<String, Set<String>>,
        songs: Map<String, SpotifyImportTrack>,
    ): List<ExportedPlaylist> {
        val memberMap = LinkedHashMap<String, MutableList<String>>()
        var playlistTable: String
        var playlistIdColumn: String
        var playlistTitleColumn: String
        var mappingTable: String? = null
        var mappingPlaylistColumn = ""
        var mappingSongColumn = ""

        when (family) {
            "InnerTune" -> {
                playlistTable = "playlist"
                playlistIdColumn = "id"
                playlistTitleColumn = "name"
                mappingTable = "playlist_song_map"
                mappingPlaylistColumn = "playlistId"
                mappingSongColumn = "songId"
            }
            "ViMusic" -> {
                playlistTable = "Playlist"
                playlistIdColumn = "id"
                playlistTitleColumn = "name"
                mappingTable = "SongPlaylistMap"
                mappingPlaylistColumn = "playlistId"
                mappingSongColumn = "songId"
            }
            "Kreate" -> {
                if ("user_song" in tables && "user_playlist" in tables) {
                    val userId = database.rawQuery(
                        "SELECT id FROM user ORDER BY active_since DESC, last_seen DESC, id LIMIT 1",
                        null,
                    ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                        ?: error("The Kreate backup has no active profile.")
                    playlistTable = "user_playlist"
                    playlistIdColumn = "playlist_id"
                    playlistTitleColumn = "name"
                    mappingTable = "song_playlist_map"
                    mappingPlaylistColumn = "playlist_id"
                    mappingSongColumn = "song_id"
                    val sql = "SELECT song_playlist_map.playlist_id AS playlist_id, song_playlist_map.song_id AS song_id FROM song_playlist_map " +
                        "JOIN user_playlist ON user_playlist.playlist_id = song_playlist_map.playlist_id " +
                        "WHERE user_playlist.user_id = ? ORDER BY song_playlist_map.playlist_id, song_playlist_map.position"
                    database.rawQuery(sql, arrayOf(userId)).use { cursor ->
                        while (cursor.moveToNext()) {
                            memberMap.getOrPut(cursor.getString(0)) { mutableListOf() } += cursor.getString(1)
                        }
                    }
                    val profilePlaylists = mutableListOf<ExportedPlaylist>()
                    readRows(database, playlistTable, "user_id = ?", arrayOf(userId)) { cursor ->
                        val id = cursor.text(playlistIdColumn) ?: return@readRows
                        val title = cursor.text(playlistTitleColumn).orEmpty().ifBlank { "Imported playlist" }
                        val ids = memberMap[id].orEmpty()
                        makePlaylist(title, ids, songs)?.let(profilePlaylists::add)
                    }
                    return profilePlaylists
                }
                playlistTable = "playlists"
                playlistIdColumn = "id"
                playlistTitleColumn = "name"
                mappingTable = "song_playlist_map"
                mappingPlaylistColumn = "playlist_id"
                mappingSongColumn = "song_id"
            }
            "SimpMusic" -> {
                playlistTable = "local_playlist"
                playlistIdColumn = "id"
                playlistTitleColumn = "title"
                if ("pair_song_local_playlist" in tables) {
                    mappingTable = "pair_song_local_playlist"
                    mappingPlaylistColumn = "playlistId"
                    mappingSongColumn = "songId"
                }
            }
            "Prism" -> {
                val liked = mutableListOf<String>()
                readRows(database, "songs", "liked = 1") { cursor ->
                    cursor.text("id")?.let(liked::add)
                }
                return listOfNotNull(makePlaylist("Prism · Liked songs", liked, songs))
            }
            else -> return emptyList()
        }

        if (mappingTable != null && mappingTable.lowercase() in tables) {
            val hasPosition = tables[mappingTable.lowercase()]?.contains("position") == true
            val orderBy = if (hasPosition) " ORDER BY ${identifier(mappingPlaylistColumn)}, position" else " ORDER BY rowid"
            val query = "SELECT ${identifier(mappingPlaylistColumn)}, ${identifier(mappingSongColumn)} " +
                "FROM ${identifier(mappingTable)}$orderBy"
            database.rawQuery(query, null).use { cursor ->
                while (cursor.moveToNext()) {
                    val playlistId = cursor.getString(0)
                    val songId = cursor.getString(1)
                    val members = memberMap.getOrPut(playlistId) { mutableListOf() }
                    require(members.size < MAX_TRACKS) {
                        "A playlist in this backup contains more than $MAX_TRACKS tracks."
                    }
                    members += songId
                }
            }
        } else if (family == "SimpMusic" && tables["local_playlist"]?.contains("tracks") == true) {
            readRows(database, "local_playlist") { cursor ->
                val id = cursor.text("id") ?: return@readRows
                val raw = cursor.text("tracks").orEmpty()
                memberMap[id] = jsonStringArray(raw)
            }
        }

        val result = mutableListOf<ExportedPlaylist>()
        readRows(database, playlistTable) { cursor ->
            val id = cursor.text(playlistIdColumn) ?: return@readRows
            val title = cursor.text(playlistTitleColumn).orEmpty().ifBlank { "Imported playlist" }
            makePlaylist(title, memberMap[id].orEmpty(), songs)?.let(result::add)
        }
        return result
    }

    private fun makePlaylist(
        title: String,
        ids: List<String>,
        songs: Map<String, SpotifyImportTrack>,
    ): ExportedPlaylist? {
        require(ids.size <= MAX_TRACKS) {
            "A playlist in this backup contains more than $MAX_TRACKS tracks."
        }
        val tracks = ids.mapNotNull { id -> songs[id] }
        return tracks.takeIf(List<SpotifyImportTrack>::isNotEmpty)?.let {
            ExportedPlaylist(title = title.trim().ifBlank { "Imported playlist" }, tracks = it)
        }
    }

    private fun jsonStringArray(value: String): MutableList<String> = runCatching {
        val json = JSONArray(value)
        MutableList(json.length()) { index -> json.optString(index) }.filter(String::isNotBlank).toMutableList()
    }.getOrDefault(mutableListOf())

    private fun normalizeArtistField(value: String): String {
        val trimmed = value.trim()
        if (!trimmed.startsWith("[")) return trimmed
        return runCatching {
            val array = JSONArray(trimmed)
            (0 until array.length()).mapNotNull { index ->
                val item = array.opt(index)
                when (item) {
                    is org.json.JSONObject -> item.optString("name").takeIf(String::isNotBlank)
                    is String -> item.takeIf(String::isNotBlank)
                    else -> null
                }
            }.joinToString(", ")
        }.getOrDefault(trimmed)
    }

    private fun parseDuration(value: String?): Long? {
        if (value.isNullOrBlank()) return null
        val parts = value.trim().split(':')
        if (parts.size in 2..3) {
            val numbers = parts.map { it.toLongOrNull() ?: return null }
            val seconds = if (numbers.size == 2) numbers[0] * 60 + numbers[1]
            else numbers[0] * 3_600 + numbers[1] * 60 + numbers[2]
            return (seconds * 1_000L).takeIf { it > 0 }
        }
        val number = value.toLongOrNull()?.takeIf { it > 0 } ?: return null
        return if (number > 10_000) number else number * 1_000L
    }

    private inline fun readRows(
        database: SQLiteDatabase,
        table: String,
        selection: String? = null,
        args: Array<String>? = null,
        block: (Cursor) -> Unit,
    ) {
        val sql = "SELECT * FROM ${identifier(table)}" + (selection?.let { " WHERE $it" } ?: "")
        database.rawQuery(sql, args).use { cursor ->
            while (cursor.moveToNext()) block(cursor)
        }
    }

    private fun Cursor.text(vararg names: String): String? {
        names.forEach { name ->
            val index = getColumnIndex(name)
            if (index >= 0 && !isNull(index)) return getString(index)
        }
        return null
    }

    private fun identifier(value: String): String = "\"${value.replace("\"", "\"\"")}\""
}
