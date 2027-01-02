package com.music.bitchord.data.innertube

import com.music.bitchord.data.MonotonicClock
import java.net.URLDecoder
import java.net.URI
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonArray
import io.ktor.http.isSuccess
import io.ktor.client.statement.bodyAsText
import com.metrolist.innertubex.pages.syncedLyricsForVideo
import com.metrolist.innertubex.pages.lyricsForVideo
import com.metrolist.innertubex.models.YouTubeClient
import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.InnerTubeLogLevel
import com.metrolist.innertubex.InnerTubeLogger
import com.metrolist.innertubex.cipher.PlayerConfigRepository
import com.metrolist.innertubex.cipher.RemotePlayerConfigStore
import com.metrolist.innertubex.cipher.YouTubeCipherService
import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.innertubex.extraction.InnerTubeExtractor
import com.metrolist.innertubex.extraction.PlayableStream
import com.metrolist.innertubex.extraction.YouTubeStreams
import com.metrolist.innertubex.extraction.PoTokenResult
import com.metrolist.innertubex.extraction.TokenProvider
import com.metrolist.innertubex.extraction.TokenProviderCapabilities

import com.metrolist.innertubex.extraction.strategy.PoTokenProviderKind
import com.metrolist.innertubex.sabr.SabrChunk
import com.metrolist.innertubex.extraction.YtConfigParserImpl
import com.metrolist.innertubex.extraction.generateClientPlaybackNonce
import com.metrolist.innertubex.models.YouTubeLocale
import com.music.bitchord.data.Http
import com.music.bitchord.data.TrackLog
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** YouTube stream extraction through InnerTubeX's live-benchmarked client catalog and cipher tiers. */
object InnerTubeXResolver {

    private const val TAG = "BitChord"

    /** A stream InnerTubeX found, and the identity its media fetch has to wear. */
    class Extracted(
        val videoId: String,
        val url: String,
        val kbps: Int,
        val mimeType: String,
        val loudnessDb: Double?,
        val clientName: String,
        /** InnerTubeX's catalog id for the exact client variant; what exclusions key on. */
        val profileId: String,
        val headers: Map<String, String>,
        val isSabr: Boolean = false,
    )

    /**
     * Where the remote player config is remembered between runs — the phone's
     * SharedPreferences, a properties file on the desktop.
     */
    interface ConfigStore {
        fun getString(key: String): String?
        fun getLong(key: String): Long?
        fun putString(key: String, value: String)
        fun putLong(key: String, value: Long)
    }

    /** Whether InnerTubeX's DEBUG lines reach the track log — the phone's debug builds. */
    @Volatile
    var debugLogging: Boolean = false

    private var prefs: ConfigStore? = null
    private var poTokens: TokenProvider? = null
    private var playerDir: File? = null
    private var warmup: Job? = null

    /**
     * @param filesDir where the preprocessed EJS players are kept.
     * @param poTokenProvider the platform's BotGuard minter — the phone's
     *   WebView one. Null where there is none, which leaves the clients that
     *   need a PoToken out of the catalog.
     */
    fun init(filesDir: File, store: ConfigStore, poTokenProvider: TokenProvider?) {
        prefs = store
        poTokens = poTokenProvider
        playerDir = File(filesDir, "innertubex_players").apply { mkdirs() }
        scope.launch {
            cipherService.setPreprocessedPlayerCache(::readPlayer, ::writePlayer)
            warm(WARM_DELAY_MS)
        }
    }

    /**
     * Pays the cold costs before a track needs them: the player config, the EJS
     * solver (8.7s in QuickJS when zemer-cipher lacks the player's hash), and the
     * BotGuard WebView behind WEB_REMIX's PoToken. Measured cold, those put an
     * age-restricted track 15-20s from first audio when paid on the play path.
     */
    private fun warm(delayMs: Long) {
        warmup?.cancel()
        warmup = scope.launch {
            delay(delayMs)
            val start = MonotonicClock.nowMs()
            runCatching {
                Innertube.syncInnerTubeXSession(innerTube)
                // Start the official isolated BotGuard process before a protected track needs it.
                tokenProvider.prewarm(Innertube.cookie)
                // Keep MusikKu's existing full warm-up: cipher/player configs and an eligible PO token.
                // InnerTubeX v0.15 also schedules its lightweight direct-client prewarm in parallel.
                extractor.prewarm()
            }.onFailure { if (it is CancellationException) throw it }
                .onFailure { TrackLog.w(TAG, "InnerTubeX warm-up failed: ${it.message}") }
                .onSuccess { TrackLog.d(TAG, "InnerTubeX warmed in ${MonotonicClock.nowMs() - start}ms") }
        }
    }

    /**
     * EJS preprocessed players, kept across processes. Solving a player from
     * scratch is the 8.7s step; a preprocessed one is reused per player version,
     * so only the first launch after YouTube rotates its player pays it.
     */
    private fun readPlayer(key: String): String? =
        playerDir?.let { File(it, key) }?.takeIf { it.isFile }?.readText()

    private fun writePlayer(key: String, value: String?) {
        val dir = playerDir ?: return
        val file = File(dir, key)
        if (value == null) {
            file.delete()
            return
        }
        val tmp = File(dir, "$key.tmp")
        tmp.writeText(value)
        tmp.renameTo(file)
        // Players rotate every few days; only the newest are worth their megabytes.
        dir.listFiles()?.filter { !it.name.endsWith(".tmp") }?.sortedByDescending { it.lastModified() }
            ?.drop(KEPT_PLAYERS)?.forEach { it.delete() }
    }

    /** The installed PoToken provider, or one that can mint nothing when there is not one. */
    private val tokenProvider = object : TokenProvider {
        override val capabilities: TokenProviderCapabilities
            get() = poTokens?.capabilities ?: TokenProviderCapabilities(providers = emptySet(), usesWebView = false)

        override fun peekCachedPoToken(
            videoId: String,
            visitorData: String,
            cookie: String?,
        ): PoTokenResult? = poTokens?.peekCachedPoToken(videoId, visitorData, cookie)

        override fun supportsPoTokenKinds(kinds: Set<PoTokenProviderKind>): Boolean =
            poTokens?.supportsPoTokenKinds(kinds) == true

        override suspend fun getPoToken(
            videoId: String,
            visitorData: String,
            cookie: String?,
        ): PoTokenResult? = poTokens?.getPoToken(videoId, visitorData, cookie)

        override suspend fun getPoToken(
            videoId: String,
            visitorData: String,
            cookie: String?,
            acceptedKinds: Set<PoTokenProviderKind>,
        ): PoTokenResult? = poTokens?.getPoToken(videoId, visitorData, cookie, acceptedKinds)

        override suspend fun prewarm(cookie: String?) {
            poTokens?.prewarm(cookie)
        }

        override suspend fun invalidateAttestation() {
            poTokens?.invalidateAttestation()
        }

        override suspend fun close() {
            poTokens?.close()
        }
    }

    private val http = HttpClient(OkHttp) {
        engine { preconfigured = Http.client }
        install(ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true })
        }
        install(HttpTimeout) {
            requestTimeoutMillis = 30_000
            connectTimeoutMillis = 15_000
            socketTimeoutMillis = 20_000
        }
        expectSuccess = false
    }

    private val logger = InnerTubeLogger { event ->
        if (event.level == InnerTubeLogLevel.DEBUG && !debugLogging) return@InnerTubeLogger
        val details = if (event.details.isEmpty()) "" else event.details.entries.joinToString(prefix = " [", postfix = "]") { "${it.key}=${it.value}" }
        val line = "ITX ${event.tag}: ${event.message}$details"
        if (event.level == InnerTubeLogLevel.INFO || event.level == InnerTubeLogLevel.DEBUG) TrackLog.d(TAG, line) else TrackLog.w(TAG, line)
    }

    private val repository = object : PlayerConfigRepository {
        override val enabled: Boolean get() = prefs != null
        override val sourceUrl: String = PLAYER_CONFIG_URL
        override val defaultSourceUrl: String = PLAYER_CONFIG_URL
        override var cachedJson: String
            get() = prefs?.getString("json").orEmpty()
            set(value) { prefs?.putString("json", value) }
        override var cachedAtMs: Long
            get() = prefs?.getLong("cached_at_ms") ?: 0L
            set(value) { prefs?.putLong("cached_at_ms", value) }
        override var cachedSourceUrl: String
            get() = prefs?.getString("source_url").orEmpty()
            set(value) { prefs?.putString("source_url", value) }
        override var cachedEtag: String
            get() = prefs?.getString("etag").orEmpty()
            set(value) { prefs?.putString("etag", value) }
    }

    private val innerTube = InnerTube(http, logger = logger)

    /**
     * Search has a different region policy from browse: most locales omit gl so
     * YouTube can rank results against the listener's actual network region.
     * Keep that context on its own client so a debounced search cannot race a
     * playback, lyrics or repository request that needs the normal locale.
     */
    private val searchInnerTube = InnerTube(http, logger = logger)

    /**
     * The shared InnerTubeX API client used by browse, account operations and
     * stream extraction. Session state is refreshed before each operation.
     */
    internal suspend fun apiClient(): InnerTube {
        Innertube.syncInnerTubeXSession(innerTube)
        return innerTube
    }

    /** Dedicated client for search and typeahead's network-derived region. */
    internal suspend fun searchApiClient(): InnerTube {
        Innertube.syncInnerTubeXSession(searchInnerTube)
        searchInnerTube.locale = YouTubeLocale(
            gl = Innertube.searchRegion.orEmpty(),
            hl = Innertube.currentLanguage,
        )
        return searchInnerTube
    }
    private val remoteStore = RemotePlayerConfigStore(http, repository, logger)
    private val cipherService = YouTubeCipherService(http, remoteStore, logger)
    private val extractor = InnerTubeExtractor(
        configParser = YtConfigParserImpl(
            http,
            innerTube,
            remoteStore,
            logger,
            cipherService = cipherService,
        ),
        cipherService = cipherService,
        innerTube = innerTube,
        tokenProvider = tokenProvider,
        logger = logger,
    )

    // Used only to wrap an already extracted SABR response. The normal resolver above
    // remains the single source of truth for client choice, cipher refresh and exclusions.
    private val streamApi by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        YouTubeStreams(innerTube, tokenProvider, logger, repository)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** What each minted URL was, so its fetch can be dressed and its refusal attributed. */
    private val minted = ConcurrentHashMap<String, Extracted>()

    /** Clients refused a track mid-playback, by videoId, and until when. */
    private val excluded = ConcurrentHashMap<String, ConcurrentHashMap<String, Long>>()

    private data class SabrSession(
        val playable: PlayableStream.Sabr,
        val contentLengthBytes: Long?,
    )

    private val nextSabrSessionId = AtomicLong(0L)

    /**
     * Active SABR bootstraps indexed by both video and session identity.
     *
     * A track can be resolved more than once while its previous response is still
     * being read or may be reopened by Media3 for a seek. Keying only by videoId
     * silently replaced that older bootstrap and made the still-valid URI unusable.
     * Access-order eviction mirrors StreamResolver's recent URL cache.
     */
    private val sabrSessions = SabrSessionStore<SabrSession>(MAX_SABR_SESSIONS)

    /** A bad SABR session is cooled down per track, then direct extraction gets another chance. */
    private val sabrDisabledUntil = ConcurrentHashMap<String, Long>()

    /**
     * InnerTubeX picks one format per ask and has no bitrate ceiling of its own:
     * [maxKbps] only chooses between its smallest and best rungs, and
     * [requireM4a] asks for its best AAC-in-MP4.
     *
     * [uploaded] says [videoId] is one of the signed-in user's own uploads. That
     * changes which clients InnerTubeX will use — authenticated ones only, login
     * cookies first, no embedded fallback — see [UploadedTracks].
     *
     * @return a stream for [videoId], or null when every client InnerTubeX would
     *   try is refused or [skipClients] has ruled it out.
     * @throws com.metrolist.innertubex.extraction.StreamResolveException with a
     *   reason when InnerTubeX exhausted its catalog.
     */
    suspend fun extract(
        videoId: String,
        maxKbps: Int,
        skipClients: Set<String> = emptySet(),
        requireM4a: Boolean = false,
        uploaded: Boolean = false,
        allowSabr: Boolean = false,
    ): Extracted? {
        Innertube.syncInnerTubeXSession(innerTube)
        val now = MonotonicClock.nowMs()
        val disabledUntil = sabrDisabledUntil[videoId]
        if (disabledUntil != null && disabledUntil <= now) sabrDisabledUntil.remove(videoId, disabledUntil)
        val useSabr = allowSabr && (disabledUntil == null || disabledUntil <= now)
        val stream = extractor.extract(
            videoId = videoId,
            hints = ContentHints(isUploaded = true.takeIf { uploaded }, sabrFirst = useSabr)
                .withStreamCapabilities(allowHls = false, allowSabr = useSabr, allowBoundedRange = true),
            excludedClients = excludedFor(videoId) + skipClients,
            audioQuality = when {
                requireM4a -> AudioQuality.MP4
                maxKbps <= LOW_KBPS -> AudioQuality.LOW
                else -> AudioQuality.AUTO
            },
            clientPlaybackNonce = generateClientPlaybackNonce(),
        ) ?: return null
        val isSabr = stream.sabrBootstrap != null
        val sabrSessionId = if (isSabr) {
            val playable = streamApi.playable(stream) as? PlayableStream.Sabr
                ?: throw IllegalStateException("InnerTubeX returned SABR without a playable audio session")
            val id = nextSabrSessionId.incrementAndGet()
            sabrSessions.put(
                videoId = videoId,
                sessionId = id.toString(),
                value = SabrSession(
                    playable = playable,
                    contentLengthBytes = stream.sabrBootstrap?.contentLengthBytes,
                ),
            )
            id
        } else {
            null
        }
        // Keep an earlier SABR session alive: Cast and Automix may resolve the same
        // videoId directly while the phone's player is still consuming SABR.
        val mime = stream.mimeType.orEmpty()
        val extracted = Extracted(
            videoId = videoId,
            url = sabrSessionId?.let { "sabr://$videoId?session=$it" } ?: stream.audioUrl,
            kbps = (stream.bitrate ?: 0) / 1000,
            mimeType = if (stream.codecs.isNullOrBlank()) mime else "$mime; codecs=\"${stream.codecs}\"",
            loudnessDb = stream.loudnessDb,
            clientName = stream.clientName,
            profileId = stream.profileId,
            headers = if (isSabr) emptyMap() else stream.headers,
            isSabr = isSabr,
        )
        if (!isSabr) {
            if (minted.size >= MAX_REMEMBERED) minted.clear()
            minted[extracted.url] = extracted
        }
        return extracted
    }

    /** Stable index namespace for one exact SABR response, not just its video ID. */
    fun sabrIndexKey(videoId: String, sessionId: String): String {
        requireSabrSession(videoId, sessionId)
        return "$videoId:$sessionId"
    }

    private fun requireSabrSession(videoId: String, sessionId: String): SabrSession =
        sabrSessions.get(videoId, sessionId)
            ?: throw IllegalStateException("SABR session expired for $videoId")

    /** Checks and refreshes the LRU position before StreamResolver reuses a cached SABR URL. */
    fun isSabrSessionAvailable(videoId: String, sessionId: String): Boolean =
        sabrSessions.get(videoId, sessionId) != null

    /**
     * Returns a fresh SABR audio flow for one exact response. Media3 seeks reopen the DataSource
     * with the session token from the synthetic URI and request a new flow at the indexed time.
     */
    fun sabrAudioChunks(
        videoId: String,
        sessionId: String,
        startMs: Long = 0L,
        playbackPositionMs: (() -> Long)? = null,
    ): Flow<SabrChunk> {
        val session = requireSabrSession(videoId, sessionId)
        return session.playable.audio(
            startMs = startMs,
            playbackPositionMs = playbackPositionMs,
            partialSegments = true,
        )
    }

    fun sabrContentLengthBytes(videoId: String, sessionId: String): Long? =
        requireSabrSession(videoId, sessionId).contentLengthBytes

    /** A protocol/decoder failure invalidates only the exact bootstrap that failed. */
    fun onSabrPlaybackFailed(videoId: String, sessionId: String) {
        // A late error from an older DataSource must not remove or cool down a newer session.
        if (sabrSessions.remove(videoId, sessionId) != null) {
            sabrDisabledUntil[videoId] = MonotonicClock.nowMs() + EXCLUDE_MS
            TrackLog.w(TAG, "SABR playback failed for $videoId; using direct extraction for the next attempt", about = videoId)
        }
    }

    /** Plain YouTube Music lyrics parsed by InnerTubeX's first-party page models. */
    suspend fun lyricsForVideo(videoId: String): String? {
        Innertube.syncInnerTubeXSession(innerTube)
        return innerTube.lyricsForVideo(videoId)?.text
    }

    /** Timed YouTube Music lyrics where YouTube exposes the iOS Music timed-lyrics endpoint. */
    suspend fun syncedLyricsForVideo(
        videoId: String,
    ): List<com.metrolist.innertubex.pages.LyricLine>? {
        Innertube.syncInnerTubeXSession(innerTube)
        return innerTube.syncedLyricsForVideo(videoId)?.lines
    }

    /**
     * Creates a new YouTube Music playlist collaboration invite. The playlist must already be public or unlisted;
     * privacy is never changed implicitly.
     */
    suspend fun createPlaylistCollaborationInvite(playlistId: String): String {
        Innertube.syncInnerTubeXSession(innerTube)
        val response = innerTube.createPlaylistCollaborationInvite(YouTubeClient.WEB_REMIX, playlistId)
        if (!response.status.isSuccess()) {
            throw IllegalStateException("YouTube rejected the collaboration invite (HTTP ${response.status.value})")
        }
        val root = runCatching { Json.parseToJsonElement(response.bodyAsText()) }.getOrNull()
            ?: throw IllegalStateException("YouTube returned an unreadable collaboration response")
        return root.stringForKey("collaborationInviteLink")
            ?.takeIf(String::isNotBlank)
            ?: throw IllegalStateException("YouTube did not return a collaboration invite link")
    }

    /** Stops collaboration and invalidates the outstanding collaborator links. */
    suspend fun stopPlaylistCollaboration(playlistId: String) {
        Innertube.syncInnerTubeXSession(innerTube)
        val response = innerTube.stopPlaylistCollaboration(YouTubeClient.WEB_REMIX, playlistId)
        if (!response.status.isSuccess()) {
            throw IllegalStateException("YouTube rejected stopping playlist collaboration (HTTP ${response.status.value})")
        }
    }

    /** Accepts a collaboration invite URL (the playlist ID and invite token come from the URL). */
    suspend fun joinPlaylistCollaboration(inviteUrl: String) {
        val uri = runCatching { URI(inviteUrl) }.getOrNull()
            ?: throw IllegalArgumentException("Invalid collaboration invite link")
        require(uri.scheme == "https" && uri.host in setOf("music.youtube.com", "www.youtube.com", "youtube.com")) {
            "Unsupported collaboration invite link"
        }
        val query = uri.rawQuery.orEmpty().split('&').mapNotNull { part ->
            val key = part.substringBefore('=', "")
            val value = part.substringAfter('=', "")
            if (key.isBlank() || value.isBlank()) null
            else URLDecoder.decode(key, Charsets.UTF_8.name()) to URLDecoder.decode(value, Charsets.UTF_8.name())
        }.toMap()
        val playlistId = query["list"]?.takeIf(String::isNotBlank)
            ?: throw IllegalArgumentException("Collaboration link has no playlist ID")
        val token = query["jct"]?.takeIf(String::isNotBlank)
            ?: throw IllegalArgumentException("Collaboration link has no invite token")
        Innertube.syncInnerTubeXSession(innerTube)
        val response = innerTube.joinPlaylistCollaboration(YouTubeClient.WEB_REMIX, playlistId, token)
        if (!response.status.isSuccess()) {
            throw IllegalStateException("YouTube rejected the playlist invitation (HTTP ${response.status.value})")
        }
    }

    private fun JsonElement.stringForKey(key: String): String? = when (this) {
        is JsonObject -> (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
            ?: values.firstNotNullOfOrNull { it.stringForKey(key) }
        is JsonArray -> firstNotNullOfOrNull { it.stringForKey(key) }
        else -> null
    }

    /** A music video's picture: a video-only stream, and the identity its fetch has to wear. */
    class VideoStream(
        val videoId: String,
        val url: String,
        val width: Int,
        val height: Int,
        val mimeType: String,
        val headers: Map<String, String>,
        /** Every height this video is offered at, largest first — what a quality picker lists. */
        val heights: List<Int>,
        /** InnerTubeX's catalog id for the client that minted [url]; what a refusal skips. */
        val profileId: String,
    ) {
        val aspect: Float get() = if (height > 0) width.toFloat() / height else 0f
    }

    /**
     * The picture for [videoId], at most [maxHeight] tall, for the player to
     * show over its own audio — as the web player's videoDeck does. The audio
     * this resolves alongside is ignored: the main player already has its own.
     *
     * [ageRestricted] matters more for video than for audio: asked for video,
     * InnerTubeX ranks the TV, VR and iOS clients first and WEB_REMIX last, and
     * several of those front-runners can't serve an age-gated video at all, so
     * the request budget goes on `LOGIN_REQUIRED`s. Saying so drops them, puts
     * the signed-in clients first and retries a refused one with a fresh PoToken.
     *
     * @param skipClients profiles refused for this picture already.
     * @return null when InnerTubeX found no video-only stream, which for a
     *   catalogue track (a still image as its "video") is the normal answer.
     * @throws com.metrolist.innertubex.extraction.StreamResolveException with
     *   [AGE_RESTRICTED][com.metrolist.innertubex.extraction.StreamResolveException.Reason.AGE_RESTRICTED]
     *   when every client asked was turned away by the age gate.
     */
    suspend fun extractVideo(
        videoId: String,
        maxHeight: Int,
        skipClients: Set<String> = emptySet(),
        ageRestricted: Boolean = false,
    ): VideoStream? {
        Innertube.syncInnerTubeXSession(innerTube)
        val stream = extractor.extract(
            videoId = videoId,
            hints = ContentHints(
                isAgeRestricted = true.takeIf { ageRestricted },
                wantVideo = true,
                maxVideoHeight = maxHeight,
            ).withStreamCapabilities(allowHls = false, allowSabr = false, allowBoundedRange = true),
            excludedClients = excludedFor(videoId) + skipClients,
            audioQuality = AudioQuality.LOW,
            clientPlaybackNonce = generateClientPlaybackNonce(),
        ) ?: return null
        // A live broadcast's video-only URL is a window that ends in seconds,
        // like its audio one; no picture beats a frozen one.
        val url = stream.videoUrl?.takeUnless(StreamResolver::isLiveUrl) ?: return null
        val width = stream.videoWidth ?: 0
        val height = stream.videoHeight ?: 0
        val mime = stream.videoMimeType.orEmpty()
        TrackLog.d(
            TAG,
            "video: ${width}x$height $mime ${stream.videoCodecs.orEmpty()} via ${stream.profileId}" +
                if (ageRestricted) " (age-restricted)" else "",
            about = videoId,
        )
        return VideoStream(
            videoId = videoId,
            url = url,
            width = width,
            height = height,
            mimeType = mime,
            headers = stream.headers,
            heights = (stream.availableVideoHeights.orEmpty() + height)
                .filter { it > 0 }
                .distinct()
                .sortedDescending(),
            profileId = stream.profileId,
        )
    }

    /**
     * A picture's URL was refused mid-playback: the same signal [onRefused]
     * acts on for audio, minus the exclusion — the picture keeps its own, so a
     * video-only refusal doesn't bench a client the audio is fine on.
     */
    fun onVideoRefused() {
        scope.launch { runCatching { cipherService.refreshAfterStreamRejection() } }
    }

    private val _sessionGeneration = MutableStateFlow(0)

    /**
     * Bumped on every sign-in and sign-out, so what's remembered against the
     * old session elsewhere (the picture's "no video here" verdicts) can tell
     * it is stale.
     */
    val sessionGeneration: StateFlow<Int> = _sessionGeneration.asStateFlow()

    /** Headers the media fetch for [url] must carry, when InnerTubeX minted it. */
    fun headersFor(url: String): Map<String, String>? = minted[url]?.headers

    /**
     * Records that googlevideo refused [url] mid-playback.
     *
     * @return the videoId it was minted for, or null when InnerTubeX did not mint it.
     */
    fun onRefused(url: String): String? {
        val refused = minted.remove(url) ?: return null
        exclude(refused.videoId, refused.profileId)
        // A refused ciphered URL is the signal the remote cipher config may be stale; it has its own cooldown.
        scope.launch { runCatching { cipherService.refreshAfterStreamRejection() } }
        return refused.videoId
    }

    fun exclude(videoId: String, profileId: String) {
        TrackLog.w(TAG, "InnerTubeX: $profileId refused $videoId; skipping it for this track", about = videoId)
        excluded.getOrPut(videoId) { ConcurrentHashMap() }[profileId] = MonotonicClock.nowMs() + EXCLUDE_MS
    }

    fun onSessionChanged() {
        excluded.clear()
        minted.clear()
        sabrSessions.clear()
        sabrDisabledUntil.clear()
        // A new cookie or visitor means a new player config and PoToken binding.
        if (prefs != null) warm(0)
        _sessionGeneration.update { it + 1 }
    }

    private fun excludedFor(videoId: String): Set<String> {
        val entries = excluded[videoId] ?: return emptySet()
        val now = MonotonicClock.nowMs()
        entries.entries.removeAll { it.value <= now }
        return entries.keys.toSet()
    }

    private const val PLAYER_CONFIG_URL =
        "https://raw.githubusercontent.com/ZemerTeam/zemer-cipher/master/library/src/main/assets/player_configs.json"
    private const val LOW_KBPS = 64
    private const val EXCLUDE_MS = 10 * 60 * 1000L
    private const val MAX_REMEMBERED = 64
    // Keep more bootstraps than the 32-entry recent-URL cache, with room for active reads.
    private const val MAX_SABR_SESSIONS = 48
    /** Off the cold-start path; the first tap on a track is rarely sooner. */
    private const val WARM_DELAY_MS = 2_000L
    private const val KEPT_PLAYERS = 3
}
