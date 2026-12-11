package com.music.bitchord.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import com.music.bitchord.data.storage.decodeJsonStore
import com.music.bitchord.data.preserveCorruptSnapshot
import com.music.bitchord.data.planCorruptRecoveryRotation
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A user-owned grouping of playlist references.
 *
 * Folder membership stores browse ids only. It never copies or owns a playlist,
 * so deleting a folder cannot delete songs or the source playlist.
 */
data class PlaylistFolder(
    val id: String,
    val title: String,
    val playlistBrowseIds: List<String> = emptyList(),
)

object PlaylistFolders {
    private const val PREF_NAME = "bitchord_playlist_folders"
    private const val KEY_FOLDERS = "folders_json"
    private const val KEY_UNREADABLE_FOLDERS = "folders_json_unreadable_backup"

    private lateinit var prefs: SharedPreferences
    private val lock = Any()
    private val _folders = MutableStateFlow<List<PlaylistFolder>>(emptyList())
    val folders = _folders.asStateFlow()
    private val _isReadOnly = MutableStateFlow(false)
    val isReadOnly = _isReadOnly.asStateFlow()

    fun init(context: Context) {
        if (this::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        _folders.value = load()
    }

    /**
     * Creates or edits a folder and replaces its membership with [playlistBrowseIds].
     * A playlist selected here is moved out of any other folder, never duplicated.
     * Returns null when the title is blank.
     */
    fun save(
        id: String?,
        title: String,
        playlistBrowseIds: Collection<String>,
    ): PlaylistFolder? {
        checkWritable()
        val cleanTitle = title.trim().takeIf(String::isNotEmpty) ?: return null
        val folderId = id?.trim()?.takeIf(String::isNotEmpty) ?: UUID.randomUUID().toString()
        val selected = playlistBrowseIds.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.distinct()

        synchronized(lock) {
            val existing = _folders.value.any { it.id == folderId }
            val updated = if (existing) {
                _folders.value.map { folder ->
                    when {
                        folder.id == folderId -> folder.copy(title = cleanTitle, playlistBrowseIds = selected)
                        else -> folder.copy(playlistBrowseIds = folder.playlistBrowseIds.filterNot { it in selected })
                    }
                }
            } else {
                _folders.value.map { folder ->
                    folder.copy(playlistBrowseIds = folder.playlistBrowseIds.filterNot { it in selected })
                } + PlaylistFolder(folderId, cleanTitle, selected)
            }
            publishAndPersist(normalizePlaylistFolders(updated))
        }
        return _folders.value.firstOrNull { it.id == folderId }
    }

    /** Assigns one playlist to [folderId], removing it from every other folder. */
    fun movePlaylist(folderId: String, playlistBrowseId: String): Boolean {
        checkWritable()
        val cleanId = folderId.trim()
        val browseId = playlistBrowseId.trim()
        if (cleanId.isEmpty() || browseId.isEmpty()) return false
        synchronized(lock) {
            if (_folders.value.none { it.id == cleanId }) return false
            publishAndPersist(assignPlaylistToFolder(_folders.value, cleanId, browseId))
        }
        return true
    }

    /** Removes a playlist reference from this folder only. The playlist remains untouched. */
    fun removePlaylist(folderId: String, playlistBrowseId: String) {
        checkWritable()
        synchronized(lock) {
            val cleanId = folderId.trim()
            val browseId = playlistBrowseId.trim()
            publishAndPersist(removePlaylistReference(_folders.value, cleanId, browseId))
        }
    }

    /** Deletes only folder metadata. Playlists and tracks are never deleted. */
    fun delete(folderId: String) {
        checkWritable()
        synchronized(lock) {
            val cleanId = folderId.trim()
            publishAndPersist(_folders.value.filterNot { it.id == cleanId })
        }
    }

    /**
     * Restores folder metadata from a backup. Merge keeps existing folder names
     * and combines memberships; replace uses only the incoming folder list.
     */
    fun restoreFromBackup(incoming: List<PlaylistFolder>, merge: Boolean): Int {
        check(this::prefs.isInitialized) { "Playlist folder storage is not initialized" }
        if (_isReadOnly.value) {
            require(!merge) { "Unreadable playlist folder data can only be recovered with a Replace restore" }
            check(ensureUnreadableBackup()) { "Could not preserve the unreadable playlist folder data before recovery" }
        } else {
            checkWritable()
        }
        val normalizedIncoming = normalizePlaylistFolders(incoming)
        synchronized(lock) {
            val next = if (merge) mergePlaylistFolders(_folders.value, normalizedIncoming) else normalizedIncoming
            val encoded = encode(next)
            check(prefs.edit().putString(KEY_FOLDERS, encoded).commit()) {
                "Could not save restored playlist folders"
            }
            _folders.value = next
            _isReadOnly.value = false
            return next.size
        }
    }

    private fun checkWritable() {
        check(this::prefs.isInitialized) { "Playlist folder storage is not initialized" }
        check(!_isReadOnly.value) {
            "Playlist folder data could not be read. The original data was preserved; editing is disabled."
        }
        if (prefs.contains(KEY_UNREADABLE_FOLDERS)) {
            check(prefs.edit().remove(KEY_UNREADABLE_FOLDERS).commit()) {
                "Could not clear the previous playlist folder recovery copy before editing"
            }
        }
    }

    private fun publishAndPersist(value: List<PlaylistFolder>) {
        val normalized = normalizePlaylistFolders(value)
        check(prefs.edit().putString(KEY_FOLDERS, encode(normalized)).commit()) {
            "Could not save playlist folders"
        }
        _folders.value = normalized
        _isReadOnly.value = false
    }

    private fun preserveLatestUnreadableBackup(raw: String): Boolean {
        val existing = runCatching { prefs.getString(KEY_UNREADABLE_FOLDERS, null) }.getOrElse { return false }
        val rotation = planCorruptRecoveryRotation(existing, raw)
        if (rotation.previousSnapshot != null &&
            !prefs.preserveCorruptSnapshot(KEY_UNREADABLE_FOLDERS, rotation.previousSnapshot)
        ) return false
        return rotation.currentSnapshot?.let { snapshot ->
            prefs.edit().putString(KEY_UNREADABLE_FOLDERS, snapshot).commit()
        } ?: true
    }

    private fun ensureUnreadableBackup(): Boolean {
        val raw = prefs.getString(KEY_FOLDERS, null) ?: return false
        return preserveLatestUnreadableBackup(raw)
    }

    /** Restores the original unreadable bytes if a multi-store backup transaction rolls back. */
    fun restoreUnreadableBackup() {
        check(this::prefs.isInitialized) { "Playlist folder storage is not initialized" }
        val raw = prefs.getString(KEY_UNREADABLE_FOLDERS, null)
            ?: prefs.getString(KEY_FOLDERS, null)
            ?: error("No preserved playlist folder data is available")
        check(prefs.edit().putString(KEY_FOLDERS, raw).commit()) {
            "Could not roll back the unreadable playlist folder data"
        }
        _folders.value = emptyList()
        _isReadOnly.value = true
    }

    private fun load(): List<PlaylistFolder> {
        val raw = prefs.getString(KEY_FOLDERS, null)
        val result = decodeJsonStore(
            raw = raw,
            emptyValue = emptyList(),
        ) { raw ->
            val array = JSONArray(raw)
            require(array.length() <= 10_000) { "Too many playlist folders" }
            val decoded = (0 until array.length()).map { index ->
                val item = array.optJSONObject(index) ?: error("Invalid playlist folder at index $index")
                val id = (item.opt("id") as? String)?.trim()?.takeIf(String::isNotEmpty)
                    ?: error("Playlist folder is missing its id")
                val title = (item.opt("title") as? String)?.trim()?.takeIf(String::isNotEmpty)
                    ?: error("Playlist folder is missing its title")
                val playlistIds = item.optJSONArray("playlists")
                    ?: error("Playlist folder has invalid or missing membership data")
                val memberships = (0 until playlistIds.length()).map { playlistIndex ->
                    (playlistIds.get(playlistIndex) as? String)?.trim()?.takeIf(String::isNotEmpty)
                        ?: error("Playlist folder has an invalid playlist reference")
                }
                PlaylistFolder(id, title, memberships)
            }
            val normalized = normalizePlaylistFolders(decoded)
            require(normalized.size == decoded.size) { "Duplicate playlist folder ids" }
            require(normalized.sumOf { it.playlistBrowseIds.size } == decoded.sumOf { it.playlistBrowseIds.size }) {
                "Duplicate playlist folder memberships"
            }
            normalized
        }
        if (result.isReadOnly) {
            _isReadOnly.value = true
            result.unreadableRaw?.let(::preserveLatestUnreadableBackup)
        }
        return result.value
    }

    private fun encode(value: List<PlaylistFolder>): String {
        val array = JSONArray()
        value.forEach { folder ->
            array.put(
                JSONObject().apply {
                    put("id", folder.id)
                    put("title", folder.title)
                    put("playlists", JSONArray(folder.playlistBrowseIds))
                },
            )
        }
        return array.toString()
    }
}

/** Normalizes user input and guarantees each playlist belongs to at most one folder. */
internal fun normalizePlaylistFolders(folders: List<PlaylistFolder>): List<PlaylistFolder> {
    val seenFolderIds = HashSet<String>()
    val seenPlaylists = HashSet<String>()
    return folders.mapNotNull { folder ->
        val id = folder.id.trim()
        val title = folder.title.trim()
        if (id.isEmpty() || title.isEmpty() || !seenFolderIds.add(id)) return@mapNotNull null
        val members = folder.playlistBrowseIds.mapNotNull { it.trim().takeIf(String::isNotEmpty) }
            .filter { seenPlaylists.add(it) }
            .distinct()
        PlaylistFolder(id, title, members)
    }
}

/** Merge by stable folder id, preserving existing names while adding unseen memberships. */
internal fun mergePlaylistFolders(
    current: List<PlaylistFolder>,
    incoming: List<PlaylistFolder>,
): List<PlaylistFolder> {
    val merged = current.toMutableList()
    val indexes = merged.mapIndexed { index, folder -> folder.id to index }.toMap()
    incoming.forEach { folder ->
        val index = indexes[folder.id]
        if (index == null) {
            merged += folder
        } else {
            val existing = merged[index]
            merged[index] = existing.copy(
                title = existing.title.ifBlank { folder.title },
                playlistBrowseIds = (existing.playlistBrowseIds + folder.playlistBrowseIds).distinct(),
            )
        }
    }
    return normalizePlaylistFolders(merged)
}

/** Moves [playlistBrowseId] into one folder, removing old memberships first. */
internal fun assignPlaylistToFolder(
    folders: List<PlaylistFolder>,
    folderId: String,
    playlistBrowseId: String,
): List<PlaylistFolder> {
    if (folders.none { it.id == folderId } || playlistBrowseId.isBlank()) return normalizePlaylistFolders(folders)
    return normalizePlaylistFolders(
        folders.map { folder ->
            when {
                folder.id == folderId -> folder.copy(
                    playlistBrowseIds = (folder.playlistBrowseIds.filterNot { it == playlistBrowseId } + playlistBrowseId),
                )
                else -> folder.copy(playlistBrowseIds = folder.playlistBrowseIds.filterNot { it == playlistBrowseId })
            }
        },
    )
}

/** Removes a stale or intentionally removed playlist reference without touching its source playlist. */
internal fun removePlaylistReference(
    folders: List<PlaylistFolder>,
    folderId: String,
    playlistBrowseId: String,
): List<PlaylistFolder> {
    if (folderId.isBlank() || playlistBrowseId.isBlank()) return normalizePlaylistFolders(folders)
    return normalizePlaylistFolders(
        folders.map { folder ->
            if (folder.id == folderId) {
                folder.copy(playlistBrowseIds = folder.playlistBrowseIds.filterNot { it == playlistBrowseId })
            } else {
                folder
            }
        },
    )
}
