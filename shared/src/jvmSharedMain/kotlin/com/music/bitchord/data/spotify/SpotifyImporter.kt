package com.music.bitchord.data.spotify

import com.music.bitchord.data.DebugLog
import com.music.bitchord.data.Http
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.TrackMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** Kind of public Spotify collection that can be imported from a link. */
enum class SpotifyImportCollectionType(
    val path: String,
    val label: String,
) {
    PLAYLIST("playlist", "playlist"),
    ALBUM("album", "album"),
}

/** A validated Spotify playlist or album link. */
data class SpotifyImportCollectionRef(
    val type: SpotifyImportCollectionType,
    val id: String,
)

/** Single track metadata extracted from a Spotify playlist. */
data class SpotifyImportTrack(
    val title: String,
    val artist: String,
    val durationMs: Long? = null,
    val album: String? = null,
    val spotifyId: String? = null,
    val leadArtist: String? = null,
    /** Original Spotify artist objects, kept separately from the display string. */
    val artistCredits: List<String> = emptyList(),
)

/** The result of fetching and resolving a Spotify playlist's tracks. */
data class SpotifyImportResult(
    val title: String,
    val description: String,
    val thumbnailUrl: String?,
    val totalTracks: Int,
    val resolvedVideoIds: List<String>,
    val unmatchedTracks: List<SpotifyImportTrack>,
)

object SpotifyImporter {

    private val matchCache = SpotifyImportMatchCache(maxEntries = 512)

    /** Installs device-owned persistence without coupling the shared importer to Android APIs. */
    fun installMatchCachePersistence(persistence: SpotifyImportMatchCachePersistence) {
        matchCache.attachPersistence(persistence)
    }

    /** Only explicit listener-selected replacements are included in portable backups. */
    fun manualMatchesSnapshot(): List<SpotifyImportCachedMatch> = matchCache.manualMatchesSnapshot()

    /** Backup must not silently omit manual corrections from a quarantined cache. */
    fun hasUnreadableManualMatches(): Boolean = matchCache.hasUnreadablePersistence()

    /** Captures raw platform storage so a failed Replace can restore corrupt bytes too. */
    fun manualMatchesPersistenceSnapshot(): SpotifyImportMatchCachePersistenceSnapshot? =
        matchCache.persistenceSnapshot()

    /** Restores the raw persistence state after readable manual rows are put back in memory. */
    fun restoreManualMatchesPersistenceSnapshot(
        snapshot: SpotifyImportMatchCachePersistenceSnapshot?,
    ): Boolean = matchCache.restorePersistenceSnapshot(snapshot)

    /** Restores listener-selected replacements without treating automatic matches as user decisions. */
    fun restoreManualMatches(matches: List<SpotifyImportCachedMatch>, merge: Boolean) {
        matchCache.restoreManualMatches(matches, merge)
    }

    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** Spotify collection IDs use 22 base-62 characters. */
    private val SPOTIFY_COLLECTION_ID = Regex("""[A-Za-z0-9]{22}""")

    private fun isSpotifyHost(host: String) =
        host == "spotify.com" || host.endsWith(".spotify.com")

    /**
     * Parses supported Spotify playlist and album links / URIs.
     * Only collection URLs are accepted; track and artist links are not import sources.
     */
    fun extractCollectionRef(input: String): SpotifyImportCollectionRef? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null

        val uriMatch = Regex("""^spotify:(playlist|album):([A-Za-z0-9]{22})(?:[/?#].*)?$""")
            .matchEntire(trimmed)
        if (uriMatch != null) {
            val type = when (uriMatch.groupValues[1]) {
                "playlist" -> SpotifyImportCollectionType.PLAYLIST
                "album" -> SpotifyImportCollectionType.ALBUM
                else -> return null
            }
            return SpotifyImportCollectionRef(type, uriMatch.groupValues[2])
        }

        val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() !in setOf("http", "https")) return null
        if (!isSpotifyHost(uri.host?.lowercase().orEmpty())) return null
        val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        val collectionIndex = segments.indexOfFirst { it == "playlist" || it == "album" }
        if (collectionIndex == -1 || collectionIndex + 1 >= segments.size) return null

        val id = segments[collectionIndex + 1]
        if (!SPOTIFY_COLLECTION_ID.matches(id)) return null
        val type = when (segments[collectionIndex]) {
            "playlist" -> SpotifyImportCollectionType.PLAYLIST
            "album" -> SpotifyImportCollectionType.ALBUM
            else -> return null
        }
        return SpotifyImportCollectionRef(type, id)
    }

    /** Backwards-compatible playlist-only parser for existing callers. */
    fun extractPlaylistId(input: String): String? =
        extractCollectionRef(input)
            ?.takeIf { it.type == SpotifyImportCollectionType.PLAYLIST }
            ?.id

    /** Fetches a public Spotify playlist from the embed endpoint. */
    suspend fun fetchPlaylistTracks(playlistId: String): Pair<String, List<SpotifyImportTrack>> =
        fetchCollectionTracks(SpotifyImportCollectionRef(SpotifyImportCollectionType.PLAYLIST, playlistId))

    /**
     * Fetches the exact tracks exposed by a public Spotify playlist or album embed.
     * Playlist continuation is retained; albums are read only from their own track list.
     */
    suspend fun fetchCollectionTracks(
        collection: SpotifyImportCollectionRef,
    ): Pair<String, List<SpotifyImportTrack>> =
        withContext(Dispatchers.IO) {
            require(SPOTIFY_COLLECTION_ID.matches(collection.id)) { "Invalid Spotify collection ID" }
            val collectionPath = collection.type.path
            val collectionLabel = collection.type.label
            val url = "https://open.spotify.com/embed/$collectionPath/${collection.id}"
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .build()

            val html = Http.client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful || body.isBlank()) {
                    error("Failed to load Spotify $collectionLabel (HTTP ${response.code})")
                }
                body
            }

            // Extract <script id="__NEXT_DATA__" type="application/json">...</script>
            val scriptRegex = Regex("""<script id="__NEXT_DATA__" type="application/json">(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
            val match = scriptRegex.find(html)
                ?: error("Could not parse Spotify $collectionLabel metadata. Make sure it is public.")

            val jsonString = match.groupValues[1]
            val root = json.parseToJsonElement(jsonString).jsonObject

            val props = root["props"]?.jsonObject
                ?.get("pageProps")?.jsonObject
            val stateData = props?.get("state")?.jsonObject
                ?.get("data")?.jsonObject
                ?.get("entity")?.jsonObject
                ?: props?.get("entity")?.jsonObject
                ?: error("Spotify $collectionLabel entity missing or private")

            val collectionTitle = stateData["name"]?.jsonPrimitive?.content
                ?: stateData["title"]?.jsonPrimitive?.content
                ?: "Imported Spotify ${collectionLabel.replaceFirstChar { it.uppercase() }}"

            val trackListJson = stateData["trackList"]?.jsonArray
                ?: stateData["tracks"]?.jsonArray
                ?: JsonArray(emptyList())

            val tracks = mutableListOf<SpotifyImportTrack>()
            for (element in trackListJson) {
                val obj = element.jsonObject
                val title = obj["title"]?.jsonPrimitive?.content
                    ?: obj["name"]?.jsonPrimitive?.content
                    ?: continue
                val artistNames = obj.spotifyArtistNames()
                val artists = artistNames.takeIf { it.isNotEmpty() }?.joinToString(", ")
                    ?: obj.spotifyArtistCredit()
                if (title.isNotBlank()) {
                    tracks.add(SpotifyImportTrack(
                        title = title.trim(),
                        artist = artists,
                        durationMs = obj.spotifyDurationMs(),
                        // Album embeds do not always repeat the album name on every row.
                        // Preserve the source album as matching context for every track.
                        album = obj.spotifyAlbumName()
                            ?: collectionTitle.takeIf { collection.type == SpotifyImportCollectionType.ALBUM },
                        spotifyId = obj.spotifyTrackId(),
                        // Prefer Spotify's structured first credit. Only use the
                        // first subtitle segment as a fallback when Spotify omitted
                        // structured credits, matching the established import behavior.
                        leadArtist = artistNames.firstOrNull()
                            ?: artists.substringBefore(",").trim().takeIf { it.isNotBlank() },
                        artistCredits = artistNames,
                    ))
                }
            }

            if (tracks.isEmpty()) {
                error("No tracks found in public Spotify $collectionLabel.")
            }

            // The embed page stops at its first 100 raw entries. Never report a
            // successful partial import when the continuation request fails.
            // Offset is the raw embed count, not the number of rows we could parse.
            if (collection.type == SpotifyImportCollectionType.PLAYLIST && trackListJson.size >= EMBED_TRACK_LIMIT) {
                val token = props?.get("state")?.jsonObject
                    ?.get("settings")?.jsonObject
                    ?.get("session")?.jsonObject
                    ?.get("accessToken")?.jsonPrimitive?.content
                    ?.takeIf { it.isNotBlank() }
                    ?: error("Spotify only exposed the first 100 tracks and no continuation token. Please retry the import.")
                tracks.addAll(fetchRemainingTracks(collection.id, token, trackListJson.size))
            }

            Pair(collectionTitle, tracks)
        }

    /**
     * The YouTube Music song that is [track], or null if no safe match is
     * found after searching song and music-video results.
     */
    suspend fun matchTrack(track: SpotifyTrack): Song? {
        val source = SpotifyImportTrack(
            title = track.title,
            artist = track.artist,
            durationMs = track.durationMs.takeIf { it > 0 }?.toLong(),
            album = track.album,
            spotifyId = track.id,
            leadArtist = track.leadArtist,
            artistCredits = track.artistCredits,
        )
        matchCache.get(source.spotifyId)?.let { return it }
        val matched = LinerSpotifyMatcher.evaluate(source, searchCandidates(source)).track
        if (matched != null) {
            matchCache.put(source.spotifyId, matched)
            matchCache.flush()
        }
        return matched
    }

    /**
     * The starting query for a user-selected replacement in the import review.
     * It uses the same primary-credit/title ordering as automatic resolution.
     */
    fun replacementSearchQuery(track: SpotifyImportTrack): String =
        LinerSpotifyMatcher.alternateArtistSearchQueries(track).firstOrNull()
            ?: LinerSpotifyMatcher.searchQuery(track)

    /** Remembers a deliberate user-selected replacement for future imports. */
    fun rememberManualMatch(track: SpotifyImportTrack, song: Song, language: String? = null) {
        if (song.videoId.isNotBlank()) {
            matchCache.put(track.spotifyId, song, language, manual = true)
            // A listener-selected replacement is deliberate user data: write it
            // immediately rather than waiting for the next import checkpoint.
            matchCache.flush()
        }
    }

    /**
     * Searches candidates for a manual replacement. Start with the song-only
     * catalogue, then widen to mixed results and music videos when the first
     * page is too sparse. Unlike automatic resolution, this deliberately
     * returns candidates without silently selecting one: the user chooses.
     */
    suspend fun searchReplacementCandidates(query: String): List<Song> =
        searchReplacementCandidates(query) { searchQuery, kind ->
            YtMusicRepository.searchSpotifyImportRaw(searchQuery, kind)
        }

    internal suspend fun searchReplacementCandidates(
        query: String,
        searchRaw: suspend (
            String,
            YtMusicRepository.SpotifyImportSearchKind,
        ) -> Result<List<Song>>,
    ): List<Song> {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) return emptyList()

        val candidates = LinkedHashMap<String, Song>()
        val failures = mutableListOf<String>()
        val searchKinds = listOf(
            YtMusicRepository.SpotifyImportSearchKind.TRACK,
            YtMusicRepository.SpotifyImportSearchKind.ALL,
            YtMusicRepository.SpotifyImportSearchKind.VIDEO,
        )

        for (kind in searchKinds) {
            if (candidates.size >= MIN_REPLACEMENT_CANDIDATES) break
            searchRaw(cleanQuery, kind).fold(
                onSuccess = { songs ->
                    songs.forEach { song ->
                        val id = song.videoId.trim()
                        if (id.isNotEmpty()) candidates.putIfAbsent(id, song)
                    }
                },
                onFailure = { failure ->
                    if (failure is CancellationException) throw failure
                    failures += "${kind.name.lowercase()}: ${failure.message.orEmpty()}"
                },
            )
        }

        if (candidates.isEmpty() && failures.isNotEmpty()) {
            throw IllegalStateException(failures.take(3).joinToString("; "))
        }
        return candidates.values.take(MAX_REPLACEMENT_CANDIDATES)
    }


    /**
     * Liner Desktop's actual import order, not its interactive search UI:
     * track(query) -> all(query) when confidence is insufficient ->
     * track(clean title) when it differs -> video(query) if still unmatched.
     * Each stage is one raw InnerTube request and candidates are re-scored as
     * a merged set, including Liner's ambiguity check.
     */
    internal suspend fun searchCandidates(
        source: SpotifyImportTrack,
        suffix: String? = null,
        searchRaw: suspend (
            String,
            YtMusicRepository.SpotifyImportSearchKind,
        ) -> Result<List<Song>> = { searchQuery, kind ->
            YtMusicRepository.searchSpotifyImportRaw(searchQuery, kind)
        },
    ): List<Song> {
        val query = LinerSpotifyMatcher.searchQuery(source)
        val cleanTitle = LinerSpotifyMatcher.cleanedTitle(source)
        val failures = mutableListOf<String>()
        val searchDiagnostics = mutableListOf<String>()
        var candidates = emptyList<Song>()
        var decision: LinerSpotifyMatcher.Decision? = null

        suspend fun search(
            searchQuery: String,
            kind: YtMusicRepository.SpotifyImportSearchKind,
        ): List<Song> {
            if (searchQuery.isBlank()) return emptyList()
            return searchRaw(searchQuery, kind).fold(
                onSuccess = {
                    searchDiagnostics += "${kind.name.lowercase()} '$searchQuery' -> ${it.size} candidates"
                    it
                },
                onFailure = { failure ->
                    if (failure is CancellationException) throw failure
                    failures += "${kind.name.lowercase()} search '$searchQuery': ${failure.message}"
                    searchDiagnostics += "${kind.name.lowercase()} '$searchQuery' -> ERROR ${failure.message}"
                    emptyList()
                },
            )
        }

        suspend fun attempt(
            searchQuery: String,
            kind: YtMusicRepository.SpotifyImportSearchKind,
        ) {
            val extra = search(searchQuery, kind)
            if (extra.isEmpty()) return
            val combined = LinkedHashMap<String, Song>()
            (candidates + extra).forEach { candidate ->
                val id = candidate.videoId.trim()
                if (id.isNotEmpty()) combined.putIfAbsent(id, candidate)
            }
            val nextCandidates = filterCandidatesByLanguage(combined.values.toList(), suffix)
            val nextDecision = LinerSpotifyMatcher.evaluate(source, nextCandidates)
            searchDiagnostics += "${kind.name.lowercase()} '$searchQuery' -> ${nextDecision.reason ?: "matched"}" +
                " (score=${nextDecision.score ?: 0}, candidates=${nextCandidates.size})" +
                nextDecision.proposedTrack?.let { ", proposed='${it.title}' by '${it.artist}'" }.orEmpty()
            // Filter language before evaluating so an unwanted version cannot
            // stop the search sequence and then disappear only at the end.
            candidates = nextCandidates
            decision = nextDecision
        }

        candidates = filterCandidatesByLanguage(
            search(query, YtMusicRepository.SpotifyImportSearchKind.TRACK)
                .distinctBy { it.videoId },
            suffix,
        )
        if (candidates.isNotEmpty()) {
            decision = LinerSpotifyMatcher.evaluate(source, candidates)
        }

        if (decision?.matched != true || (decision?.score ?: Int.MIN_VALUE) < 75) {
            attempt(query, YtMusicRepository.SpotifyImportSearchKind.ALL)
        }
        if (decision?.matched != true && cleanTitle.isNotBlank() && cleanTitle != query) {
            attempt(cleanTitle, YtMusicRepository.SpotifyImportSearchKind.TRACK)
        }
        if (decision?.matched != true) {
            attempt(query, YtMusicRepository.SpotifyImportSearchKind.VIDEO)
        }

        // Spotify may credit a label/channel first (for example Gasentra
        // Pajampangan) while YouTube Music indexes the singer (Nina, Nanih,
        // Friska, Revina). Even if the label-only result passed, verify whether
        // a secondary credited vocalist can be found before finalizing it.
        if (decision?.matched != true ||
            LinerSpotifyMatcher.needsSecondaryArtistSearch(source, decision?.track)
        ) {
            for (alternateQuery in LinerSpotifyMatcher.alternateArtistSearchQueries(source)) {
                if (decision?.matched == true &&
                    !LinerSpotifyMatcher.needsSecondaryArtistSearch(source, decision?.track)
                ) {
                    break
                }
                attempt(alternateQuery, YtMusicRepository.SpotifyImportSearchKind.TRACK)
                if (decision?.matched != true ||
                    LinerSpotifyMatcher.needsSecondaryArtistSearch(source, decision?.track)
                ) {
                    attempt(alternateQuery, YtMusicRepository.SpotifyImportSearchKind.VIDEO)
                }
            }
        }

        // When normal title/artist searches cannot find a confident result,
        // use Spotify's album as additional discovery context. This is only a
        // search fallback: every candidate still passes the same strict
        // title, performer, duration, and version checks above.
        if (decision?.matched != true) {
            val album = source.album
                ?.trim()
                ?.replace(Regex("""\s+"""), " ")
                ?.take(100)
                ?.takeIf { it.isNotBlank() && !query.contains(it, ignoreCase = true) }
            if (album != null) {
                val albumQuery = "$query $album".take(250)
                attempt(albumQuery, YtMusicRepository.SpotifyImportSearchKind.TRACK)
                if (decision?.matched != true) {
                    attempt(albumQuery, YtMusicRepository.SpotifyImportSearchKind.ALL)
                }
                if (decision?.matched != true) {
                    attempt(albumQuery, YtMusicRepository.SpotifyImportSearchKind.VIDEO)
                }
            }
        }

        // An explicit in-app language preference is an optional extension to
        // Liner's default query sequence; no extra language terms are used by
        // default.
        if (decision?.matched != true && !suffix.isNullOrBlank()) {
            val languageQuery = "$query $suffix".trim()
            attempt(languageQuery, YtMusicRepository.SpotifyImportSearchKind.TRACK)
            if (decision?.matched != true) {
                attempt(languageQuery, YtMusicRepository.SpotifyImportSearchKind.ALL)
            }
            if (decision?.matched != true) {
                attempt(languageQuery, YtMusicRepository.SpotifyImportSearchKind.VIDEO)
            }
        }

        if (decision?.matched != true) {
            DebugLog.w(
                "SpotifyImport",
                "No confident match for '${source.title}' by '${source.artist}'. " +
                    "Searches: ${searchDiagnostics.joinToString("; ")}",
            )
        }

        // A completed search with no usable candidates is a normal unmatched
        // result, not a transport failure. Only surface an incomplete lookup
        // when at least one request failed and no confident match was found.
        if (decision?.matched != true && failures.isNotEmpty()) {
            throw IllegalStateException(
                "Spotify lookup incomplete: ${failures.take(3).joinToString("; ")}",
            )
        }
        return candidates
    }

    private val knownLanguages = listOf(
        "Tamil", "Telugu", "Kannada", "Malayalam", "Hindi", "English",
        "Punjabi", "Marathi", "Bengali", "Bhojpuri", "Gujarati", "Urdu",
        "Arabic", "Japanese", "Korean", "Mandarin", "Cantonese", "Chinese",
        "Spanish", "French", "Portuguese", "Italian", "German", "Russian",
        "Turkish", "Thai", "Indonesian", "Javanese", "Sundanese",
    )

    private fun filterCandidatesByLanguage(
        candidates: List<Song>,
        language: String?,
    ): List<Song> {
        val selectedLanguage = language?.trim()?.takeIf(String::isNotBlank) ?: return candidates
        val conflictingLanguages = knownLanguages.filterNot {
            it.equals(selectedLanguage, ignoreCase = true)
        }
        return candidates.filter { candidate ->
            val metadata = "${candidate.title} ${candidate.artist} ${candidate.albumName.orEmpty()}".lowercase()
            !conflictingLanguages.any { other ->
                metadata.contains("(${other.lowercase()})") ||
                    metadata.contains("${other.lowercase()} version") ||
                    metadata.contains("${other.lowercase()} song")
            }
        }
    }


    /**
     * Retries only transient Pathfinder page failures. The page request is
     * rebuilt with the same offset by the caller, so a retry cannot skip tracks.
     * Cancellation is preserved because the backoff uses coroutine delay.
     */
    internal suspend fun <T> retrySpotifyPathfinderPage(
        maxRetries: Int = PATHFINDER_MAX_RETRIES,
        waitBeforeRetry: suspend (Long) -> Unit = { delay(it) },
        request: () -> T,
    ): T {
        require(maxRetries >= 0) { "maxRetries must not be negative" }
        var retries = 0
        while (true) {
            try {
                return request()
            } catch (error: SpotifyPathfinderHttpException) {
                if (!error.isTransient || retries >= maxRetries) throw error
                retries++
                val serverDelay = error.retryAfterSeconds
                    ?.takeIf { it in 1L..5L }
                    ?.times(1_000L)
                val backoff = (500L shl (retries - 1)).coerceAtMost(4_000L)
                waitBeforeRetry(serverDelay ?: backoff)
            } catch (error: IOException) {
                if (retries >= maxRetries) throw error
                retries++
                waitBeforeRetry((500L shl (retries - 1)).coerceAtMost(4_000L))
            }
        }
    }

    /** Tracks the embed page lists before it cuts off. */
    private const val MIN_REPLACEMENT_CANDIDATES = 8
    private const val MAX_REPLACEMENT_CANDIDATES = 15
    private const val EMBED_TRACK_LIMIT = 100
    private const val PAGE_SIZE = 100
    private const val PATHFINDER_MAX_RETRIES = 2
    private const val PATHFINDER_URL = "https://api-partner.spotify.com/pathfinder/v1/query"
    private const val FETCH_PLAYLIST_HASH = "19ff1327c29e99c208c86d7a9d8f1929cfdf3d3202a0ff4253c821f1901aa94d"

    /** Tracks from [start] to the end of the playlist, a page at a time. */
    private suspend fun fetchRemainingTracks(
        playlistId: String,
        token: String,
        start: Int,
    ): List<SpotifyImportTrack> {
        val out = mutableListOf<SpotifyImportTrack>()
        var offset = start
        while (true) {
            val variables = """{"uri":"spotify:playlist:$playlistId","offset":$offset,"limit":$PAGE_SIZE,"enableWatchFeedEntrypoint":false}"""
            val extensions = """{"persistedQuery":{"version":1,"sha256Hash":"$FETCH_PLAYLIST_HASH"}}"""
            val url = PATHFINDER_URL.toHttpUrl().newBuilder()
                .addQueryParameter("operationName", "fetchPlaylist")
                .addQueryParameter("variables", variables)
                .addQueryParameter("extensions", extensions)
                .build()
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Authorization", "Bearer $token")
                .header("App-platform", "WebPlayer")
                .header("Accept", "application/json")
                .build()
            val body = retrySpotifyPathfinderPage {
                Http.client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw SpotifyPathfinderHttpException(
                            statusCode = response.code,
                            retryAfterSeconds = response.header("Retry-After")?.toLongOrNull(),
                        )
                    }
                    response.body?.string().orEmpty()
                }
            }
            val content = json.parseToJsonElement(body).jsonObject["data"]?.jsonObject
                ?.get("playlistV2")?.jsonObject?.get("content")?.jsonObject
                ?: error("Spotify continuation response was incomplete")
            val total = content["totalCount"]?.jsonPrimitive?.content?.toIntOrNull()
                ?: error("Spotify continuation response did not include the playlist total")
            if (offset >= total) break
            val items = content["items"]?.jsonArray
                ?: error("Spotify continuation page did not include track entries")
            if (items.isEmpty()) {
                error("Spotify stopped returning tracks at $offset of $total. Import was not completed.")
            }
            val previousOffset = offset
            for (item in items) {
                val data = item.jsonObject["itemV2"]?.jsonObject?.get("data")?.jsonObject ?: continue
                val title = data["name"]?.jsonPrimitive?.content?.trim().orEmpty()
                if (title.isEmpty()) continue
                val artistNames = data.spotifyArtistNames()
                val artist = artistNames.takeIf { it.isNotEmpty() }?.joinToString(", ")
                    ?: data.spotifyArtistCredit()
                out.add(SpotifyImportTrack(
                    title = title,
                    artist = artist,
                    durationMs = data.spotifyDurationMs(),
                    album = data.spotifyAlbumName(),
                    spotifyId = data.spotifyTrackId(),
                    leadArtist = artistNames.firstOrNull()
                        ?: artist.substringBefore(",").trim().takeIf { it.isNotBlank() },
                    artistCredits = artistNames,
                ))
            }
            offset += items.size
            if (offset <= previousOffset) {
                error("Spotify continuation did not advance; refusing an incomplete playlist import.")
            }
            if (offset >= total) break
        }
        return out
    }

    /**
     * Resolves a list of Spotify tracks to full Song objects using Innertube search.
     * Optionally filters or prioritizes matches by specified [language].
     * Reports real-time progress via [onProgress].
     */
    suspend fun resolveToSongs(
        tracks: List<SpotifyImportTrack>,
        language: String? = null,
        onProgress: (completed: Int, total: Int) -> Unit,
    ): Pair<List<Song>, List<SpotifyImportTrack>> =
        resolveToSongsWithDiagnostics(tracks, language, onProgress = onProgress)

    /**
     * Resolves Spotify tracks while also reporting rows whose catalogue lookup
     * was incomplete due to request failures. A successful empty search remains
     * a normal unmatched result, not a temporary lookup error.
     */
    suspend fun resolveToSongsWithDiagnostics(
        tracks: List<SpotifyImportTrack>,
        language: String? = null,
        searchRaw: suspend (
            String,
            YtMusicRepository.SpotifyImportSearchKind,
        ) -> Result<List<Song>> = { query, kind ->
            YtMusicRepository.searchSpotifyImportRaw(query, kind)
        },
        onLookupFailures: (List<SpotifyImportTrack>) -> Unit = {},
        onProgress: (completed: Int, total: Int) -> Unit,
    ): Pair<List<Song>, List<SpotifyImportTrack>> = coroutineScope {
        // Spotify can repeat entries in its page payload; normalize before resolving.
        val uniqueTracks = distinctSpotifyImportTracks(tracks)
        val total = uniqueTracks.size
        val completedCount = AtomicInteger(0)
        val lookupFailureTracks = java.util.Collections.synchronizedList(mutableListOf<SpotifyImportTrack>())
        val semaphore = Semaphore(4) // Match Liner Desktop's four concurrent track lookups.

        val cleanLang = language?.trim()?.takeIf {
            !it.equals("No Preference", ignoreCase = true) &&
            !it.equals("Multilingual", ignoreCase = true) &&
            it.isNotBlank()
        }

        val searchCache = SpotifyImportSearchCache(maxEntries = 128)
        val deferredResults = uniqueTracks.map { track ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    val matchedSong = matchCache.get(track.spotifyId, cleanLang) ?: run {
                        val candidates = try {
                            searchCandidates(track, cleanLang) { query, kind ->
                                searchCache.search(query, kind) { cachedQuery, cachedKind ->
                                    searchRaw(cachedQuery, cachedKind)
                                }
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            DebugLog.w(
                                "SpotifyImport",
                                "Lookup failed for '${track.title}' by '${track.artist}': ${failure.message}",
                                failure,
                            )
                            // Keep transport/API failures distinct from a
                            // completed search that simply found no safe match.
                            lookupFailureTracks.add(track)
                            // One unavailable search must not abort the entire
                            // playlist import. This Spotify row stays retryable.
                            emptyList()
                        }
                        // Liner's weighted evaluator rejects weak/ambiguous matches.
                        LinerSpotifyMatcher.evaluate(track, candidates).track?.also { matched ->
                            matchCache.put(track.spotifyId, matched, cleanLang)
                        }
                    }

                    val done = completedCount.incrementAndGet()
                    onProgress(done, total)

                    if (matchedSong != null) {
                        Pair(matchedSong, null)
                    } else {
                        Pair(null, track)
                    }
                }
            }
        }

        val results = try {
            deferredResults.awaitAll()
        } finally {
            // Keep completed matches even when the import is cancelled midway.
            matchCache.flush()
        }
        // Different Spotify entries may resolve to the same YouTube upload.
        onLookupFailures(distinctSpotifyImportTracks(lookupFailureTracks.toList()))
        val seenVideoIds = HashSet<String>()
        val songs = results.mapNotNull { it.first }
            .filter { it.videoId.isNotBlank() && seenVideoIds.add(it.videoId) }
        val unmatched = distinctSpotifyImportTracks(results.mapNotNull { it.second })

        Pair(songs, unmatched)
    }
}


/** Converts playable rows from both mixed and filtered YouTube Music search pages. */
internal fun spotifyImportCandidate(row: SearchResult): Song? = when (row) {
    is SearchResult.Track -> row.song
    is SearchResult.TopTrack -> row.song
    is SearchResult.Browse -> null
}

/** Structured Spotify credits, or a conservative display-line fallback for old callers. */
internal fun spotifyImportArtistCredits(target: TrackMatcher.Target): List<String> =
    target.artistCredits.ifEmpty {
        TrackMatcher.artistNames(target.artist).map { it.joinToString(" ") }
    }.map(String::trim).filter(String::isNotBlank).distinct()

/** Album cards can provide a second path to a track hidden from global song results. */
internal fun spotifyImportAlbumBrowseId(row: SearchResult): String? {
    val item = (row as? SearchResult.Browse)?.item ?: return null
    if (item.type != BrowseType.ALBUM) return null
    return item.browseId.takeIf { it.isNotBlank() }
}

/** Artist cards are used only when the complete requested performer matches. */
internal fun spotifyArtistBrowseId(row: SearchResult, expectedArtist: String?): String? {
    val item = (row as? SearchResult.Browse)?.item ?: return null
    if (item.type != BrowseType.ARTIST) return null
    val expected = expectedArtist?.takeIf { it.isNotBlank() } ?: return null
    return item.browseId.takeIf { TrackMatcher.sameArtistIdentity(expected, item.title) }
}

/** A matching song row can expose the artist page id even without an artist card. */
internal fun spotifyArtistBrowseId(song: Song, expectedArtist: String?): String? {
    val expected = expectedArtist?.takeIf { it.isNotBlank() } ?: return null
    // Search rows may expose browse ids for more than the first credited singer.
    song.artists.firstOrNull { artist ->
        artist.browseId?.isNotBlank() == true && TrackMatcher.sameArtistIdentity(expected, artist.name)
    }?.browseId?.takeIf { it.isNotBlank() }?.let { return it }
    val browseId = song.artistId?.takeIf { it.isNotBlank() } ?: return null
    val lead = song.artists.firstOrNull()?.name?.takeIf { it.isNotBlank() } ?: song.artist
    return browseId.takeIf { TrackMatcher.sameArtistIdentity(expected, lead) }
}

/**
 * The only permitted composer/uploader fallback: a non-video row whose runtime
 * is within one second, and whose release does not contradict Spotify when
 * both catalogues expose an album. It remains a last resort after credited
 * audio and credited music-video rows have been considered.
 */
internal fun isSafeSpotifyDurationOnlyFallback(
    candidate: Song,
    target: TrackMatcher.Target,
): Boolean {
    if (candidate.isVideo || TrackMatcher.hasTrustedArtistCredit(candidate, target)) return false
    if (!TrackMatcher.withinSeconds(candidate, target, 1)) return false
    val targetAlbum = target.album?.takeIf { it.isNotBlank() }
    val candidateAlbum = candidate.albumName?.takeIf { it.isNotBlank() }
    if (targetAlbum != null && candidateAlbum != null &&
        !TrackMatcher.hasExactAlbumMatch(targetAlbum, candidateAlbum)
    ) return false
    // Deliberately ignore the untrusted catalogue byline only for this
    // isolated fallback check. Title/version, runtime, release and explicit
    // metadata still pass through the normal matcher; this helper is called
    // only after all credited audio and video rows have been checked.
    val identityTarget = target.copy(
        // The caller has already established that this row has no trusted
        // artist credit. Disable the lead-credit requirement only for the
        // isolated duration-only fallback; keep all title/version/release
        // and runtime checks in TrackMatcher.
        requiredArtistName = null,
        requireSharedArtist = true,
    )
    val identityCandidate = candidate.copy(
        artist = target.artist,
        artists = emptyList(),
    )
    return TrackMatcher.score(identityCandidate, identityTarget) != null
}

/** Prefer a credited audio catalogue recording over a weaker duration-only fallback. */
internal fun bestSpotifyImportMatch(candidates: List<Song>, target: TrackMatcher.Target): Song? {
    val audio = candidates.filterNot { it.isVideo }
    val videos = candidates.filter { it.isVideo }
    val creditedAudio = audio.filter { TrackMatcher.hasTrustedArtistCredit(it, target) }
    val creditedVideos = videos.filter { TrackMatcher.hasTrustedArtistCredit(it, target) }
    val durationOnlyAudio = audio.filter { isSafeSpotifyDurationOnlyFallback(it, target) }

    return TrackMatcher.best(creditedAudio, target)
        ?: TrackMatcher.best(creditedVideos, target)
        // The strict matcher intentionally rejects an uncredited composer.
        // These rows have already passed the isolated title/version/runtime
        // guard above, so rank them by closest runtime without sending them
        // through the lead-artist matcher a second time.
        ?: durationOnlyAudio.minByOrNull { candidate ->
            val actual = TrackMatcher.secondsOf(candidate.durationText)
            val expected = target.durationSec
            if (actual != null && expected != null) {
                kotlin.math.abs(actual - expected)
            } else {
                Int.MAX_VALUE
            }
        }
}

internal fun distinctSpotifyImportTracks(tracks: List<SpotifyImportTrack>): List<SpotifyImportTrack> =
    tracks.distinctBy { track ->
        track.spotifyId?.trim()?.takeIf { it.isNotEmpty() }?.let { "spotify:$it" }
            ?: listOf(
                track.title.normalizedImportKey(),
                track.artist.normalizedImportKey(),
                track.durationMs?.toString().orEmpty(),
                track.album?.normalizedImportKey().orEmpty(),
            ).joinToString("|")
    }

private fun JsonObject.spotifyTrackId(): String? {
    val raw = sequenceOf("uri", "id").mapNotNull { key ->
        this[key]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
    }.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return raw.substringAfterLast(':').substringAfterLast('/').takeIf { it.isNotBlank() }
}

private fun JsonObject.spotifyArtistNames(): List<String> {
    val artists = this["artists"] ?: return emptyList()
    val items = runCatching { artists.jsonArray }.getOrNull()
        ?: runCatching { artists.jsonObject["items"]?.jsonArray }.getOrNull()
        ?: return emptyList()
    return items.mapNotNull { element ->
        runCatching {
            val artist = element.jsonObject
            val profile = artist["profile"]?.jsonObject
            (artist["name"] ?: profile?.get("name"))?.jsonPrimitive?.content?.trim()
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }.distinct()
}

private fun JsonObject.spotifyArtistCredit(): String {
    val subtitle = this["subtitle"]?.let {
        runCatching { it.jsonPrimitive.content.trim() }.getOrNull()
    }
    if (!subtitle.isNullOrBlank()) return subtitle
    return spotifyArtistNames().joinToString(", ")
}

private fun JsonObject.spotifyDurationMs(): Long? {
    val value = this["durationMs"] ?: this["duration_ms"] ?: this["duration"] ?: return null
    return runCatching { value.jsonPrimitive.longOrNull }.getOrNull()
        ?: runCatching {
            val duration = value.jsonObject
            (duration["totalMilliseconds"] ?: duration["milliseconds"] ?: duration["ms"])
                ?.jsonPrimitive?.longOrNull
        }.getOrNull()
        ?: runCatching {
            value.jsonObject["total_seconds"]?.jsonPrimitive?.longOrNull?.times(1000)
        }.getOrNull()
}

private fun JsonObject.spotifyAlbumName(): String? {
    val value = this["albumName"] ?: this["album"] ?: this["albumOfTrack"] ?: return null
    return runCatching { value.jsonPrimitive.content.trim().takeIf { it.isNotBlank() } }.getOrNull()
        ?: runCatching {
            value.jsonObject["name"]?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotBlank() }
        }.getOrNull()
}

private fun String.normalizedImportKey(): String =
    lowercase().replace(Regex("[ \\t\\n]+"), " ").trim()

/** A Pathfinder HTTP response that may be retried without changing playlist offset. */
internal class SpotifyPathfinderHttpException(
    val statusCode: Int,
    val retryAfterSeconds: Long?,
) : IOException("Spotify continuation request failed (HTTP $statusCode)") {
    val isTransient: Boolean = statusCode == 429 || statusCode in 500..599
}
