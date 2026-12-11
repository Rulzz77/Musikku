package com.music.bitchord.data.spotify

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.music.bitchord.data.preserveCorruptSnapshot
import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

const val IMPORTED_PLAYLIST_PREFIX = "local:playlist:"

data class LocalPlaylist(
    val id: String,
    val title: String,
    val songs: List<Song>,
    val coverUrl: String? = null,
) {
    val browseId: String get() = IMPORTED_PLAYLIST_PREFIX + id
}

object LocalPlaylistStore {
    private const val PREF_NAME = "bitchord_local_playlists"
    private const val KEY_PLAYLISTS = "playlists_json"
    private const val KEY_REMOTE_SPOTIFY_IMPORTS = "remote_spotify_imports_json"
    private const val TAG = "LocalPlaylistStore"
    private const val KEY_UNREADABLE_PLAYLISTS = "playlists_json_unreadable_recovery_key"
    private const val KEY_UNREADABLE_REMOTE_IMPORTS = "remote_spotify_imports_json_unreadable_recovery_key"

    private lateinit var prefs: SharedPreferences
    private var playlistPersistenceBlocked = false
    private var remoteImportPersistenceBlocked = false
    private var playlistDataUnreadable = false
    private var remoteImportDataUnreadable = false

    private val _playlists = MutableStateFlow<List<LocalPlaylist>>(emptyList())
    val playlists = _playlists.asStateFlow()
    private val remoteSpotifyImports = MutableStateFlow<Map<String, Set<String>>>(emptyMap())

    @Synchronized
    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        playlistDataUnreadable = hasUnreadableRecoveryReference(KEY_UNREADABLE_PLAYLISTS)
        remoteImportDataUnreadable = hasUnreadableRecoveryReference(KEY_UNREADABLE_REMOTE_IMPORTS)
        load()
        loadRemoteSpotifyImports()
    }

    /** True until a complete Replace restore resolves every quarantined playlist value. */
    @Synchronized
    fun hasUnreadableData(): Boolean = playlistDataUnreadable || remoteImportDataUnreadable

    @Synchronized
    fun hasUnreadablePlaylists(): Boolean = playlistDataUnreadable

    @Synchronized
    fun hasUnreadableRemoteImports(): Boolean = remoteImportDataUnreadable

    private fun hasUnreadableRecoveryReference(markerKey: String): Boolean =
        prefs.contains(markerKey)

    private fun preserveUnreadablePayload(storageKey: String, markerKey: String, raw: String): Boolean {
        if (!prefs.preserveCorruptSnapshot(storageKey, raw)) return false
        val recoveryKey = prefs.all.entries.firstOrNull { (key, value) ->
            key.startsWith("$storageKey.recovery.") && value == raw
        }?.key ?: return false
        return prefs.edit().putString(markerKey, recoveryKey).commit()
    }

    private fun unreadablePayload(storageKey: String, markerKey: String): String? {
        val recoveryKey = prefs.getString(markerKey, null)
        return recoveryKey?.let { prefs.getString(it, null) } ?: prefs.getString(storageKey, null)
    }

    private fun ensureUnreadablePayload(storageKey: String, markerKey: String): Boolean {
        val savedKey = prefs.getString(markerKey, null)
        if (!savedKey.isNullOrBlank() && prefs.contains(savedKey)) return true
        val raw = prefs.getString(storageKey, null) ?: return false
        return preserveUnreadablePayload(storageKey, markerKey, raw)
    }

    private fun load() {
        if (!this::prefs.isInitialized) return
        val raw = prefs.getString(KEY_PLAYLISTS, null) ?: return
        val decoded = runCatching {
            val list = mutableListOf<LocalPlaylist>()
            val jsonArray = JSONArray(raw)
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                val id = obj.getString("id").also { require(it.isNotBlank()) { "Spotify playlist id is empty" } }
                val title = obj.getString("title").also { require(it.isNotBlank()) { "Spotify playlist title is empty" } }
                val songsArray = obj.getJSONArray("songs")
                val songs = mutableListOf<Song>()
                for (j in 0 until songsArray.length()) {
                    val sObj = songsArray.getJSONObject(j)
                    val artists = sObj.optJSONArray("artists")?.let { artistArray ->
                        buildList {
                            for (artistIndex in 0 until artistArray.length()) {
                                val artist = artistArray.optJSONObject(artistIndex) ?: continue
                                val name = artist.optString("name").takeIf(String::isNotBlank) ?: continue
                                val browseId = artist.optString("browseId", null)
                                    .takeIf { !it.isNullOrBlank() && it != "null" }
                                add(ArtistRef(name, browseId))
                            }
                        }
                    }.orEmpty()
                    val isVideo = sObj.optBoolean("isVideo", false)
                    val isExplicit = if (sObj.has("isExplicit") && !sObj.isNull("isExplicit")) {
                        sObj.optBoolean("isExplicit")
                    } else {
                        null
                    }
                    val videoId = sObj.optString("videoId", "")
                    require(videoId.isNotBlank()) { "Spotify playlist contains a track without a video id" }
                    val song = Song(
                        videoId = videoId,
                        title = sObj.optString("title", ""),
                        artist = sObj.optString("artist", ""),
                        thumbnailUrl = sObj.optString("thumbnailUrl", null).takeIf { !it.isNullOrBlank() && it != "null" },
                        durationText = sObj.optString("durationText", null).takeIf { !it.isNullOrBlank() && it != "null" },
                        artistId = sObj.optString("artistId", null).takeIf { !it.isNullOrBlank() && it != "null" },
                        artists = artists,
                        albumId = sObj.optString("albumId", null).takeIf { !it.isNullOrBlank() && it != "null" },
                        albumName = sObj.optString("albumName", null).takeIf { !it.isNullOrBlank() && it != "null" },
                        isVideo = isVideo,
                        isVideoOrigin = sObj.optBoolean("isVideoOrigin", isVideo),
                        isExplicit = isExplicit,
                        sourceQuality = sObj.optString("sourceQuality", null).takeIf { !it.isNullOrBlank() && it != "null" },
                        sourceHiRes = sObj.optBoolean("sourceHiRes", false),
                        isPodcastEpisode = sObj.optBoolean("isPodcastEpisode", false),
                    )
                    songs.add(song)
                }
                val coverUrl = obj.optString("coverUrl", null)
                    .takeIf { !it.isNullOrBlank() && it != "null" }
                list.add(LocalPlaylist(id, title, dedupeSongs(songs), coverUrl))
            }
            list
        }
        decoded.onSuccess {
            playlistDataUnreadable = hasUnreadableRecoveryReference(KEY_UNREADABLE_PLAYLISTS)
            playlistPersistenceBlocked = false
            _playlists.value = it
        }
            .onFailure { failure ->
                playlistDataUnreadable = true
                val preserved = preserveUnreadablePayload(KEY_PLAYLISTS, KEY_UNREADABLE_PLAYLISTS, raw)
                playlistPersistenceBlocked = !preserved
                Log.w(
                    TAG,
                    if (preserved) "Preserved unreadable Spotify playlists before recovery"
                    else "Could not preserve unreadable Spotify playlists; writes are blocked",
                    failure,
                )
            }
    }

    private fun loadRemoteSpotifyImports() {
        if (!this::prefs.isInitialized) return
        val raw = prefs.getString(KEY_REMOTE_SPOTIFY_IMPORTS, null) ?: return
        runCatching {
            val root = JSONObject(raw)
            root.keys().asSequence().associateWith { key ->
                require(key.isNotBlank()) { "Spotify import mapping contains an empty playlist id" }
                val ids = root.getJSONArray(key)
                (0 until ids.length()).map { index ->
                    ids.getString(index).also { require(it.isNotBlank()) { "Spotify import mapping contains an empty video id" } }
                }.toSet()
            }
        }.onSuccess {
            remoteImportDataUnreadable = hasUnreadableRecoveryReference(KEY_UNREADABLE_REMOTE_IMPORTS)
            remoteImportPersistenceBlocked = false
            remoteSpotifyImports.value = it
        }
            .onFailure { failure ->
                remoteImportDataUnreadable = true
                val preserved = preserveUnreadablePayload(
                    KEY_REMOTE_SPOTIFY_IMPORTS,
                    KEY_UNREADABLE_REMOTE_IMPORTS,
                    raw,
                )
                remoteImportPersistenceBlocked = !preserved
                Log.w(
                    TAG,
                    if (preserved) "Preserved unreadable Spotify import mappings before recovery"
                    else "Could not preserve unreadable Spotify import mappings; writes are blocked",
                    failure,
                )
            }
    }

    /** A defensive copy for backup export; callers cannot mutate the live mapping. */
    fun remoteSpotifyImportsSnapshot(): Map<String, Set<String>> =
        remoteSpotifyImports.value.mapValues { (_, ids) -> ids.toSet() }

    /**
     * Restores device-local Spotify playlists and remote-playlist membership
     * mappings. The write is committed before publishing the new state so a
     * successful import cannot report success while only memory was updated.
     */
    @Synchronized
    fun restoreFromBackup(
        incomingPlaylists: List<LocalPlaylist>,
        incomingRemoteImports: Map<String, Set<String>>,
        merge: Boolean,
    ): Int {
        check(this::prefs.isInitialized) { "Local playlist storage is not initialized" }
        check(!merge || !hasUnreadableData()) {
            "Unreadable Spotify playlist data can only be recovered with a Replace restore, not Merge"
        }
        if (playlistDataUnreadable) {
            check(ensureUnreadablePayload(KEY_PLAYLISTS, KEY_UNREADABLE_PLAYLISTS)) {
                "Could not preserve the unreadable Spotify playlists before recovery"
            }
        }
        if (remoteImportDataUnreadable) {
            check(ensureUnreadablePayload(KEY_REMOTE_SPOTIFY_IMPORTS, KEY_UNREADABLE_REMOTE_IMPORTS)) {
                "Could not preserve the unreadable Spotify import mappings before recovery"
            }
        }

        val normalized = normalizeImportedPlaylists(incomingPlaylists)
        val nextPlaylists = if (merge) mergeImportedPlaylists(_playlists.value, normalized) else normalized
        val nextRemoteImports = if (merge) {
            val combined = remoteSpotifyImports.value.mapValuesTo(LinkedHashMap()) { it.value.toMutableSet() }
            incomingRemoteImports.forEach { (id, videoIds) ->
                val key = id.trim()
                if (key.isNotEmpty()) combined.getOrPut(key) { LinkedHashSet() }.addAll(
                    videoIds.mapNotNull { it.trim().takeIf(String::isNotEmpty) },
                )
            }
            combined.mapValues { it.value.toSet() }
        } else {
            incomingRemoteImports.mapNotNull { (id, videoIds) ->
                id.trim().takeIf(String::isNotEmpty)?.let { key ->
                    key to videoIds.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.toSet()
                }
            }.toMap()
        }

        val committed = prefs.edit()
            .putString(KEY_PLAYLISTS, encodePlaylists(nextPlaylists))
            .putString(KEY_REMOTE_SPOTIFY_IMPORTS, encodeRemoteSpotifyImports(nextRemoteImports))
            .commit()
        check(committed) { "Could not save restored Spotify playlists" }

        playlistPersistenceBlocked = false
        remoteImportPersistenceBlocked = false
        playlistDataUnreadable = false
        remoteImportDataUnreadable = false
        _playlists.value = nextPlaylists
        remoteSpotifyImports.value = nextRemoteImports
        return nextPlaylists.size
    }

    /**
     * Restores the exact pre-import values after a later store fails to commit.
     * Corrupt collections come back from their durable recovery copy, never from
     * the empty in-memory fallback produced by a failed decode.
     */
    @Synchronized
    fun rollbackFromBackup(
        previousPlaylists: List<LocalPlaylist>,
        previousRemoteImports: Map<String, Set<String>>,
        previousPlaylistsUnreadable: Boolean,
        previousRemoteImportsUnreadable: Boolean,
    ) {
        check(this::prefs.isInitialized) { "Local playlist storage is not initialized" }
        val playlistsRaw = if (previousPlaylistsUnreadable) {
            unreadablePayload(KEY_PLAYLISTS, KEY_UNREADABLE_PLAYLISTS)
                ?: error("No preserved Spotify playlist data is available for rollback")
        } else {
            encodePlaylists(previousPlaylists)
        }
        val importsRaw = if (previousRemoteImportsUnreadable) {
            unreadablePayload(KEY_REMOTE_SPOTIFY_IMPORTS, KEY_UNREADABLE_REMOTE_IMPORTS)
                ?: error("No preserved Spotify import mappings are available for rollback")
        } else {
            encodeRemoteSpotifyImports(previousRemoteImports)
        }
        check(
            prefs.edit()
                .putString(KEY_PLAYLISTS, playlistsRaw)
                .putString(KEY_REMOTE_SPOTIFY_IMPORTS, importsRaw)
                .commit(),
        ) { "Could not roll back Spotify playlist data" }

        playlistDataUnreadable = previousPlaylistsUnreadable
        remoteImportDataUnreadable = previousRemoteImportsUnreadable
        playlistPersistenceBlocked = previousPlaylistsUnreadable
        remoteImportPersistenceBlocked = previousRemoteImportsUnreadable
        _playlists.value = if (previousPlaylistsUnreadable) emptyList() else previousPlaylists
        remoteSpotifyImports.value = if (previousRemoteImportsUnreadable) emptyMap() else previousRemoteImports
    }

    /** Remove recovery markers only after every store in the backup transaction succeeded. */
    @Synchronized
    fun finalizeBackupRestore(): Boolean {
        check(this::prefs.isInitialized) { "Local playlist storage is not initialized" }
        val cleared = prefs.edit()
            .remove(KEY_UNREADABLE_PLAYLISTS)
            .remove(KEY_UNREADABLE_REMOTE_IMPORTS)
            .commit()
        if (cleared) {
            playlistDataUnreadable = false
            remoteImportDataUnreadable = false
        }
        return cleared
    }

    private fun normalizeImportedPlaylists(playlists: List<LocalPlaylist>): List<LocalPlaylist> {
        val unique = LinkedHashMap<String, LocalPlaylist>()
        playlists.forEach { playlist ->
            val id = playlist.id.trim()
            val title = playlist.title.trim()
            if (id.isEmpty() || title.isEmpty()) return@forEach
            unique[id] = playlist.copy(
                id = id,
                title = title,
                songs = dedupeSongs(playlist.songs),
                coverUrl = playlist.coverUrl?.takeIf(String::isNotBlank),
            )
        }
        return unique.values.toList()
    }

    private fun mergeImportedPlaylists(
        current: List<LocalPlaylist>,
        incoming: List<LocalPlaylist>,
    ): List<LocalPlaylist> {
        val merged = current.toMutableList()
        val indexes = merged.mapIndexed { index, playlist -> playlist.id to index }.toMap().toMutableMap()
        incoming.forEach { playlist ->
            val index = indexes[playlist.id]
            if (index == null) {
                indexes[playlist.id] = merged.size
                merged += playlist
            } else {
                val existing = merged[index]
                merged[index] = existing.copy(
                    title = existing.title.ifBlank { playlist.title },
                    songs = appendUniqueImportedTracks(existing.songs, playlist.songs).first,
                    coverUrl = existing.coverUrl ?: playlist.coverUrl,
                )
            }
        }
        return normalizeImportedPlaylists(merged)
    }

    private fun encodeRemoteSpotifyImports(value: Map<String, Set<String>>): String {
        val root = JSONObject()
        value.forEach { (id, videoIds) -> root.put(id, JSONArray(videoIds.toList())) }
        return root.toString()
    }

    @Synchronized
    private fun persistRemoteSpotifyImports(value: Map<String, Set<String>>) {
        if (!this::prefs.isInitialized || remoteImportPersistenceBlocked) return
        runCatching {
            val root = JSONObject()
            value.forEach { (id, videoIds) ->
                root.put(id, JSONArray(videoIds.toList()))
            }
            prefs.edit().putString(KEY_REMOTE_SPOTIFY_IMPORTS, root.toString()).apply()
        }
    }

    /** Keep the Spotify-to-YouTube mapping for remote playlists, without creating a duplicate Library tile. */
    @Synchronized
    fun recordRemoteSpotifyImport(playlistBrowseId: String, songs: List<Song>) {
        val id = playlistBrowseId.removePrefix("VL").removePrefix("local:playlist:")
        if (id.isBlank()) return
        val updated = remoteSpotifyImports.value.toMutableMap()
        updated[id] = songs.mapNotNullTo(LinkedHashSet()) { it.videoId.trim().takeIf(String::isNotEmpty) }
        remoteSpotifyImports.value = updated
        persistRemoteSpotifyImports(updated)
    }

    fun containsRemoteSpotifySong(playlistBrowseId: String, song: Song): Boolean {
        val id = playlistBrowseId.removePrefix("VL")
        return song.videoId.isNotBlank() && song.videoId in remoteSpotifyImports.value[id].orEmpty()
    }

    @Synchronized
    fun addRemoteSpotifySong(playlistBrowseId: String, song: Song) {
        val id = playlistBrowseId.removePrefix("VL")
        if (id.isBlank() || song.videoId.isBlank()) return
        val updated = remoteSpotifyImports.value.toMutableMap()
        updated[id] = updated[id].orEmpty() + song.videoId
        remoteSpotifyImports.value = updated
        persistRemoteSpotifyImports(updated)
    }

    @Synchronized
    fun removeRemoteSpotifySong(playlistBrowseId: String, song: Song) {
        val id = playlistBrowseId.removePrefix("VL")
        val current = remoteSpotifyImports.value[id] ?: return
        val updated = remoteSpotifyImports.value.toMutableMap()
        updated[id] = current - song.videoId
        if (updated[id].isNullOrEmpty()) updated.remove(id)
        remoteSpotifyImports.value = updated
        persistRemoteSpotifyImports(updated)
    }

    data class AddResult(val added: Int, val alreadyThere: Int)

    /**
     * Adds tracks to Spotify-imported playlists kept on this device.
     *
     * A playlist can be selected by its browse id (the value used by the
     * Library page) or by its stored id. Duplicate video ids are ignored
     * independently for each playlist, and new tracks keep their selection
     * order at the end of the existing list.
     */
    @Synchronized
    fun addSongs(playlistIds: Collection<String>, songs: List<Song>): AddResult {
        val ids = playlistIds.mapNotNull { value ->
            when {
                value.startsWith(IMPORTED_PLAYLIST_PREFIX) -> value.removePrefix(IMPORTED_PLAYLIST_PREFIX)
                value in _playlists.value.map { it.id } -> value
                else -> null
            }
        }.toSet()
        if (ids.isEmpty() || songs.isEmpty()) return AddResult(0, 0)

        var added = 0
        var alreadyThere = 0
        val updated = _playlists.value.map { playlist ->
            if (playlist.id !in ids) return@map playlist
            val (combined, count) = appendUniqueImportedTracks(playlist.songs, songs)
            if (count == 0) {
                alreadyThere++
                playlist
            } else {
                added++
                playlist.copy(songs = combined)
            }
        }
        if (added > 0) {
            _playlists.value = updated
            persist(updated)
        }
        return AddResult(added, alreadyThere)
    }

    /** Collision-resistant identity for locally saved Spotify playlists. */
    internal fun newLocalPlaylistId(): String =
        "sp_local_" + UUID.randomUUID().toString().replace("-", "")

    @Synchronized
    fun savePlaylist(title: String, songs: List<Song>): LocalPlaylist {
        val id = newLocalPlaylistId()
        val playlist = LocalPlaylist(id = id, title = title.trim(), songs = dedupeSongs(songs))
        val updated = listOf(playlist) + _playlists.value.filterNot { it.id == id }
        _playlists.value = updated
        persist(updated)
        return playlist
    }

    @Synchronized
    fun deletePlaylist(id: String) {
        val updated = _playlists.value.filterNot { it.id == id || it.browseId == id || it.id == id.removePrefix("local:playlist:") }
        _playlists.value = updated
        persist(updated)
    }

    @Synchronized
    fun removeSong(playlistId: String, song: Song) {
        val cleanId = playlistId.removePrefix(IMPORTED_PLAYLIST_PREFIX)
        val updated = _playlists.value.map { playlist ->
            if (playlist.id == cleanId) {
                playlist.copy(songs = playlist.songs.filterNot { existing ->
                    isSamePlaylistTrack(existing, song)
                })
            } else playlist
        }
        _playlists.value = updated
        persist(updated)
    }

    @Synchronized
    fun updateCover(playlistId: String, coverUrl: String?) {
        val cleanId = playlistId.removePrefix(IMPORTED_PLAYLIST_PREFIX)
        val updated = _playlists.value.map { playlist ->
            if (playlist.id == cleanId) {
                playlist.copy(coverUrl = coverUrl?.takeIf(String::isNotBlank))
            } else playlist
        }
        _playlists.value = updated
        persist(updated)
    }

    @Synchronized
    fun renamePlaylist(id: String, newTitle: String) {
        val cleanId = id.removePrefix("local:playlist:").removePrefix("VL")
        val updated = _playlists.value.map {
            if (it.id == cleanId || it.id == id || it.browseId == id) {
                it.copy(title = newTitle)
            } else it
        }
        _playlists.value = updated
        persist(updated)
    }

    fun getPlaylist(id: String): LocalPlaylist? {
        val cleanId = id.removePrefix("local:playlist:").removePrefix("VL")
        return _playlists.value.firstOrNull { it.id == cleanId || it.id == id || it.browseId == id }
    }

    /**
     * Playlist membership is an entry identity, not a recording-similarity
     * decision. Two uploads can share a title and artist while still being
     * separate entries the listener explicitly chose.
     */
    fun containsSong(playlistId: String, song: Song): Boolean {
        val playlist = getPlaylist(playlistId) ?: return false
        return playlist.songs.any { existing -> isSamePlaylistTrack(existing, song) }
    }

    private fun encodePlaylists(list: List<LocalPlaylist>): String {
        val jsonArray = JSONArray()
        for (playlist in list) {
            val pObj = JSONObject()
            pObj.put("id", playlist.id)
            pObj.put("title", playlist.title)
            pObj.putOpt("coverUrl", playlist.coverUrl)
            val songsArray = JSONArray()
            for (song in playlist.songs) {
                val sObj = JSONObject()
                sObj.put("videoId", song.videoId)
                sObj.put("title", song.title)
                sObj.put("artist", song.artist)
                sObj.put("thumbnailUrl", song.thumbnailUrl)
                sObj.put("durationText", song.durationText)
                sObj.put("artistId", song.artistId)
                sObj.put("albumId", song.albumId)
                sObj.put("albumName", song.albumName)
                sObj.put(
                    "artists",
                    JSONArray().apply {
                        song.artists.forEach { artist ->
                            put(
                                JSONObject().apply {
                                    put("name", artist.name)
                                    put("browseId", artist.browseId ?: JSONObject.NULL)
                                },
                            )
                        }
                    },
                )
                sObj.put("isVideo", song.isVideo)
                sObj.put("isVideoOrigin", song.isVideoOrigin)
                sObj.put("isExplicit", song.isExplicit ?: JSONObject.NULL)
                sObj.put("sourceQuality", song.sourceQuality)
                sObj.put("sourceHiRes", song.sourceHiRes)
                sObj.put("isPodcastEpisode", song.isPodcastEpisode)
                songsArray.put(sObj)
            }
            pObj.put("songs", songsArray)
            jsonArray.put(pObj)
        }
        return jsonArray.toString()
    }

    @Synchronized
    private fun persist(list: List<LocalPlaylist>) {
        if (!this::prefs.isInitialized || playlistPersistenceBlocked) return
        runCatching {
            prefs.edit().putString(KEY_PLAYLISTS, encodePlaylists(list)).apply()
        }
    }
}


/**
 * Appends only tracks with a new, non-blank video id.
 * Kept pure so duplicate handling can be verified without Android preferences.
 */
internal fun appendUniqueImportedTracks(
    existing: List<Song>,
    incoming: List<Song>,
): Pair<List<Song>, Int> {
    val known = existing.mapNotNullTo(HashSet()) { it.videoId.trim().takeIf(String::isNotEmpty) }
    val fresh = incoming.filter { song ->
        val id = song.videoId.trim()
        id.isNotEmpty() && known.add(id)
    }
    return dedupeSongs(existing + fresh) to fresh.size
}

internal fun dedupeSongs(songs: List<Song>): List<Song> {
    val seen = HashSet<String>()
    return songs.filter { song ->
        val key = song.videoId.trim()
        key.isNotEmpty() && seen.add(key)
    }
}


/**
 * Exact playlist identity. Fuzzy title/artist matching belongs to catalogue
 * resolution only; it must never block adding or removing a distinct upload.
 */
internal fun isSamePlaylistTrack(existing: Song, candidate: Song): Boolean {
    val existingId = existing.videoId.trim()
    val candidateId = candidate.videoId.trim()
    return existingId.isNotEmpty() && existingId == candidateId
}
