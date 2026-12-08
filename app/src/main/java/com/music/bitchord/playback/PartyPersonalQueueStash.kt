package com.music.bitchord.playback

import android.content.Context
import android.content.SharedPreferences
import androidx.media3.common.Player
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.preserveCorruptSnapshot
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Persists the user's personal queue, index, playhead, and playing state before
 * entering a Listen Together party, and restores it when the user leaves.
 *
 * Backed by SharedPreferences so the personal queue survives process death or
 * recreation while in a party.
 */
object PartyPersonalQueueStash {

    data class Snapshot(
        val songs: List<Song>,
        val index: Int,
        val positionMs: Long,
        val wasPlaying: Boolean,
    )

    private lateinit var prefs: SharedPreferences
    @Volatile private var persistenceBlocked = false
    @Volatile private var recoveryChecked = false
    private val json = Json { ignoreUnknownKeys = true }

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        persistenceBlocked = false
        recoveryChecked = false
    }

    fun initForTesting(testPrefs: SharedPreferences) {
        prefs = testPrefs
        persistenceBlocked = false
        recoveryChecked = false
    }

    /** Stash directly from a live player without replacing an earlier personal snapshot. */
    fun stashFromPlayer(player: Player): Boolean {
        if (!::prefs.isInitialized || hasStash()) return false
        if (player.playbackState == Player.STATE_IDLE) {
            // A just-recreated service may have restored LastPlayed into the
            // timeline without preparing Media3 yet. Its currentPosition is
            // still 0 in that state; use the durable index and playhead instead.
            if (stashFromLastPlayed(LastPlayed.load())) return true
        }
        if (player.mediaItemCount == 0) {
            // Player is empty; check if LastPlayed holds a restorable personal queue
            return stashFromLastPlayed(LastPlayed.load())
        }
        val songs = (0 until player.mediaItemCount).mapNotNull { idx ->
            player.getMediaItemAt(idx).toSong().takeUnless { it.isDeviceFile() }
        }
        if (songs.isEmpty()) return false
        val safeIndex = player.currentMediaItemIndex.coerceIn(0, songs.size - 1)
        return stashIfAbsent(
            songs = songs,
            index = safeIndex,
            positionMs = player.currentPosition.coerceAtLeast(0L),
            wasPlaying = player.playWhenReady,
        )
    }

    /**
     * Use the durable queue snapshot when Media3 has not prepared its restored
     * timeline yet (or has no timeline at all).
     */
    internal fun stashFromLastPlayed(snapshot: LastPlayed.Snapshot?): Boolean {
        if (snapshot == null || snapshot.songs.isEmpty()) return false
        return stashIfAbsent(
            songs = snapshot.songs,
            index = snapshot.index,
            positionMs = snapshot.positionMs,
            wasPlaying = false,
        )
    }

    /**
     * Keep the first snapshot taken before a party. A service recreation while
     * already in a party must not replace it with the party's queue (often at
     * position zero while Media3 is still preparing the restored timeline).
     */
    fun stashIfAbsent(songs: List<Song>, index: Int, positionMs: Long, wasPlaying: Boolean): Boolean {
        if (!::prefs.isInitialized || songs.isEmpty()) return false
        ensureRecoveryChecked()
        if (hasStash()) return false
        stash(songs, index, positionMs, wasPlaying)
        return hasStash()
    }

    fun stash(songs: List<Song>, index: Int, positionMs: Long, wasPlaying: Boolean) {
        if (!::prefs.isInitialized) return
        ensureRecoveryChecked()
        if (persistenceBlocked || songs.isEmpty()) return
        val safeIndex = index.coerceIn(songs.indices)
        val stored = StoredQueue(
            tracks = songs.map { StoredTrack.from(it) },
            index = safeIndex,
            positionMs = positionMs.coerceAtLeast(0L),
            wasPlaying = wasPlaying,
        )
        val encoded = runCatching {
            json.encodeToString(StoredQueue.serializer(), stored)
        }.getOrNull() ?: return
        prefs.edit().putString(KEY_STASH, encoded).commit()
    }

    fun hasStash(): Boolean {
        if (!::prefs.isInitialized) return false
        return prefs.contains(KEY_STASH)
    }

    fun load(): Snapshot? {
        if (!::prefs.isInitialized) return null
        recoveryChecked = true
        val raw = try {
            prefs.getString(KEY_STASH, null)
        } catch (_: Exception) {
            persistenceBlocked = true
            return null
        } ?: return null
        val stored = runCatching { json.decodeFromString<StoredQueue>(raw) }.getOrElse {
            preserveUnreadableStash(raw)
            return null
        }
        if (stored.tracks.isEmpty()) {
            preserveUnreadableStash(raw)
            return null
        }
        persistenceBlocked = false
        val songs = stored.tracks.map(StoredTrack::toSong)
        return Snapshot(
            songs = songs,
            index = stored.index.coerceIn(songs.indices),
            positionMs = stored.positionMs.coerceAtLeast(0L),
            wasPlaying = stored.wasPlaying,
        )
    }

    /**
     * Called by PlaybackService during startup. A live party owns the player,
     * but the personal snapshot must survive until that party is left. Outside
     * a party it is a one-shot restore and can be consumed immediately.
     */
    fun loadForServiceStart(isInParty: Boolean): Snapshot? {
        val snapshot = load()
        // A malformed snapshot must remain available in its recovery slot and
        // must not be mistaken for an already-consumed personal queue.
        if (!persistenceBlocked && (!isInParty || snapshot == null)) clear()
        return snapshot
    }

    private fun ensureRecoveryChecked() {
        if (!recoveryChecked) load()
    }

    private fun preserveUnreadableStash(raw: String) {
        persistenceBlocked = !prefs.preserveCorruptSnapshot(KEY_STASH, raw)
    }

    fun clear() {
        if (!::prefs.isInitialized) return
        persistenceBlocked = false
        recoveryChecked = true
        prefs.edit().remove(KEY_STASH).commit()
    }

    @Serializable
    private data class StoredQueue(
        val tracks: List<StoredTrack>,
        val index: Int = 0,
        val positionMs: Long = 0L,
        val wasPlaying: Boolean = false,
    )

    @Serializable
    private data class StoredTrack(
        val id: String,
        val title: String,
        val artist: String,
        val artwork: String? = null,
        val auto: Boolean = false,
        val tier: String? = null,
        val entryId: String? = null,
        val local: String? = null,
        val path: String? = null,
        val duration: String? = null,
        val album: String? = null,
        val explicit: Boolean? = null,
        val video: Boolean = false,
        val radio: String? = null,
        val source: String? = null,
        val sourceType: String? = null,
        val sourceId: String? = null,
    ) {
        fun toSong(): Song {
            val resolvedTier = tier?.let { runCatching { com.music.bitchord.data.model.QueueTier.valueOf(it) }.getOrNull() }
                ?: if (auto) com.music.bitchord.data.model.QueueTier.AUTOPLAY else com.music.bitchord.data.model.QueueTier.CONTEXT
            return Song(
                videoId = id,
                title = title,
                artist = artist,
                thumbnailUrl = artwork,
                durationText = duration,
                albumName = album,
                isExplicit = explicit,
                isVideo = video,
                queueTier = resolvedTier,
                queueEntryId = entryId,
                radioName = radio,
                playbackSource = source,
                playbackSourceType = sourceType?.let {
                    runCatching { com.music.bitchord.data.model.PlaybackSourceType.valueOf(it) }.getOrNull()
                },
                playbackSourceId = sourceId,
                localUri = local,
                localPath = path,
            )
        }

        companion object {
            fun from(song: Song) = StoredTrack(
                id = song.videoId,
                title = song.title,
                artist = song.artist,
                artwork = song.thumbnailUrl,
                auto = song.fromAutoplay,
                tier = song.queueTier.name,
                entryId = song.queueEntryId,
                local = song.localUri,
                path = song.localPath,
                duration = song.durationText,
                album = song.albumName,
                explicit = song.isExplicit,
                video = song.isVideo,
                radio = song.radioName,
                source = song.playbackSource,
                sourceType = song.playbackSourceType?.name,
                sourceId = song.playbackSourceId,
            )
        }
    }

    private fun Song.isDeviceFile(): Boolean =
        videoId.startsWith("content://") || videoId.startsWith("file://")

    private const val PREFS_NAME = "bitchord_party_queue_stash"
    private const val KEY_STASH = "stashed_queue"
}
