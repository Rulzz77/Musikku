package com.music.bitchord.data

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Playlists owned by this MusikKu installation, made in the Local Music
 * folder's Playlists tab — they never require or write to a Google account.
 * [LIKED_ID] is always there and always first.
 *
 * Entries can be device files or streamed tracks. Files are keyed by their
 * local URI; YouTube tracks are keyed by video id, so a guest can keep a local
 * Liked Music list without signing in. A row is kept whole so the page can be
 * drawn without listing the device first; whether a local file is still there
 * is checked when the page is read (see [LocalMediaRepository.present]).
 */
data class OfflinePlaylist(
    val id: String,
    val title: String,
    /** In the order they were added; the newest like first for [LIKED_ID]. */
    val songs: List<Song>,
    /** Optional image chosen by the user; null uses the first track's artwork. */
    val coverUrl: String? = null,
) {
    val browseId: String get() = OfflinePlaylists.PREFIX + id
    val isLiked: Boolean get() = id == OfflinePlaylists.LIKED_ID
}

/**
 * The store behind [OfflinePlaylist]: in memory as a [StateFlow], on disk as
 * one JSON document written off the main thread.
 *
 * Writes are conflated — ten likes in a row are ten state updates and at most
 * a couple of disk writes, each of the newest state — so nothing here ever
 * waits on the disk.
 */
object OfflinePlaylists {
    /**
     * Under `local:` like every other page whose tracks are on the device —
     * which keeps the download button off it — in a segment of its own.
     */
    const val PREFIX = "local:offline:"
    const val LIKED_ID = "liked"

    private const val PREF_NAME = "bitchord_offline_playlists"
    private const val KEY_PLAYLISTS = "playlists_json"
    private const val KEY_UNREADABLE_PLAYLISTS = "playlists_json_unreadable_recovery_key"

    private lateinit var prefs: SharedPreferences
    private var persistenceBlocked = false
    private var dataUnreadable = false
    private val lock = Any()
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Set by [init] to the app's own wording for the built-in playlist. */
    private var likedTitle = "Liked songs"

    private val _playlists = MutableStateFlow(listOf(OfflinePlaylist(LIKED_ID, likedTitle, emptyList())))
    val playlists: StateFlow<List<OfflinePlaylist>> = _playlists.asStateFlow()

    private val _liked = MutableStateFlow<Set<String>>(emptySet())

    /** Local liked keys: a file URI for device audio, or a video id for streamed tracks. */
    val liked: StateFlow<Set<String>> = _liked.asStateFlow()

    fun init(context: Context, likedTitle: String) {
        if (this::prefs.isInitialized) return
        this.likedTitle = likedTitle
        prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        dataUnreadable = hasUnreadableRecoveryReference()
        publish(load())
        // Everything after what was just read, however soon it comes: a like
        // made before this collector is up is still the newest state when it is.
        val loaded = _playlists.value
        io.launch {
            playlists.filter { it !== loaded }.conflate().collect { persist(it) }
        }
    }

    @Synchronized
    fun hasUnreadableData(): Boolean = dataUnreadable

    private fun hasUnreadableRecoveryReference(): Boolean =
        prefs.contains(KEY_UNREADABLE_PLAYLISTS)

    private fun preserveUnreadablePayload(raw: String): Boolean {
        if (!prefs.preserveCorruptSnapshot(KEY_PLAYLISTS, raw)) return false
        val recoveryKey = prefs.all.entries.firstOrNull { (key, value) ->
            key.startsWith("$KEY_PLAYLISTS.recovery.") && value == raw
        }?.key ?: return false
        return prefs.edit().putString(KEY_UNREADABLE_PLAYLISTS, recoveryKey).commit()
    }

    private fun unreadablePayload(): String? {
        val recoveryKey = prefs.getString(KEY_UNREADABLE_PLAYLISTS, null)
        return recoveryKey?.let { prefs.getString(it, null) } ?: prefs.getString(KEY_PLAYLISTS, null)
    }

    private fun ensureUnreadablePayload(): Boolean {
        val savedKey = prefs.getString(KEY_UNREADABLE_PLAYLISTS, null)
        if (!savedKey.isNullOrBlank() && prefs.contains(savedKey)) return true
        val raw = prefs.getString(KEY_PLAYLISTS, null) ?: return false
        return preserveUnreadablePayload(raw)
    }

    fun isOfflinePlaylist(browseId: String?): Boolean = browseId?.startsWith(PREFIX) == true

    fun isLikedPage(browseId: String?): Boolean = browseId == PREFIX + LIKED_ID

    fun get(browseId: String?): OfflinePlaylist? {
        val id = browseId?.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX) ?: return null
        return _playlists.value.firstOrNull { it.id == id }
    }

    fun isLiked(song: Song): Boolean = song.playlistKey() in _liked.value

    /**
     * Likes or unlikes a track in MusikKu's own Liked playlist; works for
     * streamed YouTube tracks as well as device files, with no account needed.
     * Returns whether it is liked now.
     */
    fun toggleLike(song: Song): Boolean {
        val key = song.playlistKey()
        if (key.isBlank()) return false
        var nowLiked = false
        mutate { list ->
            nowLiked = key !in _liked.value
            list.map { playlist ->
                if (!playlist.isLiked) return@map playlist
                val rest = playlist.songs.filterNot { it.playlistKey() == key }
                playlist.copy(songs = if (nowLiked) listOf(song.stored()) + rest else rest)
            }
        }
        return nowLiked
    }

    /** Idempotent bulk Like, reusing the existing eligibility and mutation under one lock. */
    fun like(song: Song) {
        synchronized(lock) {
            if (!isLiked(song)) toggleLike(song)
        }
    }

    /** A new, empty playlist — or one holding [songs], when it was made to take them. */
    /** Collision-resistant ID; two rapid creates must not share playlist identity. */
    internal fun newPlaylistId(): String = "p" + UUID.randomUUID().toString().replace("-", "")

    fun create(title: String, songs: List<Song> = emptyList()): OfflinePlaylist {
        val playlist = OfflinePlaylist(
            id = newPlaylistId(),
            title = title.trim(),
            songs = songs.distinctBy { it.playlistKey() }.map { it.stored() },
        )
        mutate { it + playlist }
        return playlist
    }

    class AddResult(val added: Int, val alreadyThere: Int)

    /**
     * Adds [songs] to every playlist in [ids], each at most once per playlist.
     * [AddResult.added] counts the playlists that took at least one of them.
     */
    fun add(ids: Collection<String>, songs: List<Song>): AddResult {
        val incoming = songs.distinctBy { it.playlistKey() }
        var added = 0
        var alreadyThere = 0
        mutate { list ->
            list.map { playlist ->
                if (playlist.id !in ids) return@map playlist
                val known = playlist.songs.mapTo(HashSet()) { it.playlistKey() }
                val fresh = incoming.filter { known.add(it.playlistKey()) }.map { it.stored() }
                if (fresh.isEmpty()) {
                    alreadyThere++
                    return@map playlist
                }
                added++
                // Liked keeps its newest first, as a like from the menu does.
                playlist.copy(songs = if (playlist.isLiked) fresh + playlist.songs else playlist.songs + fresh)
            }
        }
        return AddResult(added, alreadyThere)
    }

    fun remove(browseId: String, song: Song) {
        val id = browseId.removePrefix(PREFIX)
        val key = song.playlistKey()
        mutate { list ->
            list.map { if (it.id == id) it.copy(songs = it.songs.filterNot { s -> s.playlistKey() == key }) else it }
        }
    }

    /** Liked is the app's, not the user's: it can't be renamed or deleted. */
    fun rename(browseId: String, title: String) {
        val id = browseId.removePrefix(PREFIX)
        if (id == LIKED_ID || title.isBlank()) return
        mutate { list -> list.map { if (it.id == id) it.copy(title = title.trim()) else it } }
    }

    fun delete(browseId: String) {
        val id = browseId.removePrefix(PREFIX)
        if (id == LIKED_ID) return
        mutate { list -> list.filterNot { it.id == id } }
    }

    /** Changes the artwork of a user-created playlist; Liked keeps its heart. */
    fun updateCover(browseId: String, coverUrl: String?) {
        val id = browseId.removePrefix(PREFIX)
        if (id == LIKED_ID) return
        mutate { list ->
            list.map { playlist ->
                if (playlist.id == id) playlist.copy(coverUrl = coverUrl?.takeIf(String::isNotBlank))
                else playlist
            }
        }
    }

    /**
     * Restores local playlists, including the built-in device Liked playlist.
     * Existing file URIs are retained as references, but the files themselves
     * are intentionally not copied into a JSON backup.
     */
    fun restoreFromBackup(incoming: List<OfflinePlaylist>, merge: Boolean): Int {
        check(this::prefs.isInitialized) { "Offline playlist storage is not initialized" }

        val normalized = normalizeBackupPlaylists(incoming)
        // Read the current snapshot only after taking the same lock used by
        // every playlist mutation. Otherwise a Like/create operation between
        // this read and the commit could be silently overwritten by a stale
        // restore snapshot.
        check(!merge || !dataUnreadable) {
            "Unreadable device playlist data can only be recovered with a Replace restore, not Merge"
        }
        if (dataUnreadable) {
            check(ensureUnreadablePayload()) {
                "Could not preserve the unreadable device playlists before recovery"
            }
        }
        return synchronized(lock) {
            val next = if (merge) mergeOfflinePlaylists(_playlists.value, normalized) else normalized
            val committed = prefs.edit().putString(KEY_PLAYLISTS, encodePlaylists(next)).commit()
            check(committed) { "Could not save restored device playlists" }
            persistenceBlocked = false
            dataUnreadable = false
            publish(next)
            next.size
        }
    }

    /** Roll back a cross-store restore to either the previous list or its exact unreadable bytes. */
    @Synchronized
    fun rollbackFromBackup(previousPlaylists: List<OfflinePlaylist>, previousWasUnreadable: Boolean) {
        check(this::prefs.isInitialized) { "Offline playlist storage is not initialized" }
        val raw = if (previousWasUnreadable) {
            unreadablePayload() ?: error("No preserved device playlist data is available for rollback")
        } else {
            encodePlaylists(previousPlaylists)
        }
        synchronized(lock) {
            check(prefs.edit().putString(KEY_PLAYLISTS, raw).commit()) {
                "Could not roll back device playlist data"
            }
            dataUnreadable = previousWasUnreadable
            persistenceBlocked = previousWasUnreadable
            publish(if (previousWasUnreadable) emptyList() else previousPlaylists)
        }
    }

    /** Remove the recovery marker once the full multi-store restore has succeeded. */
    @Synchronized
    fun finalizeBackupRestore(): Boolean {
        check(this::prefs.isInitialized) { "Offline playlist storage is not initialized" }
        val cleared = prefs.edit().remove(KEY_UNREADABLE_PLAYLISTS).commit()
        if (cleared) dataUnreadable = false
        return cleared
    }

    private fun normalizeBackupPlaylists(playlists: List<OfflinePlaylist>): List<OfflinePlaylist> {
        val unique = LinkedHashMap<String, OfflinePlaylist>()
        playlists.forEach { playlist ->
            val id = playlist.id.trim()
            if (id.isEmpty()) return@forEach
            val title = if (id == LIKED_ID) likedTitle else playlist.title.trim()
            if (title.isEmpty()) return@forEach
            unique[id] = playlist.copy(
                id = id,
                title = title,
                songs = playlist.songs.distinctBy { it.playlistKey() }.map { it.stored() },
                coverUrl = playlist.coverUrl?.takeIf(String::isNotBlank),
            )
        }
        if (LIKED_ID !in unique) {
            unique[LIKED_ID] = OfflinePlaylist(LIKED_ID, likedTitle, emptyList())
        }
        return listOf(unique.remove(LIKED_ID)!!) + unique.values
    }

    private fun mergeOfflinePlaylists(
        current: List<OfflinePlaylist>,
        incoming: List<OfflinePlaylist>,
    ): List<OfflinePlaylist> {
        val merged = current.toMutableList()
        val indexes = merged.mapIndexed { index, playlist -> playlist.id to index }.toMap().toMutableMap()
        incoming.forEach { playlist ->
            val index = indexes[playlist.id]
            if (index == null) {
                indexes[playlist.id] = merged.size
                merged += playlist
            } else {
                val existing = merged[index]
                val known = existing.songs.mapTo(HashSet()) { it.playlistKey() }
                val additions = playlist.songs.filter { known.add(it.playlistKey()) }
                val orderedSongs = if (existing.isLiked) additions + existing.songs
                    else existing.songs + additions
                merged[index] = existing.copy(
                    title = existing.title.ifBlank { playlist.title },
                    songs = orderedSongs.map { it.stored() },
                    coverUrl = existing.coverUrl ?: playlist.coverUrl,
                )
            }
        }
        return normalizeBackupPlaylists(merged)
    }

    private inline fun mutate(change: (List<OfflinePlaylist>) -> List<OfflinePlaylist>) {
        synchronized(lock) { publish(change(_playlists.value)) }
    }

    /** Sets the list and the liked set together, Liked pinned first. */
    private fun publish(list: List<OfflinePlaylist>) {
        val liked = list.firstOrNull { it.isLiked } ?: OfflinePlaylist(LIKED_ID, likedTitle, emptyList())
        val ordered = listOf(liked.copy(title = likedTitle)) + list.filterNot { it.isLiked }
        _playlists.value = ordered
        _liked.value = liked.songs.mapTo(HashSet()) { it.playlistKey() }
    }

    /**
     * Only what playing and drawing a row needs. The queue fields a song picks
     * up on its way through the player are left behind: they describe where it
     * was played from last, not the file.
     */
    /**
     * A YouTube track keeps its video id whether it is streamed or cached.
     * Device files have no YouTube id, so their content/file URI is the key.
     */
    private fun Song.playlistKey(): String =
        videoId.takeIf {
            it.isNotBlank() && !it.startsWith("content://") && !it.startsWith("file://")
        } ?: localUri ?: videoId

    private fun Song.stored(): Song = Song(
        videoId = videoId,
        title = title,
        artist = artist,
        thumbnailUrl = thumbnailUrl,
        durationText = durationText,
        artistId = artistId,
        albumId = albumId,
        albumName = albumName,
        localUri = localUri,
        localPath = localPath,
        localDateAddedSeconds = localDateAddedSeconds,
        localDateModifiedSeconds = localDateModifiedSeconds,
        trackNumber = trackNumber,
    )

    private fun load(): List<OfflinePlaylist> {
        val raw = prefs.getString(KEY_PLAYLISTS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).map { i ->
                val obj = array.getJSONObject(i)
                val songs = obj.getJSONArray("songs")
                val id = obj.getString("id").also { require(it.isNotBlank()) { "Device playlist id is empty" } }
                val title = obj.optString("title").also { require(it.isNotBlank()) { "Device playlist title is empty" } }
                OfflinePlaylist(
                    id = id,
                    title = title,
                    songs = (0 until songs.length()).map { index ->
                        songFrom(songs.getJSONObject(index))
                            ?: error("Device playlist contains an invalid song entry")
                    },
                    coverUrl = obj.optString("coverUrl", null).takeIf { !it.isNullOrBlank() && it != "null" },
                )
            }
        }.onSuccess {
            dataUnreadable = hasUnreadableRecoveryReference()
            persistenceBlocked = false
        }.onFailure { failure ->
            dataUnreadable = true
            val preserved = preserveUnreadablePayload(raw)
            persistenceBlocked = !preserved
            DebugLog.w(
                "BitChord",
                if (preserved) "Preserved unreadable offline playlists before recovery"
                else "Could not preserve unreadable offline playlists; writes are blocked: ${failure.message}",
            )
        }.getOrElse { emptyList() }
    }

    private fun encodePlaylists(list: List<OfflinePlaylist>): String {
        val array = JSONArray()
        list.forEach { playlist ->
            val songs = JSONArray()
            playlist.songs.forEach { songs.put(it.toJson()) }
            array.put(
                JSONObject().apply {
                    put("id", playlist.id)
                    put("title", playlist.title)
                    putOpt("coverUrl", playlist.coverUrl)
                    put("songs", songs)
                },
            )
        }
        return array.toString()
    }

    private fun persist(list: List<OfflinePlaylist>) {
        synchronized(lock) {
            // A newer StateFlow value may have arrived while this conflated
            // collector was waiting for IO. Never let an older snapshot land
            // after a restore or a more recent playlist edit.
            if (list !== _playlists.value || persistenceBlocked) return@synchronized
            runCatching {
                prefs.edit().putString(KEY_PLAYLISTS, encodePlaylists(list)).apply()
            }.onFailure { DebugLog.w("BitChord", "Offline playlists not saved: ${it.message}") }
        }
    }

    private fun Song.toJson(): JSONObject = JSONObject().apply {
        put("videoId", videoId)
        put("title", title)
        put("artist", artist)
        putOpt("thumbnailUrl", thumbnailUrl)
        putOpt("durationText", durationText)
        putOpt("artistId", artistId)
        putOpt("albumId", albumId)
        putOpt("albumName", albumName)
        putOpt("localUri", localUri)
        putOpt("localPath", localPath)
        localDateAddedSeconds?.let { put("added", it) }
        localDateModifiedSeconds?.let { put("modified", it) }
        trackNumber?.let { put("track", it) }
    }

    private fun songFrom(obj: JSONObject): Song? {
        fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }
        val videoId = obj.text("videoId")
        val uri = obj.text("localUri")
        if (videoId == null && uri == null) return null
        return Song(
            videoId = videoId ?: uri.orEmpty(),
            title = obj.optString("title"),
            artist = obj.optString("artist"),
            thumbnailUrl = obj.text("thumbnailUrl"),
            durationText = obj.text("durationText"),
            artistId = obj.text("artistId"),
            albumId = obj.text("albumId"),
            albumName = obj.text("albumName"),
            localUri = uri,
            localPath = obj.text("localPath"),
            localDateAddedSeconds = if (obj.has("added")) obj.getLong("added") else null,
            localDateModifiedSeconds = if (obj.has("modified")) obj.getLong("modified") else null,
            trackNumber = if (obj.has("track")) obj.getInt("track") else null,
        )
    }
}

/**
 * As the Playlists tab lists it and its page opens — the same [LocalGroup]
 * an album out of the folder is. Liked keeps its heart rather than borrowing
 * the sleeve of whatever was liked last.
 */
fun OfflinePlaylist.toGroup(): LocalGroup = LocalGroup(
    browseId = browseId,
    title = title,
    subtitle = "",
    thumbnailUrl = if (isLiked) null else coverUrl ?: songs.firstNotNullOfOrNull { it.thumbnailUrl },
    type = com.music.bitchord.data.model.BrowseType.PLAYLIST,
    songs = songs,
)
