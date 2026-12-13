package com.music.bitchord.playback

import android.content.Context
import com.music.bitchord.data.lyrics.CommunityTtmlLyricsStore
import com.music.bitchord.data.lyrics.CustomLyricsStore
import com.music.bitchord.data.lyrics.EmbeddedLyrics
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Owns the lyrics lookup and lock-screen subtitle lifecycle for PlaybackService.
 *
 * The service supplies the current-track/player callbacks; this controller owns
 * lookup cancellation, stale-result protection, the subtitle ticker and cleanup.
 * It intentionally does not own playback or change queue/player state.
 */
internal class PlaybackLyricsController(
    context: Context,
    private val currentSong: () -> Song?,
    private val trackDurationMs: () -> Long,
    private val isPlaying: () -> Boolean,
    private val currentPositionMs: () -> Long,
    private val publishSubtitle: (String) -> Unit,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var lookupJob: Job? = null
    private var tickerJob: Job? = null
    private var lyrics: List<LyricLine>? = null
    private var lookupGeneration = 0L

    var currentSubtitle: String? = null
        private set

    fun loadForCurrentTrack() {
        val song = currentSong()
        val generation = ++lookupGeneration
        lookupJob?.cancel()
        lookupJob = null
        lyrics = null

        if (song == null || !AppSettings.syncedLyrics.value) {
            stopTicker()
            updateSubtitle()
            return
        }

        // Show the new track's artist while its lyrics are being resolved;
        // never leave the previous track's lyric line attached to this song.
        updateSubtitle()
        val durationMs = trackDurationMs().takeIf { it > 0L } ?: 0L

        lookupJob = scope.launch(Dispatchers.IO) {
            var found: List<LyricLine>? =
                CommunityTtmlLyricsStore.read(appContext.filesDir, song.videoId)
                    ?: CustomLyricsStore.read(appContext.filesDir, song.videoId)

            val localUri = song.localUri
            if (found == null && localUri != null) {
                found = EmbeddedLyrics.forUri(appContext, localUri)
            }

            if (found == null) {
                val result = LyricsRepository.lyrics(
                    videoId = song.videoId,
                    title = song.title,
                    artist = song.artist,
                    durationMs = durationMs,
                    album = song.albumName,
                    sources = AppSettings.lyricsSources.value
                        .filterNot { it == LyricsSource.SPICY_LYRICS }
                        .toSet(),
                    order = AppSettings.lyricsSourceOrder.value,
                    prioritizeSyllableSync = AppSettings.prioritizeSyllableSync.value,
                )
                found = result?.lines
            }

            withContext(Dispatchers.Main.immediate) {
                if (generation != lookupGeneration) return@withContext
                if (currentSong()?.videoId != song.videoId) return@withContext
                lyrics = found
                if (isPlaying()) updateSubtitle()
            }
        }
    }

    fun startTicker() {
        if (tickerJob?.isActive == true) return
        tickerJob = scope.launch {
            while (isActive) {
                updateSubtitle()
                delay(500L)
            }
        }
    }

    fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
        updateSubtitle()
    }

    fun updateSubtitle() {
        val song = currentSong() ?: run {
            currentSubtitle = null
            return
        }
        val lines = lyrics
        val positionMs = currentPositionMs()
        val subtitle = if (lines != null && lines.isNotEmpty() && AppSettings.syncedLyrics.value) {
            val index = lines.indexOfLast { it.timeMs <= positionMs }
            val line = lines.getOrNull(index)
            if (line != null && !line.isGap && line.text.isNotBlank()) {
                "♪ ${line.text}"
            } else {
                song.artist
            }
        } else {
            song.artist
        }

        if (subtitle != currentSubtitle) {
            currentSubtitle = subtitle
            publishSubtitle(subtitle)
        }
    }

    fun release() {
        lookupGeneration++
        lookupJob?.cancel()
        lookupJob = null
        tickerJob?.cancel()
        tickerJob = null
        lyrics = null
        currentSubtitle = null
        scope.cancel()
    }
}
