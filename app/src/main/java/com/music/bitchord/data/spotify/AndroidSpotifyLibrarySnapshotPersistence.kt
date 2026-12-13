package com.music.bitchord.data.spotify

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * Atomic device-local persistence for Spotify library snapshots.
 *
 * Only a SHA-256 account key and public playlist/track metadata are stored.
 * The Spotify SP_DC cookie and all derived tokens remain in AuthStore/WebView.
 */
class AndroidSpotifyLibrarySnapshotPersistence(context: Context) : SpotifyLibrarySnapshotPersistence {
    private val lock = Any()
    private val file = AtomicFile(
        File(context.applicationContext.filesDir, "spotify-library-cache/snapshots.json"),
    )

    override fun load(accountKey: String): SpotifyLibrarySnapshot? = synchronized(lock) {
        if (accountKey.isBlank() || !file.baseFile.isFile) return@synchronized null
        if (file.baseFile.length() > MAX_FILE_BYTES) {
            file.delete()
            return@synchronized null
        }
        try {
            val raw = file.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (raw.toByteArray(Charsets.UTF_8).size > MAX_FILE_BYTES) {
                file.delete()
                return@synchronized null
            }
            val root = JSONObject(raw)
            if (root.optInt("schema", -1) != SCHEMA || root.optString("accountKey") != accountKey) {
                return@synchronized null
            }

            val playlists = root.optJSONArray("playlists")?.let(::decodePlaylists)
            val playlistSnapshot = playlists?.let {
                SpotifyLibraryCachedValue(it, root.optLong("playlistsCheckedAtMs", 0L))
            }
            val tracksByPlaylist = linkedMapOf<String, SpotifyLibraryCachedValue<List<SpotifyTrack>>>()
            val trackSnapshots = root.optJSONObject("tracks")
            if (trackSnapshots != null) {
                val keys = trackSnapshots.keys()
                while (keys.hasNext()) {
                    val playlistId = keys.next()
                    val item = trackSnapshots.optJSONObject(playlistId) ?: continue
                    val tracks = item.optJSONArray("items")?.let(::decodeTracks) ?: continue
                    tracksByPlaylist[playlistId] = SpotifyLibraryCachedValue(
                        tracks,
                        item.optLong("checkedAtMs", 0L),
                    )
                }
            }
            SpotifyLibrarySnapshot(
                playlists = playlistSnapshot,
                tracksByPlaylist = tracksByPlaylist,
            )
        } catch (_: Exception) {
            // This is disposable cache data; a corrupt cache must not affect
            // manual match decisions, downloads, or user-owned playlists.
            file.delete()
            null
        }
    }

    override fun save(accountKey: String, snapshot: SpotifyLibrarySnapshot): Boolean = synchronized(lock) {
        if (accountKey.isBlank()) return@synchronized false
        val root = JSONObject()
            .put("schema", SCHEMA)
            .put("accountKey", accountKey)
            .put("playlistsCheckedAtMs", snapshot.playlists?.checkedAtMs ?: 0L)

        val playlists = snapshot.playlists?.value
        if (playlists != null) root.put("playlists", encodePlaylists(playlists))
        val tracks = JSONObject()
        snapshot.tracksByPlaylist.forEach { (playlistId, cached) ->
            tracks.put(
                playlistId,
                JSONObject()
                    .put("checkedAtMs", cached.checkedAtMs)
                    .put("items", encodeTracks(cached.value)),
            )
        }
        root.put("tracks", tracks)

        val bytes = root.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_FILE_BYTES) return@synchronized false

        file.baseFile.parentFile?.mkdirs()
        var output: FileOutputStream? = null
        try {
            output = file.startWrite()
            output.write(bytes)
            file.finishWrite(output)
            output = null
            true
        } catch (_: Exception) {
            output?.let(file::failWrite)
            false
        }
    }

    private fun encodePlaylists(items: List<SpotifyPlaylist>) = JSONArray().apply {
        items.forEach { item ->
            put(
                JSONObject()
                    .put("id", item.id)
                    .put("name", item.name)
                    .putNullable("owner", item.owner)
                    .putNullable("imageUrl", item.imageUrl),
            )
        }
    }

    private fun decodePlaylists(items: JSONArray): List<SpotifyPlaylist> = buildList {
        for (index in 0 until items.length()) {
            val item = items.optJSONObject(index) ?: continue
            val id = item.optString("id")
            val name = item.optString("name")
            if (id.isBlank() || name.isBlank()) continue
            add(
                SpotifyPlaylist(
                    id = id,
                    name = name,
                    owner = item.nullableString("owner"),
                    imageUrl = item.nullableString("imageUrl"),
                ),
            )
        }
    }

    private fun encodeTracks(items: List<SpotifyTrack>) = JSONArray().apply {
        items.forEach { item ->
            val credits = JSONArray().apply { item.artistCredits.forEach(::put) }
            put(
                JSONObject()
                    .put("id", item.id)
                    .put("title", item.title)
                    .put("artist", item.artist)
                    .putNullable("album", item.album)
                    .put("durationMs", item.durationMs)
                    .putNullable("imageUrl", item.imageUrl)
                    .putNullable("leadArtist", item.leadArtist)
                    .put("artistCredits", credits),
            )
        }
    }

    private fun decodeTracks(items: JSONArray): List<SpotifyTrack> = buildList {
        for (index in 0 until items.length()) {
            val item = items.optJSONObject(index) ?: continue
            val id = item.optString("id")
            val title = item.optString("title")
            if (id.isBlank() || title.isBlank()) continue
            val credits = item.optJSONArray("artistCredits")?.let { values ->
                buildList {
                    for (creditIndex in 0 until values.length()) {
                        values.optString(creditIndex).takeIf { it.isNotBlank() }?.let(::add)
                    }
                }
            }.orEmpty()
            add(
                SpotifyTrack(
                    id = id,
                    title = title,
                    artist = item.optString("artist"),
                    album = item.nullableString("album"),
                    durationMs = item.optInt("durationMs", 0).coerceAtLeast(0),
                    imageUrl = item.nullableString("imageUrl"),
                    leadArtist = item.nullableString("leadArtist"),
                    artistCredits = credits,
                ),
            )
        }
    }

    private fun JSONObject.putNullable(key: String, value: String?): JSONObject =
        put(key, value ?: JSONObject.NULL)

    private fun JSONObject.nullableString(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() && it != "null" }

    private companion object {
        const val SCHEMA = 1
        const val MAX_FILE_BYTES = 12 * 1024 * 1024
    }
}
