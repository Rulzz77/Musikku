package com.music.bitchord.ui.player

import android.content.Context
import android.os.SystemClock
import android.view.TextureView
import android.view.ViewGroup
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.metrolist.innertubex.extraction.StreamResolveException
import com.music.bitchord.data.Http
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.innertube.InnerTubeXResolver
import com.music.bitchord.data.innertube.StreamResolver
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.playback.ChunkedDataSource
import com.music.bitchord.ui.rememberIsForeground
import com.music.bitchord.ui.performance.DevicePerformanceProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A music video's picture, the way the web player's videoDeck plays one: a
 * second ExoPlayer, video only and silent, held to the main player's clock.
 *
 * The audio is untouched — it stays in [com.music.bitchord.playback.PlaybackService]
 * with everything that runs on it (the cache, the EQ, crossfade, Listen
 * Together) — and stays the clock. The picture follows it: its rate nudged a
 * few percent for small drift, a seek for a large one. It streams only while a
 * surface wants it, so a music video playing with the screen off or the player
 * shut costs no more data than the song.
 *
 * Surfaces take turns holding the one decoder, the last one mounted in front —
 * the full player over the mini player, the landscape player over either — as
 * only one of them is ever on screen at a time.
 */
@OptIn(UnstableApi::class)
object MusicVideoEngine {

    private const val TAG = "MusicVideo"

    /** Past this the picture jumps to the audio; under it, its rate is nudged. */
    private const val SEEK_DRIFT_MS = 450L
    private const val IGNORE_DRIFT_MS = 25L
    private const val SYNC_EVERY_MS = 250L

    /** No second seek inside this, while the first is still landing. */
    private const val SEEK_COOLDOWN_MS = 1_500L

    /** How long the picture outlives its last surface: a rotation, a sheet reopened. */
    private const val RELEASE_GRACE_MS = 4_000L

    /** Bounded ranges, for the same reason as the audio — see [ChunkedDataSource]. */
    private const val CHUNK_BYTES = 1L * 1024 * 1024

    /** A googlevideo URL lives about six hours; a resolved stream is reused well inside that. */
    private const val STREAM_TTL_MS = 60 * 60 * 1000L
    private const val PREFETCH_TTL_MS = 5 * 60 * 1000L
    private const val PREFETCH_RESOLVE_TIMEOUT_MS = 5_000L
    private const val PREFETCH_PLAYER_TTL_MS = 12_000L
    private const val MAX_PREFETCHED_STREAMS = 8

    private val scope = MainScope()

    private var controller: Player? = null
    private var player: ExoPlayer? = null
    private class Surface(val view: TextureView, val priority: Int, val videoId: String)

    private val surfaces = ArrayList<Surface>()

    /** The surface in front: the highest priority, the latest of equals. */
    private fun topSurface(): Surface? = surfaces.lastOrNull { s -> surfaces.none { it.priority > s.priority } }
    private fun top(): TextureView? = topSurface()?.view

    /** The video loaded (or loading) into [player]. */
    private var loadedId: String? = null
    private var loadJob: Job? = null
    private var syncJob: Job? = null
    private var releaseJob: Job? = null
    private var prewarmReleaseJob: Job? = null
    private var firstFrameWatchdog: Job? = null
    private var lastSeekAt = 0L
    private var seekStartedAt = 0L

    /** How far ahead of the audio a seek is aimed: what the last one took to land. */
    private var seekLeadMs = 250L

    /** Startup milestones for diagnosing resolver, network and decoder latency separately. */
    private var loadStartedAtMs = 0L
    private var streamReadyAtMs = 0L
    private var prepareStartedAtMs = 0L
    private var decoderReadyAtMs = 0L
    private var firstFrameLoggedFor: String? = null

    /** Resolved streams by video: the stream, the height it was asked at, and when. */
    private val streams = LinkedHashMap<String, Triple<InnerTubeXResolver.VideoStream, Int, Long>>()

    private data class PrefetchedStream(
        val cap: Int,
        val startedAtMs: Long,
        val task: Deferred<Result<InnerTubeXResolver.VideoStream?>>,
    )

    /** Resolver work started during the audio crossfade; consumed by [load]. */
    private val prefetchedStreams = LinkedHashMap<String, PrefetchedStream>()

    /**
     * Tracks with no picture to show, so a track change back to one doesn't ask
     * again — until the session changes, which can open an age gate.
     */
    private val noPicture = HashSet<String>()

    /** Videos the age gate stopped, asked as age-restricted from the start. */
    private val ageGated = HashSet<String>()

    /** Clients whose picture googlevideo refused mid-playback, by video. */
    private val refused = HashMap<String, MutableSet<String>>()

    /** The client that minted the loaded picture, for [refused]. */
    private var loadedProfile: String? = null

    init {
        // Signing in is what opens an age gate, so every "no picture" verdict
        // and every URL minted for the old session is owed a fresh ask.
        scope.launch {
            InnerTubeXResolver.sessionGeneration.drop(1).collect {
                noPicture.clear()
                streams.clear()
                prefetchedStreams.values.forEach { it.task.cancel() }
                prefetchedStreams.clear()
                refused.clear()
                fallbackCaps.clear()
                fallbackAttemptedUris.clear()
                _failedVideoId.value = null
                refresh()
            }
        }
        scope.launch {
            AppSettings.preferMusicOnly.drop(1).collect { preferMusicOnly ->
                if (preferMusicOnly) {
                    // Audio Only means no speculative picture work either:
                    // cancel pending video lookups and release the silent player.
                    prefetchedStreams.values.forEach { it.task.cancel() }
                    prefetchedStreams.clear()
                    unload()
                } else {
                    refresh()
                }
            }
        }
    }

    private val _shownVideoId = MutableStateFlow<String?>(null)

    /** The video whose frames are on screen now, once its first one has landed. */
    val shownVideoId: StateFlow<String?> = _shownVideoId.asStateFlow()

    private val _failedVideoId = MutableStateFlow<String?>(null)
    /** The latest video whose picture could not be loaded; lets the UI stop an endless spinner. */
    val failedVideoId: StateFlow<String?> = _failedVideoId.asStateFlow()

    private val _frameOn = MutableStateFlow<TextureView?>(null)

    /** The surface the last frame was drawn to. */
    internal val frameOn: StateFlow<TextureView?> = _frameOn.asStateFlow()

    private val _quality = MutableStateFlow(MusicVideoQualityUi())

    /** The heights the loaded video offers, the held one, and the one on screen. */
    val quality: StateFlow<MusicVideoQualityUi> = _quality.asStateFlow()

    private var prefs: android.content.SharedPreferences? = null

    /** What the loaded stream was asked for, so a failed high one can step down once. */
    private var loadedCap = 0

    /** Lower per-video cap retained after a decoder or track-selection fallback. */
    private val fallbackCaps = LinkedHashMap<String, Int>()

    /** A stream URL gets one quality retry, even if Media3 reports the same failure twice. */
    private val fallbackAttemptedUris = LinkedHashSet<String>()

    private val _playing = MutableStateFlow(false)

    /** Whether the audio the picture follows is playing — what keeps the screen awake. */
    val playing: StateFlow<Boolean> = _playing.asStateFlow()

    private val _aspect = MutableStateFlow(16f / 9f)

    /** The picture's width over its height. */
    val aspect: StateFlow<Float> = _aspect.asStateFlow()

    private val controllerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = refresh()
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _playing.value = isPlaying
            if (isPlaying && loadedId == null) refresh() else sync()
        }
        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) = sync()
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            // A seek on the audio: follow it at once rather than on the next tick.
            lastSeekAt = 0L
            sync()
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            firstFrameWatchdog?.cancel()
            firstFrameWatchdog = null
            _failedVideoId.value = null
            val visibleSurface = top() ?: return
            _frameOn.value = visibleSurface
            _shownVideoId.value = loadedId

            val id = loadedId
            if (id != null && firstFrameLoggedFor != id) {
                firstFrameLoggedFor = id
                val now = SystemClock.elapsedRealtime()
                val totalMs = (now - loadStartedAtMs).coerceAtLeast(0L)
                val streamMs = if (streamReadyAtMs > 0L) (streamReadyAtMs - loadStartedAtMs).coerceAtLeast(0L) else -1L
                val decoderMs = if (prepareStartedAtMs > 0L) (now - prepareStartedAtMs).coerceAtLeast(0L) else -1L
                val readyMs = if (decoderReadyAtMs > 0L && prepareStartedAtMs > 0L) {
                    (decoderReadyAtMs - prepareStartedAtMs).coerceAtLeast(0L)
                } else {
                    -1L
                }
                TrackLog.d(
                    TAG,
                    "video: first frame in ${totalMs}ms (stream ${streamMs}ms, decoder ${decoderMs}ms, ready ${readyMs}ms)",
                    about = id,
                )
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            val width = videoSize.width * videoSize.pixelWidthHeightRatio
            if (width > 0f && videoSize.height > 0) {
                _aspect.value = width / videoSize.height
                _quality.value = _quality.value.copy(activeHeight = videoSize.height)
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY && prepareStartedAtMs > 0L && decoderReadyAtMs == 0L) {
                decoderReadyAtMs = SystemClock.elapsedRealtime()
                TrackLog.d(
                    TAG,
                    "video: decoder ready in ${decoderReadyAtMs - prepareStartedAtMs}ms after prepare",
                    about = loadedId,
                )
            }
            if (playbackState == Player.STATE_READY && seekStartedAt > 0L) {
                val took = System.currentTimeMillis() - seekStartedAt
                seekLeadMs = ((seekLeadMs + took) / 2).coerceIn(0L, 1_500L)
                seekStartedAt = 0L
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            val id = loadedId ?: return
            if (tracks.isEmpty || tracks.isTypeSelected(C.TRACK_TYPE_VIDEO) || prepareStartedAtMs == 0L) return
            val uri = player?.currentMediaItem?.localConfiguration?.uri?.toString() ?: return
            TrackLog.w(TAG, "video: no supported video track selected at ${loadedCap}p", about = id)
            val failedStream = streams.remove(id)?.first
            if (!retryLowerQuality(id, failedStream, "no supported video track selected", uri)) {
                TrackLog.w(TAG, "video: no lower decodable quality remains", about = id)
                noPicture += id
                _failedVideoId.value = id
                unload()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val id = loadedId ?: return
            val uri = player?.currentMediaItem?.localConfiguration?.uri?.toString()
            val failedStream = streams.remove(id)?.first
            TrackLog.w(
                TAG,
                "video: playback failed at ${loadedCap}p (${error.errorCodeName}, cause=${error.cause?.javaClass?.simpleName ?: "unknown"})",
                about = id,
            )
            // googlevideo turned this client's URL away: the next client in
            // InnerTubeX's catalog gets a turn, as the audio's probe does.
            val profile = loadedProfile
            if (profile != null && profile != NEWPIPE_VIDEO_PROFILE && isRefusal(error)) {
                val skip = refused.getOrPut(id) { HashSet() }
                if (skip.add(profile) && skip.size <= MAX_REFUSED_CLIENTS) {
                    TrackLog.w(TAG, "video: $profile refused; asking the next client", about = id)
                    InnerTubeXResolver.onVideoRefused()
                    load(id)
                    return
                }
            }
            if (retryLowerQuality(id, failedStream, "playback error ${error.errorCodeName}", uri)) return
            noPicture += id
            _failedVideoId.value = id
            unload()
        }
    }

    /** The app's MediaController, whose position the picture follows. Main thread. */
    fun attach(controller: Player?) {
        if (this.controller === controller) return
        this.controller?.removeListener(controllerListener)
        this.controller = controller
        controller?.addListener(controllerListener)
        _playing.value = controller?.isPlaying == true
        refresh()
    }

    /**
     * Puts the picture on [view] until the returned release is called, unless
     * a surface of higher [priority] holds it — the full player's outranks the
     * mini player's, whichever was mounted last. Main thread.
     */
    internal fun claim(view: TextureView, priority: Int, videoId: String): () -> Unit {
        releaseJob?.cancel()
        prewarmReleaseJob?.cancel()
        prewarmReleaseJob = null
        surfaces.removeAll { it.view === view }
        surfaces += Surface(view, priority, videoId)
        TrackLog.d(TAG, "video: surface claimed (priority=$priority)", about = videoId)
        val app = view.context.applicationContext
        if (prefs == null) {
            prefs = app.getSharedPreferences("music_video", Context.MODE_PRIVATE).also { stored ->
                val held = stored.getInt(KEY_QUALITY, 0).takeIf { it > 0 }
                _quality.value = _quality.value.copy(held = held)
            }
        }
        val exo = ensurePlayer(app)
        if (top() === view) {
            _frameOn.value = null
            exo.setVideoTextureView(view)
            repaint()
        }
        refresh()
        return release@{
            val wasTop = top() === view
            surfaces.removeAll { it.view === view }
            if (!wasTop) return@release
            if (_frameOn.value === view) _frameOn.value = null
            val next = top()
            if (next != null) {
                exo.setVideoTextureView(next)
                repaint()
            } else {
                exo.clearVideoTextureView(view)
                releaseJob = scope.launch {
                    delay(RELEASE_GRACE_MS)
                    if (surfaces.isEmpty()) unload()
                }
            }
        }
    }

    private fun ensurePlayer(context: Context): ExoPlayer = player ?: ExoPlayer.Builder(
        context,
        DefaultRenderersFactory(context).setEnableDecoderFallback(true),
    )
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(2_000, 12_000, 300, 750)
                .build(),
        )
        .build()
        .apply {
            volume = 0f
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                .build()
            addListener(playerListener)
        }
        .also { player = it }

    /** A paused decoder handed a new surface draws nothing until asked to. */
    private fun repaint() {
        val exo = player ?: return
        if (!exo.playWhenReady && exo.playbackState != Player.STATE_IDLE) {
            exo.seekTo(exo.currentPosition)
        }
    }

    private fun refresh() {
        // The visible Compose surface already passed the music-video preference
        // gate and owns the exact video ID. Do not reconstruct that identity a
        // second time from MediaController metadata: that projection can omit
        // the video-origin flag while the correct video surface is on screen.
        val videoId = topSurface()?.videoId
        if (videoId == null) {
            // Keep a short-lived, foreground prewarm alive until the screen
            // mounts its TextureView. Audio Only always tears it down.
            if (AppSettings.preferMusicOnly.value || prewarmReleaseJob?.isActive != true) {
                unload()
            }
            return
        }
        if (videoId in noPicture) {
            _failedVideoId.value = videoId
            unload()
            return
        }
        if (videoId == loadedId) {
            if (_shownVideoId.value != videoId && firstFrameWatchdog?.isActive != true) {
                startFirstFrameWatchdog(videoId)
            }
            startSync()
            return
        }
        load(videoId)
    }

    /**
     * Holds the picture at [height] from now on, or lets it choose with null —
     * the web player's quality box. The playing video reloads at once, at the
     * moment the audio is at.
     */
    fun setQuality(height: Int?) {
        prefs?.edit()?.apply {
            if (height == null) remove(KEY_QUALITY) else putInt(KEY_QUALITY, height)
        }?.apply()
        _quality.value = _quality.value.copy(held = height)
        val id = topSurface()?.videoId ?: loadedId ?: return
        noPicture.remove(id)
        _failedVideoId.value = null
        streams.remove(id)
        fallbackCaps.remove(id)
        fallbackAttemptedUris.clear()
        load(id)
    }

    /** The height asked for: the held one, else what Auto opens at for this connection. */
    private fun capFor(videoId: String): Int {
        val metered = AppSettings.meteredConnection.value == true
        val auto = if (metered) METERED_HEIGHT else AUTO_HEIGHT
        val requested = _quality.value.held ?: auto
        return minOf(requested, fallbackCaps[videoId] ?: requested)
    }

    /**
     * Retries a failed video stream at the next lower ceiling. The audio player
     * remains untouched; only the silent picture player is resolved again.
     */
    private fun retryLowerQuality(
        videoId: String,
        failedStream: InnerTubeXResolver.VideoStream?,
        reason: String,
        failedUri: String?,
    ): Boolean {
        val attemptKey = failedUri ?: "$videoId@$loadedCap"
        if (attemptKey in fallbackAttemptedUris) return false

        val currentHeight = failedStream?.height?.takeIf { it > 0 } ?: loadedCap
        val nextHeight = nextMusicVideoFallbackHeight(currentHeight) ?: return false

        fallbackAttemptedUris += attemptKey
        while (fallbackAttemptedUris.size > MAX_FALLBACK_ATTEMPTS) {
            fallbackAttemptedUris.remove(fallbackAttemptedUris.first())
        }
        val nextCap = minOf(fallbackCaps[videoId] ?: nextHeight, nextHeight)
        fallbackCaps[videoId] = nextCap
        while (fallbackCaps.size > MAX_PREFETCHED_STREAMS) {
            fallbackCaps.remove(fallbackCaps.keys.first())
        }
        TrackLog.w(
            TAG,
            "video: retrying at ${nextCap}p after $reason (previous ${currentHeight}p)",
            about = videoId,
        )
        load(videoId)
        return true
    }

    /** A refusal from googlevideo itself, as opposed to a decoder or network failure. */
    private fun isRefusal(error: PlaybackException): Boolean =
        generateSequence<Throwable>(error) { it.cause }
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
            .any { it.responseCode in REFUSAL_CODES }

    /**
     * [videoId]'s picture, asked plainly and then — when that found nothing —
     * as age-restricted, which InnerTubeX needs told: see
     * [InnerTubeXResolver.extractVideo]. A video that needed it is asked that
     * way from the start next time.
     */
    private suspend fun resolve(videoId: String, cap: Int): InnerTubeXResolver.VideoStream? {
        TrackLog.d(
            TAG,
            "video: resolving stream (cap=${cap}p, ageRestricted=${videoId in ageGated})",
            about = videoId,
        )
        val skip = refused[videoId].orEmpty().toSet()
        var shouldTryNewPipeEarly = false
        var newPipeAttempted = false

        suspend fun tryInnerTubeX(ageRestricted: Boolean): InnerTubeXResolver.VideoStream? {
            var completed = false
            val result = try {
                withTimeoutOrNull(ITX_VIDEO_ATTEMPT_TIMEOUT_MS) {
                    withContext(Dispatchers.IO) {
                        InnerTubeXResolver.extractVideo(
                            videoId,
                            cap,
                            skip,
                            ageRestricted = ageRestricted,
                        )
                    }.also { completed = true }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                shouldTryNewPipeEarly = true
                TrackLog.w(
                    TAG,
                    "video: InnerTubeX ${if (ageRestricted) "age-restricted" else "plain"} attempt failed: ${e.message}",
                    about = videoId,
                )
                null
            }
            if (!completed) {
                shouldTryNewPipeEarly = true
                TrackLog.w(
                    TAG,
                    "video: InnerTubeX ${if (ageRestricted) "age-restricted" else "plain"} attempt timed out after ${ITX_VIDEO_ATTEMPT_TIMEOUT_MS}ms",
                    about = videoId,
                )
            }
            return result
        }

        suspend fun tryNewPipe(): InnerTubeXResolver.VideoStream? {
            if (newPipeAttempted) return null
            newPipeAttempted = true
            TrackLog.w(TAG, "video: trying NewPipe progressive fallback", about = videoId)
            var completed = false
            val newPipe = withTimeoutOrNull(NEWPIPE_VIDEO_ATTEMPT_TIMEOUT_MS) {
                withContext(Dispatchers.IO) { StreamResolver.resolveVideo(videoId, cap) }
                    .also { completed = true }
            }
            if (newPipe == null) {
                val reason = if (completed) "found no progressive video format" else "timed out"
                TrackLog.w(
                    TAG,
                    "video: NewPipe fallback $reason (limit ${NEWPIPE_VIDEO_ATTEMPT_TIMEOUT_MS}ms)",
                    about = videoId,
                )
                return null
            }
            TrackLog.d(
                TAG,
                "video: using NewPipe fallback (${newPipe.height}p ${newPipe.codec}, " +
                    "${if (newPipe.hasEmbeddedAudio) "muxed" else "video-only"})",
                about = videoId,
            )
            return InnerTubeXResolver.VideoStream(
                videoId = videoId,
                url = newPipe.url,
                width = newPipe.width,
                height = newPipe.height,
                mimeType = newPipe.mimeType,
                headers = emptyMap(),
                heights = newPipe.availableHeights,
                profileId = NEWPIPE_VIDEO_PROFILE,
            )
        }

        if (videoId !in ageGated) {
            val plain = tryInnerTubeX(ageRestricted = false)
            if (plain != null) return plain

            // A timed-out/failed plain request is a good signal to use the
            // proven watch-page extractor now, rather than spending another
            // ten seconds on an age-restricted client that often also stalls.
            // A completed null stays cheap here: catalogue tracks may only have
            // cover art, so keep the age-gate check before using the fallback.
            if (shouldTryNewPipeEarly) {
                tryNewPipe()?.let { return it }
            }
            TrackLog.d(TAG, "video: plain InnerTubeX attempt returned no stream; retrying age-restricted", about = videoId)
        }

        val restricted = tryInnerTubeX(ageRestricted = true)
        if (restricted != null) {
            ageGated += videoId
            return restricted
        }

        // Even a clean null can mean YouTube no longer exposes a separate
        // video-only URL. Make one final NewPipe attempt; it can use a muxed
        // progressive MP4 because the silent player's audio track is disabled.
        return tryNewPipe()

    }

    /**
     * A short speculative lookup for the start of playback. It deliberately
     * avoids NewPipe: that extractor shares a process-wide lock with the audio
     * fallback, so a background video prefetch must never hold the audio path.
     * The visible resolver still runs the complete fallback ladder if this
     * bounded attempt does not find a URL.
     */
    private suspend fun resolveForPrefetch(
        videoId: String,
        cap: Int,
    ): InnerTubeXResolver.VideoStream? {
        val ageRestricted = videoId in ageGated
        val skip = refused[videoId].orEmpty().toSet()
        return try {
            withTimeoutOrNull(PREFETCH_RESOLVE_TIMEOUT_MS) {
                withContext(Dispatchers.IO) {
                    InnerTubeXResolver.extractVideo(
                        videoId = videoId,
                        maxHeight = cap,
                        skipClients = skip,
                        ageRestricted = ageRestricted,
                    )
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            TrackLog.w(TAG, "video: quick prefetch lookup failed: ${error.message}", about = videoId)
            null
        }
    }

    /**
     * Prepare the existing silent video player before a visible TextureView is
     * mounted. It is only used for the currently selected video while the app
     * is foregrounded and no video surface is visible; queue look-ahead keeps
     * to URL resolution so it cannot steal the active decoder.
     */
    private fun preparePlayerBeforeSurface(
        context: Context,
        videoId: String,
        cap: Int,
        stream: InnerTubeXResolver.VideoStream,
        requestedAtMs: Long,
    ) {
        val foreground = ProcessLifecycleOwner.get().lifecycle.currentState
            .isAtLeast(Lifecycle.State.STARTED)
        // Match the Activity's low-memory visual policy: when video is
        // disabled for this device, don't allocate or prepare a decoder off-screen.
        val deviceAllowsVideo = !DevicePerformanceProfile.detect(context.applicationContext).disableDecorativeVideo
        if (!shouldPrewarmVideoPlayer(
                isVideo = true,
                preferMusicOnly = AppSettings.preferMusicOnly.value,
                appForeground = foreground,
                hasVisibleSurface = surfaces.isNotEmpty(),
                deviceAllowsVideo = deviceAllowsVideo,
            )
        ) return

        val exo = player
        val currentUri = exo?.currentMediaItem?.localConfiguration?.uri?.toString()
        if (loadedId == videoId && currentUri == stream.url && exo?.playbackState != Player.STATE_IDLE) {
            return
        }

        releaseJob?.cancel()
        releaseJob = null
        prewarmReleaseJob?.cancel()
        prewarmReleaseJob = null
        unload()

        val videoPlayer = ensurePlayer(context.applicationContext)
        val upstream = OkHttpDataSource.Factory(Http.client)
            .setDefaultRequestProperties(stream.headers)
        val source = ProgressiveMediaSource.Factory(
            ChunkedDataSource.Factory(upstream, CHUNK_BYTES),
        ).createMediaSource(MediaItem.fromUri(stream.url))

        loadedId = videoId
        loadedCap = cap
        loadedProfile = stream.profileId
        loadStartedAtMs = requestedAtMs
        streamReadyAtMs = SystemClock.elapsedRealtime()
        prepareStartedAtMs = SystemClock.elapsedRealtime()
        decoderReadyAtMs = 0L
        firstFrameLoggedFor = null
        _failedVideoId.value = null
        _quality.value = _quality.value.copy(
            heights = stream.heights,
            activeHeight = stream.height,
        )

        // Preparing while paused lets Media3 read the opening samples without
        // starting a second audible stream or rendering into an invisible view.
        val startPosition = controller?.currentPosition?.coerceAtLeast(0L) ?: 0L
        videoPlayer.playWhenReady = false
        videoPlayer.setMediaSource(source, startPosition)
        videoPlayer.prepare()
        // The visible surface may arrive after audio has advanced. Allow the
        // first sync tick to seek to the live audio position immediately.
        lastSeekAt = 0L
        seekStartedAt = 0L
        TrackLog.d(
            TAG,
            "video: player prewarm started (${stream.height}p, 12s buffer cap)",
            about = videoId,
        )

        prewarmReleaseJob = scope.launch {
            delay(PREFETCH_PLAYER_TTL_MS)
            if (surfaces.isEmpty() && loadedId == videoId &&
                player === videoPlayer && !videoPlayer.isPlaying
            ) {
                TrackLog.d(TAG, "video: unused prewarm released", about = videoId)
                unload()
            }
        }
    }

    /**
     * Resolve the picture while the audio version is being prepared. The
     * muted video player still starts only after the controller commits the
     * new track, so this cannot interrupt the currently audible version.
     */
    fun prefetch(
        song: Song,
        context: Context? = null,
        preparePlayer: Boolean = false,
    ) {
        if (!song.isVideo || song.videoId.isBlank() || AppSettings.preferMusicOnly.value) return
        scope.launch {
            val videoId = song.videoId
            if (videoId in noPicture) return@launch
            // A visible load owns the single decoder already.
            if (loadedId == videoId && loadJob?.isActive == true) {
                TrackLog.d(TAG, "video: prefetch skipped (visible load already active)", about = videoId)
                return@launch
            }

            val cap = capFor(videoId)
            val cached = cachedStream(videoId, cap)
            if (cached != null) {
                prefetchedStreams.remove(videoId)
                if (preparePlayer && context != null) {
                    preparePlayerBeforeSurface(context, videoId, cap, cached, SystemClock.elapsedRealtime())
                }
                TrackLog.d(TAG, "video: prefetch skipped (stream cache hit)", about = videoId)
                return@launch
            }

            val existing = prefetchedStreams[videoId]
            val now = SystemClock.elapsedRealtime()
            if (
                existing != null &&
                existing.cap == cap &&
                now - existing.startedAtMs <= PREFETCH_TTL_MS
            ) {
                TrackLog.d(
                    TAG,
                    "video: prefetch reused (${if (existing.task.isActive) "in flight" else "ready"})",
                    about = videoId,
                )
                // A current-track signal may arrive after queue look-ahead has
                // already started this task. Reuse its result and warm the one
                // shared player rather than starting another extraction.
                if (preparePlayer && context != null) {
                    existing.task.await().getOrNull()?.let { stream ->
                        preparePlayerBeforeSurface(context, videoId, cap, stream, existing.startedAtMs)
                    }
                }
                return@launch
            }

            if (existing != null) {
                prefetchedStreams.remove(videoId)
                existing.task.cancel()
            }

            val startedAt = SystemClock.elapsedRealtime()
            val task = scope.async {
                try {
                    // Keep speculative work short and independent of NewPipe's
                    // shared extractionGate. The normal visible resolver retains
                    // every fallback when this fast attempt misses.
                    val stream = resolveForPrefetch(videoId, cap)
                    if (stream == null || stream.aspect < MIN_VIDEO_ASPECT) {
                        val took = SystemClock.elapsedRealtime() - startedAt
                        TrackLog.d(TAG, "video: quick prefetch found no usable stream in ${took}ms", about = videoId)
                        Result.failure(IllegalStateException("Quick video prefetch found no usable stream"))
                    } else {
                        rememberStream(videoId, cap, stream)
                        if (preparePlayer && context != null) {
                            preparePlayerBeforeSurface(context, videoId, cap, stream, startedAt)
                        }
                        val took = SystemClock.elapsedRealtime() - startedAt
                        TrackLog.d(TAG, "video: prefetch resolved ${stream.height}p in ${took}ms", about = videoId)
                        Result.success(stream)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val took = SystemClock.elapsedRealtime() - startedAt
                    TrackLog.w(TAG, "video: prefetch failed in ${took}ms: ${e.message}", about = videoId)
                    Result.failure(e)
                }
            }

            prefetchedStreams[videoId] = PrefetchedStream(cap, startedAt, task)
            while (prefetchedStreams.size > MAX_PREFETCHED_STREAMS) {
                val oldest = prefetchedStreams.entries.firstOrNull { it.key != videoId } ?: break
                prefetchedStreams.remove(oldest.key)?.task?.cancel()
            }
            TrackLog.d(TAG, "video: prefetch started (${cap}p, quick resolver)", about = videoId)
        }
    }

    private fun load(videoId: String) {
        unload()
        loadedId = videoId
        _failedVideoId.value = null
        val cap = capFor(videoId)
        TrackLog.d(TAG, "video: load started (cap=${cap}p)", about = videoId)
        loadedCap = cap
        loadStartedAtMs = SystemClock.elapsedRealtime()
        streamReadyAtMs = 0L
        prepareStartedAtMs = 0L
        decoderReadyAtMs = 0L
        firstFrameLoggedFor = null
        loadJob = scope.launch {
            var streamSource = "resolver"
            val stream = try {
                withTimeout(VIDEO_RESOLVE_TIMEOUT_MS) {
                val cached = cachedStream(videoId, cap)
                if (cached != null) {
                    streamSource = "cache"
                    prefetchedStreams.remove(videoId)
                    cached
                } else {
                    val pending = prefetchedStreams[videoId]
                    val usablePending = pending?.takeIf {
                        it.cap == cap &&
                            SystemClock.elapsedRealtime() - it.startedAtMs <= PREFETCH_TTL_MS
                    }
                    if (pending != null && usablePending == null) {
                        prefetchedStreams.remove(videoId)
                        pending.task.cancel()
                    }

                    if (usablePending != null) {
                        streamSource = "prefetch"
                        try {
                            awaitPrefetchOrResolve(
                                awaitPrefetch = { usablePending.task.await().getOrThrow() },
                                resolveAgain = {
                                    // A slow speculative lookup has had its
                                    // short window; cancel it before the full
                                    // visible-path resolver takes over.
                                    usablePending.task.cancel()
                                    streamSource = "resolver-after-prefetch-failure"
                                    resolve(videoId, cap)?.also { rememberStream(videoId, cap, it) }
                                },
                            )
                        } finally {
                            if (prefetchedStreams[videoId] === usablePending) {
                                prefetchedStreams.remove(videoId)
                            }
                        }
                    } else {
                        streamSource = "resolver"
                        resolve(videoId, cap)?.also { rememberStream(videoId, cap, it) }
                    }
                }
                }
            } catch (e: TimeoutCancellationException) {
                TrackLog.w(TAG, "video: stream resolution timed out after ${VIDEO_RESOLVE_TIMEOUT_MS}ms", about = videoId)
                if (loadedId != videoId) return@launch
                _failedVideoId.value = videoId
                loadedId = null
                return@launch
            } catch (e: CancellationException) {
                throw e
            } catch (e: StreamResolveException) {
                TrackLog.w(TAG, "video: no picture (${e.reason}): ${e.message}", about = videoId)
                if (loadedId != videoId) return@launch
                _failedVideoId.value = videoId
                loadedId = null
                // Settled until something changes it: the age gate by a sign-in
                // (which clears [noPicture]), the rest not at all. A network
                // failure is asked again on the next surface or track change.
                if (e.reason != StreamResolveException.Reason.NETWORK) noPicture += videoId
                return@launch
            } catch (e: Exception) {
                // Not remembered as pictureless: the next surface or track
                // change asks again.
                TrackLog.w(TAG, "video: couldn't resolve the picture: ${e.message}", about = videoId)
                if (loadedId == videoId) {
                    _failedVideoId.value = videoId
                    loadedId = null
                }
                return@launch
            }
            if (loadedId != videoId) return@launch
            streamReadyAtMs = SystemClock.elapsedRealtime()
            TrackLog.d(
                TAG,
                "video: stream ready via ${streamSource} in ${streamReadyAtMs - loadStartedAtMs}ms",
                about = videoId,
            )
            // A catalogue track's "video" is its cover held still; nothing to show.
            if (stream == null || stream.aspect < MIN_VIDEO_ASPECT) {
                noPicture += videoId
                _failedVideoId.value = videoId
                loadedId = null
                TrackLog.w(TAG, "video: resolver returned no playable picture", about = videoId)
                return@launch
            }
            val exo = player ?: return@launch
            val upstream = OkHttpDataSource.Factory(Http.client)
                .setDefaultRequestProperties(stream.headers)
            val source = ProgressiveMediaSource.Factory(ChunkedDataSource.Factory(upstream, CHUNK_BYTES))
                .createMediaSource(MediaItem.fromUri(stream.url))
            if (stream.aspect > 0f) _aspect.value = stream.aspect
            _quality.value = _quality.value.copy(heights = stream.heights, activeHeight = stream.height)
            loadedProfile = stream.profileId
            val start = controller?.currentPosition?.coerceAtLeast(0L) ?: 0L
            prepareStartedAtMs = SystemClock.elapsedRealtime()
            exo.setMediaSource(source, start + seekLeadMs)
            // A fallback can run while the stream is still being warmed
            // before a TextureView exists. Never let that hidden retry play.
            exo.playWhenReady = surfaces.isNotEmpty() && controller?.isPlaying == true
            exo.prepare()
            TrackLog.d(TAG, "video: prepare started (${stream.height}p, ${stream.mimeType})", about = videoId)
            startFirstFrameWatchdog(videoId)
            lastSeekAt = System.currentTimeMillis()
            seekStartedAt = lastSeekAt
            startSync()
        }
    }

    private fun cachedStream(videoId: String, cap: Int): InnerTubeXResolver.VideoStream? {
        val (stream, askedFor, at) = streams[videoId] ?: return null
        if (askedFor != cap || System.currentTimeMillis() - at > STREAM_TTL_MS) {
            streams.remove(videoId)
            return null
        }
        return stream
    }

    private fun rememberStream(videoId: String, cap: Int, stream: InnerTubeXResolver.VideoStream) {
        streams[videoId] = Triple(stream, cap, System.currentTimeMillis())
        while (streams.size > MAX_PREFETCHED_STREAMS) {
            streams.remove(streams.keys.first())
        }
    }

    private fun unload() {
        releaseJob?.cancel()
        releaseJob = null
        prewarmReleaseJob?.cancel()
        prewarmReleaseJob = null
        firstFrameWatchdog?.cancel()
        firstFrameWatchdog = null
        loadJob?.cancel()
        loadJob = null
        syncJob?.cancel()
        syncJob = null
        loadedId = null
        loadedProfile = null
        loadStartedAtMs = 0L
        streamReadyAtMs = 0L
        prepareStartedAtMs = 0L
        decoderReadyAtMs = 0L
        firstFrameLoggedFor = null
        _shownVideoId.value = null
        _frameOn.value = null
        _quality.value = _quality.value.copy(heights = emptyList(), activeHeight = null)
        player?.let {
            it.stop()
            it.clearMediaItems()
        }
        while (streams.size > 8) streams.remove(streams.keys.first())
    }

    private fun startFirstFrameWatchdog(videoId: String) {
        firstFrameWatchdog?.cancel()
        firstFrameWatchdog = scope.launch {
            delay(FIRST_FRAME_TIMEOUT_MS)
            if (loadedId != videoId || _shownVideoId.value == videoId) return@launch
            val exo = player ?: return@launch
            val state = exo.playbackState
            if (state != Player.STATE_BUFFERING && state != Player.STATE_READY && state != Player.STATE_IDLE) return@launch

            val uri = exo.currentMediaItem?.localConfiguration?.uri?.toString()
            val failedStream = streams.remove(videoId)?.first
            TrackLog.w(
                TAG,
                "video: first frame timed out after ${FIRST_FRAME_TIMEOUT_MS}ms (state=$state, cap=${loadedCap}p)",
                about = videoId,
            )
            if (retryLowerQuality(videoId, failedStream, "first frame timeout", uri)) return@launch

            noPicture += videoId
            _failedVideoId.value = videoId
            TrackLog.w(TAG, "video: no lower quality remains after first-frame timeout", about = videoId)
            unload()
        }
    }

    private fun startSync() {
        if (syncJob?.isActive == true) return
        syncJob = scope.launch {
            while (isActive) {
                sync()
                delay(SYNC_EVERY_MS)
            }
        }
    }

    /** Holds the picture to the audio: same play state, same rate, the same moment. */
    private fun sync() {
        // The prepared picture stays paused until a real visible surface claims it.
        if (surfaces.isEmpty()) return
        val audio = controller ?: return
        val exo = player ?: return
        if (loadedId == null || exo.playbackState == Player.STATE_IDLE || exo.playbackState == Player.STATE_ENDED) return
        val speed = audio.playbackParameters.speed
        val audioPos = audio.currentPosition
        val now = System.currentTimeMillis()
        if (!audio.isPlaying) {
            exo.playWhenReady = false
            setSpeed(exo, speed)
            // Paused: the exact frame, so a scrub shows where it lands.
            if (abs(exo.currentPosition - audioPos) > 40L && now - lastSeekAt > 120L) seek(exo, audioPos)
            return
        }
        exo.playWhenReady = true
        if (exo.playbackState == Player.STATE_BUFFERING) return
        val drift = exo.currentPosition - audioPos
        if (abs(drift) > SEEK_DRIFT_MS) {
            if (now - lastSeekAt > SEEK_COOLDOWN_MS) seek(exo, audioPos + seekLeadMs)
            return
        }
        // Catch up (or wait) over about a second, rather than jumping.
        val nudge = if (abs(drift) > IGNORE_DRIFT_MS) (-drift / 1000f).coerceIn(-0.1f, 0.1f) else 0f
        setSpeed(exo, speed * (1f + nudge))
    }

    private fun seek(exo: ExoPlayer, positionMs: Long) {
        lastSeekAt = System.currentTimeMillis()
        seekStartedAt = lastSeekAt
        exo.seekTo(positionMs.coerceAtLeast(0L))
    }

    private fun setSpeed(exo: ExoPlayer, speed: Float) {
        if (abs(exo.playbackParameters.speed - speed) > 0.005f) {
            exo.playbackParameters = PlaybackParameters(speed)
        }
    }

    /** Narrower than this is a cover held still, not a picture worth showing. */
    private const val MIN_VIDEO_ASPECT = 1.2f

    /** Where Auto opens, as on the web player: the top of YouTube's H.264 ladder. */
    private const val AUTO_HEIGHT = 1080
    private const val METERED_HEIGHT = 480
    private const val KEY_QUALITY = "quality"

    /** The same as the audio's: googlevideo's ways of refusing a URL. */
    private val REFUSAL_CODES = setOf(403, 404, 410)

    /** How many refused clients a picture is worth before it's given up — the audio's three. */
    private const val MAX_REFUSED_CLIENTS = 3
    private const val MAX_FALLBACK_ATTEMPTS = 16
    private const val ITX_VIDEO_ATTEMPT_TIMEOUT_MS = 10_000L
    private const val NEWPIPE_VIDEO_ATTEMPT_TIMEOUT_MS = 22_000L
    private const val VIDEO_RESOLVE_TIMEOUT_MS = 45_000L
    private const val FIRST_FRAME_TIMEOUT_MS = 20_000L
    private const val NEWPIPE_VIDEO_PROFILE = "NEWPIPE_VIDEO"

}

/**
 * Where the playing music video shows: [videoId]'s picture, fitted into or
 * cropped to these bounds. Shows nothing until a frame of that video has
 * landed here, so a caller keeps its still artwork underneath and the picture
 * fades in over it. Holds the picture only while the app is on screen.
 */
@Composable
internal fun AndroidMusicVideo(
    videoId: String,
    fit: Boolean,
    onRenderedChanged: (Boolean) -> Unit,
    modifier: Modifier,
    /** Which surface wins when two are mounted: the full player's, over the mini player's. */
    priority: Int = 1,
) {
    val disableDecorativeVideo = com.music.bitchord.ui.performance.LocalDevicePerformanceProfile.current
        .disableDecorativeVideo
    if (disableDecorativeVideo) {
        val report by rememberUpdatedState(onRenderedChanged)
        LaunchedEffect(videoId) { report(false) }
    } else {
        AndroidMusicVideoContent(videoId, fit, onRenderedChanged, modifier, priority)
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun AndroidMusicVideoContent(
    videoId: String,
    fit: Boolean,
    onRenderedChanged: (Boolean) -> Unit,
    modifier: Modifier,
    priority: Int,
) {
    val foreground = rememberIsForeground()
    var view by remember { mutableStateOf<TextureView?>(null) }
    DisposableEffect(view, foreground, priority, videoId) {
        val target = view
        val release = if (target != null && foreground) MusicVideoEngine.claim(target, priority, videoId) else null
        onDispose { release?.invoke() }
    }

    val shown by MusicVideoEngine.shownVideoId.collectAsStateWithLifecycle()
    val frameOn by MusicVideoEngine.frameOn.collectAsStateWithLifecycle()
    val aspect by MusicVideoEngine.aspect.collectAsStateWithLifecycle()
    val rendered = view != null && frameOn === view && shown == videoId
    val playing by MusicVideoEngine.playing.collectAsStateWithLifecycle()

    // A video being watched keeps the screen awake, as any video player does —
    // only while it plays, and only on the surface its frames are reaching.
    val awake = rendered && playing
    LaunchedEffect(view, awake) { view?.keepScreenOn = awake }

    val report by rememberUpdatedState(onRenderedChanged)
    LaunchedEffect(rendered) { report(rendered) }
    DisposableEffect(Unit) { onDispose { report(false) } }

    val alpha by animateFloatAsState(
        targetValue = if (rendered) 1f else 0f,
        animationSpec = tween(durationMillis = 320),
        label = "musicVideoAlpha",
    )

    Box(modifier.clipToBounds(), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { context ->
                TextureView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    // Blend rather than punch a hole: the still art stays
                    // visible underneath for the length of the fade.
                    isOpaque = false
                    this.alpha = 0f
                    view = this
                }
            },
            update = { it.alpha = alpha },
            onRelease = { if (view === it) view = null },
            // The picture at its own shape: letterboxed into the bounds, or
            // overflowing them and cropped by the clip above.
            modifier = Modifier.layout { measurable, constraints ->
                val width = constraints.maxWidth
                val height = if (constraints.hasBoundedHeight) {
                    constraints.maxHeight
                } else {
                    (width / aspect).roundToInt()
                }
                val boundsAspect = width.toFloat() / height.coerceAtLeast(1)
                val wider = boundsAspect > aspect
                val (w, h) = if (wider == fit) {
                    (height * aspect).roundToInt() to height
                } else {
                    width to (width / aspect).roundToInt()
                }
                val placeable = measurable.measure(Constraints.fixed(w.coerceAtLeast(1), h.coerceAtLeast(1)))
                layout(width, height) {
                    placeable.place((width - w) / 2, (height - h) / 2)
                }
            },
        )
    }
}
