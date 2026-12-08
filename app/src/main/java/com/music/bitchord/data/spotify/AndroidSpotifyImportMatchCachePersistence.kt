package com.music.bitchord.data.spotify

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.preserveCorruptSnapshot
import com.music.bitchord.data.model.Song
import org.json.JSONArray
import org.json.JSONObject

/**
 * Device-local storage for confirmed Spotify-to-YouTube Music match decisions.
 *
 * This is device-local cache storage, not an account sync format. Entries
 * contain no Spotify/Google credentials. Explicit listener-selected rows carry
 * a provenance flag so Backup & Restore can export only those decisions;
 * automatic guesses remain disposable cache data.
 */
class AndroidSpotifyImportMatchCachePersistence(context: Context) : SpotifyImportMatchCachePersistence {
    private val preferences: SharedPreferences = context.applicationContext.getSharedPreferences(
        PREF_NAME,
        Context.MODE_PRIVATE,
    )
    @Volatile private var persistenceBlocked = false
    @Volatile private var recoverySnapshotPreserved = false

    private data class PersistedState(
        val values: Map<String, Any>,
        val persistenceBlocked: Boolean,
        val recoverySnapshotPreserved: Boolean,
    )

    /**
     * SharedPreferences.all returns the original strings, including malformed
     * JSON and the recovery slot. Copy the primitive map without parsing it so
     * a later restore failure can put the exact prior state back.
     */
    override fun snapshot(): SpotifyImportMatchCachePersistenceSnapshot {
        val values = preferences.all.mapValues { (_, value) ->
            when (value) {
                is Set<*> -> value.filterIsInstance<String>().toSet()
                is String, is Boolean, is Int, is Long, is Float -> value
                else -> error("Unsupported Spotify cache preference value")
            }
        }
        return SpotifyImportMatchCachePersistenceSnapshot(
            PersistedState(
                values = values,
                persistenceBlocked = persistenceBlocked,
                recoverySnapshotPreserved = recoverySnapshotPreserved,
            ),
        )
    }

    override fun restoreSnapshot(snapshot: SpotifyImportMatchCachePersistenceSnapshot): Boolean {
        val state = snapshot.platformState as? PersistedState ?: return false
        return runCatching {
            val editor = preferences.edit().clear()
            state.values.forEach { (key, value) ->
                when (value) {
                    is String -> editor.putString(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                    else -> error("Unsupported Spotify cache preference value")
                }
            }
            val committed = editor.commit()
            if (committed) {
                persistenceBlocked = state.persistenceBlocked
                recoverySnapshotPreserved = state.recoverySnapshotPreserved
            }
            committed
        }.getOrDefault(false)
    }

    override fun load(): List<SpotifyImportCachedMatch> {
        val raw = try {
            preferences.getString(KEY_CACHE, null)
        } catch (_: Exception) {
            persistenceBlocked = true
            return emptyList()
        } ?: return emptyList()
        val root = runCatching { JSONObject(raw) }.getOrElse {
            preserveUnreadable(raw)
            return emptyList()
        }
        val version = root.optInt(KEY_VERSION, -1)
        if (version !in MIN_SCHEMA_VERSION..SCHEMA_VERSION) {
            preserveUnreadable(raw)
            return emptyList()
        }
        val array = root.optJSONArray(KEY_ENTRIES) ?: run {
            preserveUnreadable(raw)
            return emptyList()
        }

        var malformedEntry = false
        val decoded = buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index)
                if (item == null) {
                    malformedEntry = true
                    continue
                }
                val key = item.optString("key")
                    .takeIf { it.isNotBlank() && it.length <= MAX_CACHE_KEY_LENGTH }
                val song = item.optJSONObject("song")?.toCachedSong()
                if (key == null || song == null) {
                    malformedEntry = true
                    continue
                }
                add(
                    SpotifyImportCachedMatch(
                        cacheKey = key,
                        song = song,
                        // Schema v1 did not record provenance; do not silently
                        // promote old automatic guesses to portable manual choices.
                        manual = version >= 2 && item.optBoolean("manual", false),
                    ),
                )
            }
        }
        if (malformedEntry) preserveUnreadable(raw)
        return retainManualAndRecentAutomatic(decoded)
    }

    private fun preserveUnreadable(raw: String) {
        persistenceBlocked = true
        recoverySnapshotPreserved = preferences.preserveCorruptSnapshot(KEY_CACHE, raw)
    }

    override fun isReadable(): Boolean = !persistenceBlocked

    override fun save(entries: List<SpotifyImportCachedMatch>) {
        if (persistenceBlocked) return
        runCatching {
            preferences.edit().putString(KEY_CACHE, encodeEntries(entries)).apply()
        }
    }

    /**
     * An explicit Backup & Restore operation may replace a quarantined cache,
     * but only after the exact previous bytes have been committed to recovery.
     * Ordinary import checkpoints still go through [save] and remain blocked.
     */
    override fun replace(entries: List<SpotifyImportCachedMatch>): Boolean {
        if (persistenceBlocked && !recoverySnapshotPreserved) return false
        return runCatching {
            val committed = preferences.edit().putString(KEY_CACHE, encodeEntries(entries)).commit()
            if (committed) {
                persistenceBlocked = false
                recoverySnapshotPreserved = false
            }
            committed
        }.getOrDefault(false)
    }

    private fun encodeEntries(entries: List<SpotifyImportCachedMatch>): String {
        val array = JSONArray()
        retainManualAndRecentAutomatic(entries).forEach { entry ->
            if (entry.cacheKey.isBlank() || entry.cacheKey.length > MAX_CACHE_KEY_LENGTH) return@forEach
            if (entry.song.videoId.isBlank()) return@forEach
            array.put(
                JSONObject()
                    .put("key", entry.cacheKey)
                    .put("song", entry.song.toCacheJson())
                    .put("manual", entry.manual),
            )
        }
        return JSONObject()
            .put(KEY_VERSION, SCHEMA_VERSION)
            .put(KEY_ENTRIES, array)
            .toString()
    }

    private fun Song.toCacheJson(): JSONObject = JSONObject().apply {
        put("videoId", videoId)
        put("title", title)
        put("artist", artist)
        putNullable("thumbnailUrl", thumbnailUrl)
        putNullable("durationText", durationText)
        putNullable("artistId", artistId)
        putNullable("albumId", albumId)
        putNullable("albumName", albumName)
        put("artists", JSONArray().apply {
            this@toCacheJson.artists.forEach { artist ->
                put(
                    JSONObject()
                        .put("name", artist.name)
                        .putNullable("browseId", artist.browseId),
                )
            }
        })
        put("isVideo", isVideo)
        put("isVideoOrigin", isVideoOrigin)
        putNullable("sourceQuality", sourceQuality)
        put("sourceHiRes", sourceHiRes)
        put("isExplicit", isExplicit ?: JSONObject.NULL)
        put("isPodcastEpisode", isPodcastEpisode)
    }

    private fun JSONObject.toCachedSong(): Song? {
        val id = optText("videoId")?.takeIf { it.length <= MAX_VIDEO_ID_LENGTH } ?: return null
        val isVideo = optBoolean("isVideo", false)
        val artistList = optJSONArray("artists")?.let { array ->
            buildList {
                for (index in 0 until array.length()) {
                    val artist = array.optJSONObject(index) ?: continue
                    val name = artist.optText("name") ?: continue
                    add(ArtistRef(name = name, browseId = artist.optText("browseId")))
                }
            }
        }.orEmpty()
        val explicit = if (has("isExplicit") && !isNull("isExplicit")) {
            optBoolean("isExplicit")
        } else {
            null
        }

        return Song(
            videoId = id,
            title = optString("title").take(MAX_TEXT_LENGTH),
            artist = optString("artist").take(MAX_TEXT_LENGTH),
            thumbnailUrl = optText("thumbnailUrl"),
            durationText = optText("durationText"),
            artistId = optText("artistId"),
            artists = artistList,
            albumId = optText("albumId"),
            albumName = optText("albumName"),
            isVideo = isVideo,
            isVideoOrigin = optBoolean("isVideoOrigin", isVideo),
            sourceQuality = optText("sourceQuality"),
            sourceHiRes = optBoolean("sourceHiRes", false),
            isExplicit = explicit,
            isPodcastEpisode = optBoolean("isPodcastEpisode", false),
        )
    }

    private fun JSONObject.putNullable(key: String, value: String?): JSONObject {
        put(key, value ?: JSONObject.NULL)
        return this
    }

    private fun JSONObject.optText(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).takeIf { it.isNotBlank() && it != "null" }
    }

    /**
     * Manual choices are user data, not disposable search cache. Keep every
     * manual entry and use the 512-row budget only for automatic guesses.
     */
    private fun retainManualAndRecentAutomatic(
        entries: List<SpotifyImportCachedMatch>,
    ): List<SpotifyImportCachedMatch> {
        val manualCount = entries.count { it.manual }
        val automaticCount = entries.size - manualCount
        val automaticCapacity = (MAX_ENTRIES - manualCount).coerceAtLeast(0)
        val automaticToSkip = (automaticCount - automaticCapacity).coerceAtLeast(0)
        var automaticIndex = 0
        return entries.filter { entry ->
            if (entry.manual) {
                true
            } else {
                automaticIndex++ >= automaticToSkip
            }
        }
    }

    private companion object {
        const val PREF_NAME = "bitchord_spotify_match_cache"
        const val KEY_CACHE = "confirmed_matches_json"
        const val KEY_VERSION = "schema_version"
        const val KEY_ENTRIES = "entries"
        const val MIN_SCHEMA_VERSION = 1
        const val SCHEMA_VERSION = 2
        const val MAX_ENTRIES = 512
        const val MAX_CACHE_KEY_LENGTH = 128
        const val MAX_VIDEO_ID_LENGTH = 256
        const val MAX_TEXT_LENGTH = 2_048
    }
}
