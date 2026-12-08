package com.music.bitchord.data.stats

import android.content.Context
import android.system.Os
import android.util.Log
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * What this device has listened to, kept on this device.
 *
 * ## Aggregates, not an event log
 *
 * The obvious shape for listening history is a row per play, summed up when
 * something asks. It is also the shape that grows without bound on a phone
 * nobody is going to garbage-collect: a year of ordinary listening is tens of
 * thousands of rows, and every one of them is carried around so that a page
 * almost nobody opens can add them up once.
 *
 * So the addition happens on the way in. A track's total is a counter that goes
 * up while it plays, and reading the Replay is a merge of a handful of already
 * finished sums rather than a pass over history. The cost of that is what any
 * aggregate costs: the raw plays are gone, so a question nobody thought of in
 * advance cannot be answered later. Every question Replay asks is here.
 *
 * ## One file per month
 *
 * Buckets are calendar months in the device's own time zone, one JSON file
 * each. That is what makes "this year" and "all time" the same operation on
 * different numbers of files, and it means the only bucket held in memory is
 * the one being written to — the rest are read, merged and released.
 *
 * A month is also the granularity below which nothing on the Replay page asks a
 * question. Days are still counted, as a total per day inside the bucket, which
 * is enough for "your biggest day" without a file per day to get there.
 *
 * ## Nothing leaves the device
 *
 * There is no upload, no account and no id. [Backup] can write the whole thing
 * out as JSON because the user asked it to, and that is the only way any of this
 * goes anywhere.
 */
/**
 * Raw on-device snapshot for rolling back a multi-store Backup restore.
 *
 * Decoded buckets are not sufficient here: an unreadable month must survive
 * a failed restore byte-for-byte, together with the quarantine state that keeps
 * normal playback writes away from it.
 */
internal data class ListeningStatsRollbackSnapshot(
    val directoryExisted: Boolean,
    val files: Map<String, ByteArray>,
    val unreadableMonths: Set<String>,
    val writeBlockedMonths: Set<String>,
    val openBucket: StoredBucket?,
    val dirty: Boolean,
)

object ListeningStats {

    private lateinit var directory: File

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /**
     * The month being written to, held open between samples.
     *
     * Guarded by its own lock rather than made thread-safe piecewise: a sample
     * touches four maps and two arrays and has to leave them agreeing with each
     * other, and the writer is one coroutine ticking every few seconds, so
     * there is nothing here for finer locking to win.
     */
    private var open: OpenBucket? = null

    private val lock = Any()

    /** Set when [open] has changes not yet on disk. */
    private var dirty = false

    /**
     * Where every write to this folder happens.
     *
     * Its own scope rather than the caller's, because the caller is the
     * playback service and its scope is the main thread. [writeLock] serialises
     * them so a flush and a month rollover cannot be halfway into the same file
     * at once.
     */
    private val writer = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeLock = Mutex()

    /** Months whose on-disk JSON could not be decoded. */
    private val unreadableMonths = ConcurrentHashMap.newKeySet<String>()

    /** Months that must not be replaced because recovery-copy creation failed. */
    private val writeBlockedMonths = ConcurrentHashMap.newKeySet<String>()

    /**
     * Bumped by every completed write and every import, so [summary] can tell
     * whether the answer it already has is still the answer.
     */
    @Volatile
    private var version = 0L

    /** Invalidates flush jobs captured before a full-history restore. */
    @Volatile
    private var writeGeneration = 0L

    /** Changes only after a listening snapshot reaches disk, not on every sample. */
    private val _revision = MutableStateFlow(0L)
    val revision = _revision.asStateFlow()

    /** The last summary handed out, and what it was computed from. */
    private var cached: Cached? = null

    private class Cached(
        val period: ReplayPeriod,
        val version: Long,
        val facts: Int,
        val day: LocalDate,
        val summary: ReplaySummary,
    )

    fun init(context: Context) {
        directory = File(context.filesDir, DIRECTORY)
        unreadableMonths.clear()
        writeBlockedMonths.clear()
        recoverInterruptedImport()
        // Opening a month means reading and parsing it, and the first thing to
        // ask for one is the playback sampler — on the main thread, a few
        // seconds into the first track. Done here instead, it has happened long
        // before anything is playing.
        writer.launch { synchronized(lock) { bucketFor(YearMonth.now()) } }
    }

    private val ready: Boolean get() = this::directory.isInitialized

    // ── Writing ─────────────────────────────────────────────────────────────

    /**
     * Adds [playedMs] of [song] to the current month.
     *
     * [countsAsPlay] separates the two things a listener means by "played". The
     * minutes are what actually came out of the speaker and are added on every
     * sample; a *play* is a whole listen and is counted once, by whoever is
     * watching the track rather than here — see [ListeningRecorder], which holds
     * the same threshold the scrobbler uses.
     */
    fun record(song: Song, playedMs: Long, countsAsPlay: Boolean) {
        if (!ready) return
        if (playedMs <= 0 && !countsAsPlay) return
        if (song.videoId.isBlank()) return
        val now = System.currentTimeMillis()
        val at = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())
        val dayKey = "${at.year}-${"%02d".format(at.monthValue)}-${"%02d".format(at.dayOfMonth)}"
        synchronized(lock) {
            val bucket = bucketFor(YearMonth.from(at))
            val track = bucket.tracks.getOrPut(song.videoId) {
                TrackEntry(
                    id = song.videoId,
                    title = song.title,
                    artist = song.artist,
                    album = song.albumName,
                    albumId = song.albumId,
                    artistId = song.artistId,
                    art = song.thumbnailUrl,
                    durationText = song.durationText,
                    releaseYear = song.releaseYear,
                    localUri = song.localUri,
                    localPath = song.localPath,
                    localDateAddedSeconds = song.localDateAddedSeconds,
                    localDateModifiedSeconds = song.localDateModifiedSeconds,
                    isVideo = song.isVideo,
                    isVideoOrigin = song.isVideoOrigin,
                    sourceQuality = song.sourceQuality,
                    sourceHiRes = song.sourceHiRes,
                    isExplicit = song.isExplicit,
                    downloadFormat = song.downloadFormat,
                    trackNumber = song.trackNumber,
                    isPodcastEpisode = song.isPodcastEpisode,
                )
            }
            track.ms += playedMs
            track.last = now
            // Filled in as it becomes known: a track queued from search reaches
            // the player with no album, and the lookup that finds one lands
            // while it is already playing. The entry was created without it.
            if (track.album == null) track.album = song.albumName
            if (track.albumId == null) track.albumId = song.albumId
            if (track.artistId == null) track.artistId = song.artistId
            if (track.art == null) track.art = song.thumbnailUrl
            if (song.durationText != null) track.durationText = song.durationText
            if (song.releaseYear != null) track.releaseYear = song.releaseYear
            if (song.localUri != null) track.localUri = song.localUri
            if (song.localPath != null) track.localPath = song.localPath
            if (song.localDateAddedSeconds != null) track.localDateAddedSeconds = song.localDateAddedSeconds
            if (song.localDateModifiedSeconds != null) track.localDateModifiedSeconds = song.localDateModifiedSeconds
            track.isVideo = track.isVideo || song.isVideo
            track.isVideoOrigin = track.isVideoOrigin || song.isVideoOrigin
            if (song.sourceQuality != null) track.sourceQuality = song.sourceQuality
            track.sourceHiRes = track.sourceHiRes || song.sourceHiRes
            if (song.isExplicit != null) track.isExplicit = song.isExplicit
            if (song.downloadFormat != null) track.downloadFormat = song.downloadFormat
            if (song.trackNumber != null) track.trackNumber = song.trackNumber
            track.isPodcastEpisode = track.isPodcastEpisode || song.isPodcastEpisode
            if (countsAsPlay) track.plays++

            // Day-level sub-bucket for the track.
            val trackDay = bucket.trackDays.computeIfAbsent(dayKey) { DayStats() }
            trackDay.ms += playedMs
            if (countsAsPlay) trackDay.plays++
            trackDay.lastPlayedAt = now

            // Also populate per-entity days map so weekRange() can read it.
            track.days.computeIfAbsent(dayKey) { DayStats() }.also { d ->
                d.ms += playedMs
                if (countsAsPlay) d.plays++
                d.lastPlayedAt = now
            }

            // The lead artist, not the credit as a string. A track billed
            // "Cheema Y & Gur Sidhu" is not a third artist who happens to share
            // both their names, and filing it as one is how a chart lists the
            // same person twice — once solo and again in each collaboration —
            // with their listening split between the rows.
            //
            // The *lead* rather than everyone named, which is the reading the
            // rest of the app already makes: a row's artist id points at
            // whoever its page opens, and crediting a feature the same as a
            // headline act puts a guest verse on a chart of what someone
            // listens to.
            primaryArtist(song.artist)?.let { name ->
                // Asked here rather than in the recorder, because here is where
                // the credit has already been reduced to a person: asking about
                // "Cheema Y & Gur Sidhu" gets a picture of nobody and a genre of
                // nothing.
                ArtistFacts.noticed(name)
                val artist = bucket.artists.getOrPut(name.lowercase(Locale.ROOT)) {
                    NameEntry(name = name, art = song.thumbnailUrl)
                }
                artist.ms += playedMs
                if (countsAsPlay) artist.plays++
                if (artist.id == null) artist.id = song.artistId

                // Day-level sub-bucket for the artist.
                val artistDay = bucket.artistDays.computeIfAbsent(dayKey) { DayStats() }
                artistDay.ms += playedMs
                if (countsAsPlay) artistDay.plays++
                artistDay.lastPlayedAt = now

                // Also populate per-entity days map so weekRange() can read it.
                artist.days.computeIfAbsent(dayKey) { DayStats() }.also { d ->
                    d.ms += playedMs
                    if (countsAsPlay) d.plays++
                    d.lastPlayedAt = now
                }
            }

            song.albumName?.trim()?.takeIf { it.isNotEmpty() }?.let { name ->
                // Keyed on albumId when available (stable across artist-credit
                // variations), falling back to name+artist for local files.
                val key = albumKey(song.albumId, name, song.artist)
                val album = bucket.albums.getOrPut(key) {
                    NameEntry(name = name, sub = song.artist, art = song.thumbnailUrl)
                }
                album.ms += playedMs
                if (countsAsPlay) album.plays++
                if (album.id == null) album.id = song.albumId

                // Day-level sub-bucket for the album.
                val albumDay = bucket.albumDays.computeIfAbsent(dayKey) { DayStats() }
                albumDay.ms += playedMs
                if (countsAsPlay) albumDay.plays++
                albumDay.lastPlayedAt = now

                // Also populate per-entity days map so weekRange() can read it.
                album.days.computeIfAbsent(dayKey) { DayStats() }.also { d ->
                    d.ms += playedMs
                    if (countsAsPlay) d.plays++
                    d.lastPlayedAt = now
                }
            }

            bucket.hours[at.hour] += playedMs
            val day = at.dayOfMonth
            bucket.days[day] = (bucket.days[day] ?: 0L) + playedMs
            dirty = true
        }
    }

    /**
     * Writes the open month out, if anything has changed.
     *
     * Called on a cadence rather than on every sample: the numbers are worth
     * losing a few seconds of, and a music player has better uses for its disk
     * than re-serialising a month every time a track ticks over.
     */
    fun flush() {
        pending()?.let { pending ->
            writer.launch { write(pending.key, pending.snapshot, pending.generation) }
        }
    }

    /** As [flush], for a caller that is about to read back what it wrote. */
    private suspend fun flushAndAwait() {
        pending()?.let { pending ->
            writer.launch { write(pending.key, pending.snapshot, pending.generation) }.join()
        }
    }

    private data class PendingWrite(
        val key: String,
        val snapshot: StoredBucket,
        val generation: Long,
    )

    /** The open month as bytes-to-be, or null when nothing has changed. */
    private fun pending(): PendingWrite? {
        if (!ready) return null
        return synchronized(lock) {
            if (!dirty) return null
            val bucket = open ?: return null
            dirty = false
            PendingWrite(bucket.key, bucket.snapshot(), writeGeneration)
        }
    }

    /**
     * Serialises a month and swaps it into place.
     *
     * Never on the caller's thread. The caller is the playback service's
     * sampler, which runs on the main thread — see its `reportProgress` — so
     * encoding a month of listening and writing it there was a JSON pass and a
     * file write on the UI thread every thirty seconds of playback, growing
     * with the size of the month.
     *
     * Written aside and renamed, so a kill mid-write leaves the previous
     * month rather than a truncated one.
     */
    private suspend fun write(
        key: String,
        snapshot: StoredBucket,
        generation: Long,
    ) = writeLock.withLock {
        if (generation != writeGeneration || key in writeBlockedMonths) return@withLock
        val temporary = File(directory, "$key.json.tmp")
        runCatching {
            directory.mkdirs()
            val file = File(directory, "$key.json")
            temporary.writeText(json.encodeToString(StoredBucket.serializer(), snapshot))
            // Os.rename atomically replaces the target on the same filesystem;
            // a failed write leaves the previous valid month untouched.
            Os.rename(temporary.absolutePath, file.absolutePath)
            unreadableMonths.remove(key)
            writeBlockedMonths.remove(key)
            version++
            _revision.value = version
        }.onFailure {
            temporary.delete()
            Log.w(TAG, "Could not write listening bucket $key", it)
        }
    }

    /** The bucket for [month], loading or creating it and retiring the last one. */
    private fun bucketFor(month: YearMonth): OpenBucket {
        val key = month.toString()
        open?.takeIf { it.key == key }?.let { return it }
        // The month rolled over mid-session. Whatever the last one still held
        // has to reach disk before it is dropped on the floor.
        open?.let { previous ->
            val stale = previous.snapshot()
            val generation = writeGeneration
            writer.launch { write(previous.key, stale, generation) }
        }
        val loaded = read(key) ?: StoredBucket(month = key)
        return OpenBucket.of(key, loaded).also {
            open = it
            prune()
        }
    }

    // ── Reading ─────────────────────────────────────────────────────────────

    /**
     * The Replay for [period], merged off disk.
     *
     * Off the main thread and off the open bucket both: the months it needs are
     * files, and the one being written to is flushed first so that the page
     * agrees with what has just been playing.
     */
    suspend fun summary(period: ReplayPeriod): ReplaySummary = withContext(Dispatchers.IO) {
        flushAndAwait()
        val today = LocalDate.now()
        val facts = ArtistFacts.revision.value
        // Every input to the merge, so the cache cannot be stale: which months
        // are on disk and what is in them ([version]), what is known about the
        // artists in them, which period was asked for, and — because "this
        // month" and "this year" are relative — what day it is. Opening the
        // Library tab asks for this, so it is asked often and usually for an
        // answer that has not changed.
        cached?.takeIf {
            it.period == period && it.version == version && it.facts == facts && it.day == today
        }?.let { return@withContext it.summary }

        val merged = MergedBucket()
        when {
            period.needsDayFilter() -> {
                // Week may span two months: read both, filter by day.
                val range = period.range(today)!!
                months().filter { month ->
                    val start = month.atDay(1)
                    val end = month.atEndOfMonth()
                    !(end < range.first || start > range.second)
                }.forEach { month -> read(month.toString())?.let { bucket -> merged.add(bucket, range) } }
            }
            else -> {
                months().filter { period.covers(it, today) }
                    .forEach { month -> read(month.toString())?.let(merged::add) }
            }
        }
        merged.toSummary(period, today).also {
            cached = Cached(period, version, facts, today, it)
        }
    }

    /**
     * A calendar year for the Replay year story, assembled from this device's
     * monthly aggregates. Listening history remains local; no raw events are
     * sent to a service to build this summary.
     */
    suspend fun year(year: Int): ReplayYearData = withContext(Dispatchers.IO) {
        flushAndAwait()
        val today = LocalDate.now()
        val yearMonths = months().filter { it.year == year }
        val merged = MergedBucket()
        val dayMs = HashMap<String, Long>()
        val monthTops = ArrayList<ReplayMonthTop>()

        yearMonths.forEach { month ->
            val bucket = read(month.toString()) ?: return@forEach
            merged.add(bucket)
            bucket.days.forEach { (day, ms) ->
                val date = "${bucket.month}-%02d".format(Locale.ROOT, day)
                dayMs[date] = (dayMs[date] ?: 0L) + ms
            }
            val monthly = MergedBucket().apply { add(bucket) }
                .toSummary(ReplayPeriod.THIS_YEAR, today)
            monthly.songs.firstOrNull()?.let { top ->
                monthTops += ReplayMonthTop(
                    month = month,
                    song = top,
                    totalMs = monthly.totalMs,
                    totalPlays = monthly.totalPlays,
                )
            }
        }

        val summary = merged.toSummary(ReplayPeriod.THIS_YEAR, today).copy(label = year.toString())
        val busiestDaySong = summary.busiestDay?.let { date ->
            val trackId = merged.tracks.values
                .filter { (it.days[date]?.ms ?: 0L) > 0L }
                .maxByOrNull { it.days[date]?.ms ?: 0L }
                ?.id ?: return@let null
            summary.songs.firstOrNull { it.song.videoId == trackId }?.song
        }
        ReplayYearData(year, summary, dayMs, monthTops, busiestDaySong)
    }

    /** Every month with a file, oldest first. */
    fun months(): List<YearMonth> {
        if (!ready) return emptyList()
        val files = directory.listFiles() ?: return emptyList()
        return files.mapNotNull { file ->
            file.name.removeSuffix(".json").takeIf { it != file.name }
                ?.let { runCatching { YearMonth.parse(it) }.getOrNull() }
        }.sorted()
    }


    /**
     * A local, date-grouped view of what this device has played recently.
     *
     * This is built from the per-track day buckets already used by Replay. It
     * is not the account's YouTube Music history and needs no signed-in account.
     * Older buckets that only contain totals remain readable; they simply
     * cannot be assigned to dates they never recorded.
     */
    suspend fun recentHistory(maxDays: Int = 90): RecentListeningHistory = withContext(Dispatchers.IO) {
        flushAndAwait()
        val merged = MergedBucket()
        months().forEach { month -> read(month.toString())?.let(merged::add) }
        val tracks = merged.tracks.values.toList()
        val dayGroups = buildRecentListeningDays(
            tracks = tracks,
            maxDays = maxDays,
        )

        val artists = tracks.asSequence()
            .filter { it.artist.isNotBlank() }
            .groupBy { (primaryArtist(it.artist) ?: it.artist).lowercase(Locale.ROOT) }
            .mapNotNull { (_, entries) ->
                val latest = entries.maxByOrNull { it.last } ?: return@mapNotNull null
                RecentListeningArtist(
                    name = primaryArtist(latest.artist) ?: latest.artist,
                    browseId = latest.artistId,
                    artworkUrl = latest.art,
                    trackCount = entries.map { it.id }.distinct().size,
                    totalPlays = entries.sumOf { it.plays },
                    lastPlayedAt = latest.last,
                )
            }
            .sortedByDescending { it.lastPlayedAt }
            .take(8)
            .toList()

        RecentListeningHistory(dayGroups, artists)
    }

    private fun read(key: String): StoredBucket? {
        if (key in unreadableMonths) return null
        val file = File(directory, "$key.json")
        if (!file.exists()) return null
        return runCatching { json.decodeFromString(StoredBucket.serializer(), file.readText()) }
            .onFailure { failure ->
                unreadableMonths.add(key)
                val recoveryDirectory = File(directory.parentFile, "$DIRECTORY.recovery")
                val preserved = preserveUnreadableBucket(file, recoveryDirectory)
                if (!preserved) writeBlockedMonths.add(key)
                Log.w(
                    TAG,
                    if (preserved) "Preserved unreadable listening bucket $key before recovery"
                    else "Could not preserve unreadable listening bucket $key; writes are blocked",
                    failure,
                )
            }
            .getOrNull()
    }

    // ── Housekeeping ────────────────────────────────────────────────────────

    /**
     * Keeps the folder to [KEEP_MONTHS] and each bucket to its entry caps.
     *
     * Both are the same bet: what survives is what was actually listened to, so
     * eviction is by time played rather than by recency. A track heard once in
     * passing is the first thing out of a full bucket, and it was never going to
     * appear on any page this data exists to draw.
     */
    private fun prune() {
        val existing = months()
        if (existing.size > KEEP_MONTHS) {
            existing.take(existing.size - KEEP_MONTHS).forEach { month ->
                if (month.toString() !in writeBlockedMonths) {
                    File(directory, "$month.json").delete()
                }
            }
        }
        val bucket = open ?: return
        bucket.tracks.trimTo(MAX_TRACKS) { it.ms }
        bucket.artists.trimTo(MAX_NAMES) { it.ms }
        bucket.albums.trimTo(MAX_NAMES) { it.ms }
    }

    /**
     * [this] keyed by [key], with anything that lands on the same key added
     * together rather than overwriting.
     *
     * Needed because a key is *recomputed* on load rather than read back from
     * the file — see [NameEntry.key]. Two entries written under different keys
     * by an older build can therefore arrive at the same key now, and the
     * obvious `associateByTo` would silently drop one of their totals.
     */
    private inline fun <T : Any> List<T>.mergedBy(
        into: LinkedHashMap<String, T>,
        key: (T) -> String,
    ): LinkedHashMap<String, T> {
        forEach { entry ->
            val k = key(entry)
            val existing = into[k]
            if (existing == null) {
                into[k] = entry
            } else {
                @Suppress("UNCHECKED_CAST")
                (existing as NameEntry).absorb(entry as NameEntry)
            }
        }
        return into
    }

    private inline fun <K, V> MutableMap<K, V>.trimTo(limit: Int, crossinline weight: (V) -> Long) {
        if (size <= limit) return
        entries.sortedBy { weight(it.value) }
            .take(size - limit)
            .forEach { remove(it.key) }
    }

    // ── Backup ──────────────────────────────────────────────────────────────

    /** True after an export/scan finds one or more months whose bytes could not be decoded. */
    fun hasUnreadableData(): Boolean = unreadableMonths.isNotEmpty()

    /**
     * Captures both the raw history directory and its in-memory write state.
     * exportAll() is called first by Backup so every month has been checked and
     * any unreadable month is already marked before this snapshot is taken.
     */
    internal suspend fun snapshotForBackupRollback(): ListeningStatsRollbackSnapshot = withContext(Dispatchers.IO) {
        check(ready) { "Listening history is not initialized" }
        flushAndAwait()
        writeLock.withLock {
            synchronized(lock) {
                val files = if (directory.exists()) {
                    directory.walkTopDown()
                        .filter { it.isFile }
                        .associate { file ->
                            file.relativeTo(directory).invariantSeparatorsPath to file.readBytes()
                        }
                } else {
                    emptyMap()
                }
                // StoredBucket snapshots share mutable entry objects with the
                // active playback bucket. Round-trip through the serializer so
                // later playback samples cannot mutate this rollback snapshot.
                val current = open?.snapshot()?.let { bucket ->
                    json.decodeFromString(
                        StoredBucket.serializer(),
                        json.encodeToString(StoredBucket.serializer(), bucket),
                    )
                }
                val currentCanBeRewritten = open?.key?.let {
                    it !in unreadableMonths && it !in writeBlockedMonths
                } == true
                ListeningStatsRollbackSnapshot(
                    directoryExisted = directory.exists(),
                    files = files,
                    unreadableMonths = unreadableMonths.toSet(),
                    writeBlockedMonths = writeBlockedMonths.toSet(),
                    openBucket = current,
                    // Keep an in-memory current month dirty on rollback. This
                    // also covers a flush that failed after pending() cleared it.
                    dirty = dirty || currentCanBeRewritten,
                )
            }
        }
    }

    /**
     * Restores the exact raw snapshot, including unreadable month bytes. This is
     * intentionally separate from importAll(), whose inputs are decoded backup
     * buckets and therefore cannot represent corrupt local files.
     */
    internal suspend fun restoreBackupRollbackSnapshot(snapshot: ListeningStatsRollbackSnapshot) =
        withContext(Dispatchers.IO) {
            if (!ready) return@withContext
            val parent = directory.parentFile ?: error("Listening history has no parent directory")
            check(parent.exists() || parent.mkdirs()) { "Couldn't prepare listening history storage" }
            val staging = File(parent, "$DIRECTORY.rollback-importing")
            val previous = File(parent, "$DIRECTORY.rollback-previous")
            if (staging.exists()) check(staging.deleteRecursively()) {
                "Couldn't clear a previous listening-history rollback staging directory"
            }
            if (previous.exists()) check(previous.deleteRecursively()) {
                "Couldn't clear a previous listening-history rollback directory"
            }

            try {
                if (snapshot.directoryExisted) {
                    check(staging.mkdirs()) { "Couldn't create listening-history rollback staging directory" }
                    val root = staging.canonicalFile
                    snapshot.files.forEach { (relativePath, bytes) ->
                        require(relativePath.isNotBlank() && !relativePath.startsWith("/") &&
                            relativePath.split('/').none { it == ".." }
                        ) { "Invalid path in listening-history rollback snapshot" }
                        val target = File(staging, relativePath).canonicalFile
                        check(target.path.startsWith(root.path + File.separator)) {
                            "Invalid path in listening-history rollback snapshot"
                        }
                        check(target.parentFile?.exists() == true || target.parentFile?.mkdirs() == true) {
                            "Couldn't create listening-history rollback folder"
                        }
                        target.writeBytes(bytes)
                    }
                }

                writeLock.withLock {
                    synchronized(lock) {
                        // Invalidate any flush captured before the directory swap.
                        writeGeneration++
                        val hadCurrent = directory.exists()
                        if (hadCurrent && !directory.renameTo(previous)) {
                            error("Couldn't move current listening history aside for rollback")
                        }

                        var installed = false
                        try {
                            if (snapshot.directoryExisted && !staging.renameTo(directory)) {
                                error("Couldn't install the previous listening history snapshot")
                            }
                            installed = true
                        } finally {
                            if (!installed && hadCurrent && !directory.exists() && !previous.renameTo(directory)) {
                                error("Couldn't restore the active listening history after rollback failed")
                            }
                        }

                        open = snapshot.openBucket?.let { OpenBucket.of(it.month, it) }
                        dirty = snapshot.dirty
                        unreadableMonths.clear()
                        unreadableMonths.addAll(snapshot.unreadableMonths)
                        writeBlockedMonths.clear()
                        writeBlockedMonths.addAll(snapshot.writeBlockedMonths)
                        version++
                        _revision.value = version
                        cached = null
                    }
                }
            } finally {
                if (staging.exists()) runCatching { staging.deleteRecursively() }
            }
            // The restored directory is now active; the displaced imported
            // directory is cleanup only and may be removed independently.
            if (previous.exists()) runCatching { previous.deleteRecursively() }
        }


    /** Every bucket, for [Backup]. */
    suspend fun exportAll(): List<StoredBucket> {
        if (!ready) return emptyList()
        flushAndAwait()
        return months().mapNotNull { read(it.toString()) }
    }

    /**
     * Replaces history only after every incoming month has been written to a
     * sibling staging directory. The old directory is renamed aside, then the
     * staged directory is swapped in. A failed stage never touches existing
     * history; an interrupted swap is recovered on the next [init].
     *
     * The write mutex waits for in-flight flushes, while [writeGeneration]
     * invalidates snapshots that were queued before the restore but had not
     * acquired the mutex yet.
     */
    suspend fun importAll(buckets: List<StoredBucket>) = withContext(Dispatchers.IO) {
        if (!ready) return@withContext

        val parent = directory.parentFile ?: error("Listening history has no parent directory")
        check(parent.exists() || parent.mkdirs()) { "Couldn't prepare listening history storage" }
        val staging = File(parent, "$DIRECTORY.importing")
        val previous = File(parent, "$DIRECTORY.previous")
        if (staging.exists()) check(staging.deleteRecursively()) {
            "Couldn't clear a previous listening-history staging directory"
        }
        check(staging.mkdirs()) { "Couldn't create listening-history staging directory" }

        try {
            val months = HashSet<String>()
            buckets.forEach { bucket ->
                val key = YearMonth.parse(bucket.month).toString()
                require(months.add(key)) { "Backup contains duplicate listening months" }
                File(staging, "$key.json").writeText(
                    json.encodeToString(StoredBucket.serializer(), bucket),
                )
            }

            writeLock.withLock {
                synchronized(lock) {
                    if (previous.exists()) check(previous.deleteRecursively()) {
                        "Couldn't clear the previous listening-history rollback directory"
                    }
                    val hadCurrent = directory.exists()
                    if (hadCurrent && !directory.renameTo(previous)) {
                        error("Couldn't move the current listening history aside")
                    }
                    if (!staging.renameTo(directory)) {
                        val restored = !hadCurrent || previous.renameTo(directory)
                        if (!restored) {
                            error("Couldn't install imported history or restore the previous history")
                        }
                        error("Couldn't install imported listening history; previous history was restored")
                    }

                    // Commit memory only after the new files are in place.
                    writeGeneration++
                    open = null
                    dirty = false
                    unreadableMonths.clear()
                    writeBlockedMonths.clear()
                    version++
                    _revision.value = version
                    cached = null
                }
            }
            // If cleanup fails, init() removes the stale rollback directory once
            // it sees that the new history directory is present.
            runCatching { previous.deleteRecursively() }
        } finally {
            if (staging.exists()) runCatching { staging.deleteRecursively() }
        }
    }

    /**
     * Finishes or rolls back a directory swap interrupted by process death.
     * If the new directory is present it won; otherwise restore the previous
     * one before the playback sampler can open a month.
     */
    private fun recoverInterruptedImport() {
        val parent = directory.parentFile ?: return
        val previous = File(parent, "$DIRECTORY.previous")
        val staging = File(parent, "$DIRECTORY.importing")
        if (!directory.exists() && previous.exists()) {
            if (!previous.renameTo(directory)) {
                Log.e(TAG, "Could not recover previous listening history after interrupted import")
            }
        } else if (previous.exists()) {
            runCatching { previous.deleteRecursively() }
        }
        if (staging.exists()) runCatching { staging.deleteRecursively() }
    }

    // ── Shapes ──────────────────────────────────────────────────────────────

    /**
     * The open month, in mutable form.
     *
     * Apart from [StoredBucket] because the stored shape is a schema and this
     * one is a working set: a counter that goes up thousands of times a session
     * wants to be a `var` in a map, and a file format wants to be immutable and
     * boring.
     */
    private class OpenBucket(
        val key: String,
        val tracks: MutableMap<String, TrackEntry>,
        val artists: MutableMap<String, NameEntry>,
        val albums: MutableMap<String, NameEntry>,
        val hours: LongArray,
        val days: MutableMap<Int, Long>,
        /** Per-day sub-buckets for track/artist/album. Key: "YYYY-MM-DD". */
        val trackDays: MutableMap<String, DayStats> = mutableMapOf(),
        val artistDays: MutableMap<String, DayStats> = mutableMapOf(),
        val albumDays: MutableMap<String, DayStats> = mutableMapOf(),
    ) {
        fun snapshot() = StoredBucket(
            month = key,
            tracks = tracks.values.toList(),
            artists = artists.map { (key, entry) -> entry.copy(key = key) },
            albums = albums.map { (key, entry) -> entry.copy(key = key) },
            hours = hours.toList(),
            days = days.toMap(),
            trackDays = trackDays.mapValues { it.value },
            artistDays = artistDays.mapValues { it.value },
            albumDays = albumDays.mapValues { it.value },
        )

        companion object {
            fun of(key: String, stored: StoredBucket) = OpenBucket(
                key = key,
                tracks = stored.tracks.associateByTo(LinkedHashMap()) { it.id },
                // Re-keyed on the lead artist, so entries a previous build
                // filed under a whole credit fold into the person on read
                // instead of sitting beside them forever.
                artists = stored.artists
                    .map { it.copy(name = primaryArtist(it.name) ?: it.name) }
                    .mergedBy(LinkedHashMap()) { it.name.lowercase(Locale.ROOT) },
                albums = stored.albums.mergedBy(LinkedHashMap()) { albumKey(it.id, it.name, it.sub.orEmpty()) },
                hours = LongArray(24) { stored.hours.getOrElse(it) { 0L } },
                days = stored.days.toMutableMap(),
                trackDays = stored.trackDays?.toMutableMap() ?: mutableMapOf(),
                artistDays = stored.artistDays?.toMutableMap() ?: mutableMapOf(),
                albumDays = stored.albumDays?.toMutableMap() ?: mutableMapOf(),
            )
        }
    }

    /** Several months added together, on the way to a [ReplaySummary]. */
    private class MergedBucket {
        val tracks = HashMap<String, TrackEntry>()
        val artists = HashMap<String, NameEntry>()
        val albums = HashMap<String, NameEntry>()
        val hours = LongArray(24)
        val days = HashMap<String, Long>()
        /** Per-day sub-buckets for tracks. Key: "YYYY-MM-DD". */
        val trackDays = HashMap<String, DayStats>()
        /** Per-day sub-buckets for artists. Key: "YYYY-MM-DD". */
        val artistDays = HashMap<String, DayStats>()
        /** Per-day sub-buckets for albums. Key: "YYYY-MM-DD". */
        val albumDays = HashMap<String, DayStats>()
        var earliest: String? = null

        fun add(bucket: StoredBucket) {
            bucket.tracks.forEach { entry ->
                tracks.merge(entry.id, entry.copy()) { a, b -> a.also { it.absorb(b) } }
            }
            bucket.artists.forEach { entry ->
                val lead = entry.copy(name = primaryArtist(entry.name) ?: entry.name)
                artists.merge(lead.name.lowercase(Locale.ROOT), lead) { a, b -> a.also { it.absorb(b) } }
            }
            bucket.albums.forEach { entry ->
                val key = albumKey(entry.id, entry.name, entry.sub.orEmpty())
                albums.merge(key, entry.copy()) { a, b -> a.also { it.absorb(b) } }
            }
            repeat(24) { hours[it] += bucket.hours.getOrElse(it) { 0L } }
            bucket.days.forEach { (day, ms) ->
                val date = "${bucket.month}-%02d".format(day)
                days[date] = (days[date] ?: 0L) + ms
            }
            if (earliest == null || bucket.month < earliest!!) earliest = bucket.month
        }

        /** Add all day-level sub-buckets for weekly queries. */
        fun addDaySubs(bucket: StoredBucket) {
            bucket.trackDays?.forEach { (dateStr, stats) ->
                trackDays.merge(dateStr, stats) { a, b ->
                    DayStats(a.ms + b.ms, a.plays + b.plays, maxOf(a.lastPlayedAt, b.lastPlayedAt))
                }
            }
            bucket.artistDays?.forEach { (dateStr, stats) ->
                artistDays.merge(dateStr, stats) { a, b ->
                    DayStats(a.ms + b.ms, a.plays + b.plays, maxOf(a.lastPlayedAt, b.lastPlayedAt))
                }
            }
            bucket.albumDays?.forEach { (dateStr, stats) ->
                albumDays.merge(dateStr, stats) { a, b ->
                    DayStats(a.ms + b.ms, a.plays + b.plays, maxOf(a.lastPlayedAt, b.lastPlayedAt))
                }
            }
        }

        /** Add only the days that fall within [range], keyed as "YYYY-MM-DD". */
        fun add(bucket: StoredBucket, range: Pair<LocalDate, LocalDate>) {
            // Merge entity-level data (tracks/artists/albums) so weekRange() can read them.
            bucket.tracks.forEach { entry ->
                tracks.merge(entry.id, entry.copy()) { a, b -> a.also { it.absorb(b) } }
            }
            bucket.artists.forEach { entry ->
                val lead = entry.copy(name = primaryArtist(entry.name) ?: entry.name)
                artists.merge(lead.name.lowercase(Locale.ROOT), lead) { a, b -> a.also { it.absorb(b) } }
            }
            bucket.albums.forEach { entry ->
                val key = albumKey(entry.id, entry.name, entry.sub.orEmpty())
                albums.merge(key, entry.copy()) { a, b -> a.also { it.absorb(b) } }
            }
            // Merge day-level sub-buckets for the flat days map and cross-month totals.
            addDaySubs(bucket)
            bucket.days.forEach { (day, ms) ->
                val candidate = "${bucket.month}-%02d".format(day)
                val date = runCatching { LocalDate.parse(candidate.replace("-", "/")) }.getOrNull()
                    ?: return@forEach
                if (date >= range.first && date <= range.second) {
                    days[candidate] = (days[candidate] ?: 0L) + ms
                }
            }
        }

        fun toSummary(period: ReplayPeriod, today: LocalDate): ReplaySummary {
            // For weekly mode, compute per-entity totals from day-level sub-buckets.
            val weekRange = if (period.needsDayFilter()) period.range(today) else null

            val rankedSongs = if (weekRange != null) {
                tracks.values
                    .mapNotNull { entry ->
                        val (ms, plays) = entry.weekRange(weekRange)
                        if (ms > 0) entry to (ms to plays) else null
                    }
                    .sortedWith(compareByDescending<Pair<TrackEntry, Pair<Long, Int>>> { it.second.first }
                        .thenByDescending { it.second.second })
                    .map { (entry, msPlays) ->
                        val (ms, plays) = msPlays
                        RankedSong(
                            song = Song(
                                videoId = entry.id,
                                title = entry.title,
                                artist = entry.artist,
                                thumbnailUrl = entry.art,
                                durationText = entry.durationText,
                                releaseYear = entry.releaseYear,
                                artistId = entry.artistId,
                                albumId = entry.albumId,
                                albumName = entry.album,
                                isVideo = entry.isVideo,
                                isVideoOrigin = entry.isVideoOrigin,
                                localUri = entry.localUri,
                                localPath = entry.localPath,
                                localDateAddedSeconds = entry.localDateAddedSeconds,
                                localDateModifiedSeconds = entry.localDateModifiedSeconds,
                                sourceQuality = entry.sourceQuality,
                                sourceHiRes = entry.sourceHiRes,
                                isExplicit = entry.isExplicit,
                                downloadFormat = entry.downloadFormat,
                                trackNumber = entry.trackNumber,
                                isPodcastEpisode = entry.isPodcastEpisode,
                            ),
                            ms = ms,
                            plays = plays,
                            lastPlayedAt = entry.last,
                        )
                    }
            } else {
                tracks.values
                    .sortedWith(compareByDescending<TrackEntry> { it.ms }.thenByDescending { it.plays })
                    .map {
                        RankedSong(
                            song = Song(
                                videoId = it.id,
                                title = it.title,
                                artist = it.artist,
                                thumbnailUrl = it.art,
                                durationText = it.durationText,
                                releaseYear = it.releaseYear,
                                artistId = it.artistId,
                                albumId = it.albumId,
                                albumName = it.album,
                                isVideo = it.isVideo,
                                isVideoOrigin = it.isVideoOrigin,
                                localUri = it.localUri,
                                localPath = it.localPath,
                                localDateAddedSeconds = it.localDateAddedSeconds,
                                localDateModifiedSeconds = it.localDateModifiedSeconds,
                                sourceQuality = it.sourceQuality,
                                sourceHiRes = it.sourceHiRes,
                                isExplicit = it.isExplicit,
                                downloadFormat = it.downloadFormat,
                                trackNumber = it.trackNumber,
                                isPodcastEpisode = it.isPodcastEpisode,
                            ),
                            ms = it.ms,
                            plays = it.plays,
                            lastPlayedAt = it.last,
                        )
                    }
            }

            // The artist's own picture and page where one has been found, and
            // the track's sleeve where one hasn't -- see [ArtistFacts]. Resolved
            // here rather than stored in the bucket because it is a fact about
            // the artist, not about the evening they were played on: written
            // into every month it would freeze at whatever was known the first
            // time they came up, and be missing from every month before that.
            val rankedArtists = if (weekRange != null) {
                artists.values
                    .mapNotNull { entry ->
                        val (ms, plays) = entry.weekRange(weekRange)
                        if (ms > 0) entry to (ms to plays) else null
                    }
                    .sortedWith(compareByDescending<Pair<NameEntry, Pair<Long, Int>>> { it.second.first }
                        .thenByDescending { it.second.second })
                    .map { (entry, msPlays) ->
                        val (ms, plays) = msPlays
                        RankedEntry(
                            title = entry.name,
                            subtitle = entry.sub,
                            artworkUrl = ArtistFacts.imageFor(entry.name) ?: entry.art,
                            browseId = entry.id ?: ArtistFacts.browseIdFor(entry.name),
                            ms = ms,
                            plays = plays,
                        )
                    }
            } else {
                artists.values
                    .sortedWith(compareByDescending<NameEntry> { it.ms }.thenByDescending { it.plays })
                    .map {
                        RankedEntry(
                            title = it.name,
                            subtitle = it.sub,
                            artworkUrl = ArtistFacts.imageFor(it.name) ?: it.art,
                            browseId = it.id ?: ArtistFacts.browseIdFor(it.name),
                            ms = it.ms,
                            plays = it.plays,
                        )
                    }
            }

            val rankedAlbums = if (weekRange != null) {
                albums.values
                    .mapNotNull { entry ->
                        val (ms, plays) = entry.weekRange(weekRange)
                        if (ms > 0) entry to (ms to plays) else null
                    }
                    .sortedWith(compareByDescending<Pair<NameEntry, Pair<Long, Int>>> { it.second.first }
                        .thenByDescending { it.second.second })
                    .map { (entry, msPlays) ->
                        val (ms, plays) = msPlays
                        RankedEntry(entry.name, entry.sub, entry.art, entry.id, ms, plays)
                    }
            } else {
                albums.values
                    .sortedWith(compareByDescending<NameEntry> { it.ms }.thenByDescending { it.plays })
                    .map { RankedEntry(it.name, it.sub, it.art, it.id, it.ms, it.plays) }
            }

            // Genres are derived rather than stored — see [ArtistFacts]. An
            // artist with no tag yet simply doesn't vote, which is why this can
            // be an empty list on a page whose other charts are full.
            val genreMs = LinkedHashMap<String, Long>()
            val genrePlays = LinkedHashMap<String, Int>()
            val genreArt = LinkedHashMap<String, String?>()
            rankedArtists.forEach { artist ->
                ArtistFacts.genresFor(artist.title).forEach { genre ->
                    genreMs[genre] = (genreMs[genre] ?: 0L) + artist.ms
                    genrePlays[genre] = (genrePlays[genre] ?: 0) + artist.plays
                    if (genreArt[genre] == null) genreArt[genre] = artist.artworkUrl
                }
            }
            // Anything still missing a picture is asked about now, so opening
            // the page is a second way for these to fill in — the first being
            // playing the music, which is no help to someone who has just
            // installed a build that started collecting them.
            rankedArtists.take(ARTISTS_TO_RESOLVE)
                .filter { it.artworkUrl == null || it.browseId == null }
                .forEach { ArtistFacts.noticed(it.title) }

            val rankedGenres = genreMs.entries
                .sortedByDescending { it.value }
                .map {
                    RankedEntry(
                        title = it.key,
                        subtitle = null,
                        artworkUrl = genreArt[it.key],
                        browseId = null,
                        ms = it.value,
                        plays = genrePlays[it.key] ?: 0,
                    )
                }

            val busiest = days.entries.maxByOrNull { it.value }
            return ReplaySummary(
                period = period,
                label = period.label(today),
                totalMs = rankedSongs.sumOf { it.ms },
                totalPlays = rankedSongs.sumOf { it.plays },
                songs = rankedSongs,
                artists = rankedArtists,
                albums = rankedAlbums,
                genres = rankedGenres,
                hourOfDay = hours.toList(),
                busiestDay = busiest?.key,
                busiestDayMs = busiest?.value ?: 0L,
                distinctSongs = rankedSongs.size,
                distinctArtists = rankedArtists.size,
                distinctAlbums = rankedAlbums.size,
                since = earliest,
            )
        }
    }

    /**
     * How an album is filed: uses [albumId] as the primary key when available
     * (stable across different artist-credit strings), falling back to name+artist
     * for local files that have no ID.
     *
     * Joined on a NUL rather than a space, because that is the one character
     * neither half can contain: with a space, "Greatest Hits" by "Vol 2" and
     * "Greatest Hits Vol" by "2" are the same key. Contrived, but the class of
     * bug is not, and a separator that cannot collide costs nothing.
     *
     * Concatenated rather than interpolated so the separator is visible in the
     * source — a NUL inside a template string is an invisible character in the
     * middle of a line, which is exactly how this file spent a while being
     * treated as a binary by every tool that looked at it.
     */
    private fun albumKey(name: String, artist: String): String =
        name.lowercase(Locale.ROOT) + ALBUM_KEY_SEPARATOR + artist.lowercase(Locale.ROOT)

    /** @see albumKey(albumId, name, artist) — overload for keyed lookups. */
    private fun albumKey(albumId: String?, name: String, artist: String): String =
        albumId?.let { it } ?: albumKey(name, artist)

    /** @see albumKey */
    private val ALBUM_KEY_SEPARATOR = Char(UNIT_SEPARATOR).toString()

    /**
     * ASCII 0x1F, which exists for exactly this and cannot occur in a title.
     *
     * Built from its code point rather than written as an escape: a control
     * character spelt out in a string literal is an invisible byte in the
     * middle of a line, and this file spent a while being treated as a binary
     * by every tool that looked at it because of one.
     */
    private const val UNIT_SEPARATOR = 31

    /**
     * The people named on a track's credit.
     *
     * Split conservatively, and on punctuation rather than on words: `,`, `&`,
     * `x` and the feature markers are how every catalogue this app reads joins
     * two artists, while " and " and " with " are as often part of a band's
     * actual name — "Florence and the Machine", "Nick Cave and the Bad Seeds" —
     * so they are left alone. A name is still split wrongly now and then
     * ("Simon & Garfunkel"), which costs one duplicated chart row; not splitting
     * at all costs a row for every collaboration anyone has ever recorded.
     */
    fun primaryArtist(credit: String): String? {
        lastCredit?.let { (raw, name) -> if (raw == credit) return name }
        val name = credit.split(CREDIT_SEPARATORS)
            .firstOrNull { it.isNotBlank() }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        // Memoised on the last credit seen, because the caller is the playback
        // sampler: it asks about the same string a dozen times a minute for as
        // long as a track is playing, and a regex split per tick is work with a
        // known answer.
        lastCredit = credit to name
        return name
    }

    @Volatile
    private var lastCredit: Pair<String, String?>? = null

    private val CREDIT_SEPARATORS = Regex(
        """\s*,\s*|\s+&\s+|\s+x\s+|\s+feat\.?\s+|\s+ft\.?\s+|\s+featuring\s+""",
        RegexOption.IGNORE_CASE,
    )

    private const val TAG = "BitChordListening"
    private const val DIRECTORY = "listening"

    /** How far down the artist chart a page opening will send lookups for. */
    private const val ARTISTS_TO_RESOLVE = 15

    /** Three years, which is longer than "all time" means to most people. */
    private const val KEEP_MONTHS = 36

    /**
     * Per-month caps. Generous enough that nobody reaches them by listening,
     * tight enough that a bucket stays well under a hundred kilobytes.
     */
    private const val MAX_TRACKS = 600
    private const val MAX_NAMES = 400
}

/**
 * Keeps the exact bytes of a bucket that cannot be decoded. The digest makes
 * repeated reads idempotent while allowing a different damaged revision to be
 * preserved separately. Writes are staged and renamed so a partial copy is
 * never mistaken for a recovery snapshot.
 */
internal fun preserveUnreadableBucket(source: File, recoveryDirectory: File): Boolean {
    return runCatching {
        if (!source.isFile) error("Listening bucket is not a regular file")
        val bytes = source.readBytes()
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { byte -> "%02x".format(Locale.ROOT, byte.toInt() and 0xff) }
        if (!recoveryDirectory.exists()) {
            check(recoveryDirectory.mkdirs() || recoveryDirectory.isDirectory) {
                "Could not create listening recovery directory"
            }
        }
        val recovered = File(recoveryDirectory, "${source.name}.$digest.corrupt")
        if (!recovered.exists()) {
            val temporary = File(recoveryDirectory, "${recovered.name}.tmp")
            try {
                temporary.writeBytes(bytes)
                check(temporary.renameTo(recovered) || recovered.exists()) {
                    "Could not commit listening recovery snapshot"
                }
            } finally {
                if (temporary.exists()) temporary.delete()
            }
        }
        check(recovered.readBytes().contentEquals(bytes)) {
            "Listening recovery snapshot did not match the damaged source"
        }
        true
    }.getOrDefault(false)
}

/** Daily-level listening for a single track or artist. */
@Serializable
public data class DayStats(
    var ms: Long = 0L,
    var plays: Int = 0,
    /** Epoch milliseconds of this entity's most recent playback on this date. */
    var lastPlayedAt: Long = 0L,
)

/** One track's totals inside a bucket. */
@Serializable
data class TrackEntry(
    val id: String,
    val title: String = "",
    val artist: String = "",
    var album: String? = null,
    var albumId: String? = null,
    var artistId: String? = null,
    var art: String? = null,
    var durationText: String? = null,
    var releaseYear: Int? = null,
    var localUri: String? = null,
    var localPath: String? = null,
    var localDateAddedSeconds: Long? = null,
    var localDateModifiedSeconds: Long? = null,
    var isVideo: Boolean = false,
    var isVideoOrigin: Boolean = false,
    var sourceQuality: String? = null,
    var sourceHiRes: Boolean = false,
    var isExplicit: Boolean? = null,
    var downloadFormat: String? = null,
    var trackNumber: Int? = null,
    var isPodcastEpisode: Boolean = false,
    var ms: Long = 0L,
    var plays: Int = 0,
    var last: Long = 0L,
    /** Per-day breakdown for weekly queries. Key: "YYYY-MM-DD". */
    var days: MutableMap<String, DayStats> = mutableMapOf(),
) {
    fun absorb(other: TrackEntry) {
        ms += other.ms
        plays += other.plays
        last = maxOf(last, other.last)
        if (album == null) album = other.album
        if (albumId == null) albumId = other.albumId
        if (artistId == null) artistId = other.artistId
        if (art == null) art = other.art
        if (durationText == null) durationText = other.durationText
        if (releaseYear == null) releaseYear = other.releaseYear
        if (localUri == null) localUri = other.localUri
        if (localPath == null) localPath = other.localPath
        if (localDateAddedSeconds == null) localDateAddedSeconds = other.localDateAddedSeconds
        if (localDateModifiedSeconds == null) localDateModifiedSeconds = other.localDateModifiedSeconds
        isVideo = isVideo || other.isVideo
        isVideoOrigin = isVideoOrigin || other.isVideoOrigin
        if (sourceQuality == null) sourceQuality = other.sourceQuality
        sourceHiRes = sourceHiRes || other.sourceHiRes
        if (other.isExplicit != null) isExplicit = other.isExplicit
        if (other.downloadFormat != null) downloadFormat = other.downloadFormat
        if (other.trackNumber != null) trackNumber = other.trackNumber
        isPodcastEpisode = isPodcastEpisode || other.isPodcastEpisode
        // Merge per-day sub-buckets.
        if (other.days.isNotEmpty()) {
            other.days.forEach { (dateKey, stats) ->
                days.computeIfAbsent(dateKey) { DayStats() }.also { existing ->
                    existing.ms += stats.ms
                    existing.plays += stats.plays
                    existing.lastPlayedAt = maxOf(existing.lastPlayedAt, stats.lastPlayedAt)
                }
            }
        }
    }

    /** Sum ms/plays for days that fall within [range]. Falls back to full totals if .days is empty. */
    fun weekRange(range: Pair<LocalDate, LocalDate>): Pair<Long, Int> {
        var totalMs = 0L
        var totalPlays = 0
        if (days.isNotEmpty()) {
            for ((dateStr, stats) in days) {
                val date = runCatching { LocalDate.parse(dateStr) }.getOrNull() ?: continue
                if (date >= range.first && date <= range.second) {
                    totalMs += stats.ms
                    totalPlays += stats.plays
                }
            }
        } else {
            // Legacy data: .days was never populated — use overall totals.
            return ms to plays
        }
        return totalMs to totalPlays
    }
}

/**
 * One artist's or album's totals.
 *
 * [key] is the map key it was stored under. Written for a reader's benefit and
 * for anything downstream of an export; it is deliberately *not* read back.
 *
 * Reading it was the original design, on the reasoning that a stored key cannot
 * be spelt differently by a later build. What that actually buys is the
 * opposite: an entry keyed by an older build keeps its old key forever, so the
 * same artist ends up in two rows the moment the spelling changes and there is
 * no way back. Recomputing on load means a change heals itself — see
 * [OpenBucket.of] and the merge it does on the way in.
 */
@Serializable
data class NameEntry(
    val name: String = "",
    val sub: String? = null,
    var art: String? = null,
    var id: String? = null,
    var ms: Long = 0L,
    var plays: Int = 0,
    val key: String? = null,
    /** Per-day breakdown for weekly queries. Key: "YYYY-MM-DD". */
    var days: MutableMap<String, DayStats> = mutableMapOf(),
) {
    fun absorb(other: NameEntry) {
        ms += other.ms
        plays += other.plays
        if (art == null) art = other.art
        if (id == null) id = other.id
        // Merge per-day sub-buckets.
        if (other.days.isNotEmpty()) {
            other.days.forEach { (dateKey, stats) ->
                days.computeIfAbsent(dateKey) { DayStats() }.also { existing ->
                    existing.ms += stats.ms
                    existing.plays += stats.plays
                    existing.lastPlayedAt = maxOf(existing.lastPlayedAt, stats.lastPlayedAt)
                }
            }
        }
    }

    /** Sum ms/plays for days that fall within [range]. Falls back to full totals if .days is empty. */
    fun weekRange(range: Pair<LocalDate, LocalDate>): Pair<Long, Int> {
        var totalMs = 0L
        var totalPlays = 0
        if (days.isNotEmpty()) {
            for ((dateStr, stats) in days) {
                val date = runCatching { LocalDate.parse(dateStr) }.getOrNull() ?: continue
                if (date >= range.first && date <= range.second) {
                    totalMs += stats.ms
                    totalPlays += stats.plays
                }
            }
        } else {
            // Legacy data: .days was never populated — use overall totals.
            return ms to plays
        }
        return totalMs to totalPlays
    }
}

/** One calendar month on disk. */
@Serializable
data class StoredBucket(
    val version: Int = 1,
    val month: String,
    val tracks: List<TrackEntry> = emptyList(),
    val artists: List<NameEntry> = emptyList(),
    val albums: List<NameEntry> = emptyList(),
    /** Milliseconds played per hour of the day, 0..23. */
    val hours: List<Long> = List(24) { 0L },
    /** Milliseconds played per day of the month. */
    val days: Map<Int, Long> = emptyMap(),
    /** Per-day sub-buckets for tracks. Key: "YYYY-MM-DD". */
    val trackDays: Map<String, DayStats>? = null,
    /** Per-day sub-buckets for artists. Key: "YYYY-MM-DD". */
    val artistDays: Map<String, DayStats>? = null,
    /** Per-day sub-buckets for albums. Key: "YYYY-MM-DD". */
    val albumDays: Map<String, DayStats>? = null,
)

/** A row on one of the four charts. */
data class RankedEntry(
    val title: String,
    val subtitle: String?,
    val artworkUrl: String?,
    val browseId: String?,
    val ms: Long,
    val plays: Int,
)

/** A song row, which keeps the whole [Song] so tapping it can play it. */
data class RankedSong(
    val song: Song,
    val ms: Long,
    val plays: Int,
    /** Epoch milliseconds of the most recent real playback sample. */
    val lastPlayedAt: Long = 0L,
)


/** One date in the local listening timeline. */
data class RecentListeningDay(
    val date: LocalDate,
    val songs: List<RankedSong>,
    /** True when the date is the track's last-played date, used for legacy data without day buckets. */
    val hasLegacyLastPlayedEntries: Boolean = false,
)

/** An artist inferred from the most recently played tracks on this device. */
data class RecentListeningArtist(
    val name: String,
    val browseId: String?,
    val artworkUrl: String?,
    val trackCount: Int,
    val totalPlays: Int,
    val lastPlayedAt: Long,
)

/** The compact data needed by the Baru Diputar screen. */
data class RecentListeningHistory(
    val days: List<RecentListeningDay>,
    val artists: List<RecentListeningArtist>,
)

/**
 * Builds dated history while keeping pre-day-bucket records useful.
 *
 * New records use their exact per-day listening aggregates. Older records only
 * kept a last-played timestamp, so they are shown on that date with a single
 * "last played" entry — never with their all-time play count or duration
 * falsely attributed to that day.
 */
internal fun buildRecentListeningDays(
    tracks: Collection<TrackEntry>,
    maxDays: Int = 90,
    zoneId: ZoneId = ZoneId.systemDefault(),
): List<RecentListeningDay> {
    val songsByDate = HashMap<LocalDate, MutableList<RankedSong>>()
    val legacyDates = HashSet<LocalDate>()

    tracks.forEach { entry ->
        val datedStats = entry.days.entries.mapNotNull { (dateKey, stats) ->
            val date = runCatching { LocalDate.parse(dateKey) }.getOrNull() ?: return@mapNotNull null
            if (stats.ms <= 0L && stats.plays <= 0) return@mapNotNull null
            date to stats
        }

        if (datedStats.isNotEmpty()) {
            datedStats.forEach { (date, stats) ->
                songsByDate.getOrPut(date) { mutableListOf() } += RankedSong(
                    song = entry.toListeningSong(),
                    ms = stats.ms,
                    plays = stats.plays,
                    lastPlayedAt = stats.lastPlayedAt.takeIf { it > 0L }
                        ?: entry.last.takeIf {
                            it > 0L && Instant.ofEpochMilli(it).atZone(zoneId).toLocalDate() == date
                        }
                        ?: 0L,
                )
            }
        } else if (entry.last > 0L) {
            // Legacy buckets did not retain a per-day history. Their last-played
            // timestamp is still real, but their lifetime totals are not a
            // truthful daily count or duration.
            val date = Instant.ofEpochMilli(entry.last).atZone(zoneId).toLocalDate()
            songsByDate.getOrPut(date) { mutableListOf() } += RankedSong(
                song = entry.toListeningSong(),
                ms = 0L,
                plays = 1,
                lastPlayedAt = entry.last,
            )
            legacyDates += date
        }
    }

    return songsByDate.entries
        .sortedByDescending { it.key }
        .take(maxDays.coerceIn(1, 365))
        .mapNotNull { (date, songs) ->
            val sortedSongs = songs.sortedWith(
                compareByDescending<RankedSong> { it.lastPlayedAt }
                    .thenByDescending { it.plays }
                    .thenByDescending { it.ms }
                    .thenBy { it.song.title.lowercase(Locale.ROOT) },
            )
            sortedSongs.takeIf { it.isNotEmpty() }?.let {
                RecentListeningDay(
                    date = date,
                    songs = it,
                    hasLegacyLastPlayedEntries = date in legacyDates,
                )
            }
        }
}

private fun TrackEntry.toListeningSong(): Song = Song(
    videoId = id,
    title = title,
    artist = artist,
    thumbnailUrl = art,
    durationText = durationText,
    releaseYear = releaseYear,
    artistId = artistId,
    albumId = albumId,
    albumName = album,
    isVideo = isVideo,
    isVideoOrigin = isVideoOrigin,
    localUri = localUri,
    localPath = localPath,
    localDateAddedSeconds = localDateAddedSeconds,
    localDateModifiedSeconds = localDateModifiedSeconds,
    sourceQuality = sourceQuality,
    sourceHiRes = sourceHiRes,
    isExplicit = isExplicit,
    downloadFormat = downloadFormat,
    trackNumber = trackNumber,
    isPodcastEpisode = isPodcastEpisode,
)

/** One calendar year, ready for the Replay year story. */
data class ReplayYearData(
    val year: Int,
    val summary: ReplaySummary,
    /** Milliseconds listened per day, keyed as YYYY-MM-DD. */
    val dayMs: Map<String, Long>,
    /** Each month's top song and month-wide listening totals, oldest month first. */
    val monthTops: List<ReplayMonthTop>,
    /** The track played most on the busiest day, when day-level data is available. */
    val busiestDaySong: Song?,
) {
    /** The month with the most listening time, when at least one month has data. */
    val busiestMonth: ReplayMonthTop? get() = monthTops.maxByOrNull { it.totalMs }
}

/** One month's leading song and the month-wide listening totals. */
data class ReplayMonthTop(
    val month: YearMonth,
    val song: RankedSong,
    val totalMs: Long = song.ms,
    val totalPlays: Int = song.plays,
)

/** How far back a Replay reaches. */
enum class ReplayPeriod(val chip: String) {
    THIS_WEEK("This week"),
    THIS_MONTH("This month"),
    THIS_YEAR("This year"),
    ALL_TIME("All time"),
    ;

    /** The inclusive date range this period covers. Null for ALL_TIME. */
    fun range(today: LocalDate): Pair<LocalDate, LocalDate>? = when (this) {
        THIS_WEEK -> {
            val start = today.with(java.time.DayOfWeek.MONDAY)
            start to today
        }
        THIS_MONTH -> {
            val ym = YearMonth.from(today)
            ym.atDay(1) to ym.atEndOfMonth()
        }
        THIS_YEAR -> LocalDate.of(today.year, 1, 1) to LocalDate.of(today.year, 12, 31)
        ALL_TIME -> null
    }

    fun covers(month: YearMonth, today: LocalDate): Boolean = when (this) {
        THIS_WEEK -> {
            val range = month.atDay(1)..month.atEndOfMonth()
            val weekStart = today.with(java.time.DayOfWeek.MONDAY)
            val weekEnd = today
            !(weekEnd < range.start || weekStart > range.endInclusive)
        }
        THIS_MONTH -> month == YearMonth.from(today)
        THIS_YEAR -> month.year == today.year
        ALL_TIME -> true
    }

    /** Whether this period needs day-level filtering (week spans potentially multiple months). */
    fun needsDayFilter(): Boolean = this == THIS_WEEK

    fun label(today: LocalDate): String = when (this) {
        THIS_WEEK -> "This week"
        THIS_MONTH -> YearMonth.from(today).month.name.lowercase(Locale.ROOT)
            .replaceFirstChar { it.uppercase(Locale.ROOT) } + " ${today.year}"
        THIS_YEAR -> today.year.toString()
        ALL_TIME -> "All time"
    }
}

/**
 * Everything the Replay page and the stories draw, worked out once.
 *
 * Deliberately a plain value with the charts already sorted: the stories flip
 * between eight views of the same numbers, and recomputing a ranking per page
 * would put a sort on the swipe.
 */
data class ReplaySummary(
    val period: ReplayPeriod,
    val label: String,
    val totalMs: Long,
    val totalPlays: Int,
    val songs: List<RankedSong>,
    val artists: List<RankedEntry>,
    val albums: List<RankedEntry>,
    val genres: List<RankedEntry>,
    val hourOfDay: List<Long>,
    /** `YYYY-MM-DD` of the day with the most listening, or null. */
    val busiestDay: String?,
    val busiestDayMs: Long,
    val distinctSongs: Int,
    val distinctArtists: Int,
    val distinctAlbums: Int,
    /** The earliest month with anything in it, `YYYY-MM`. */
    val since: String?,
) {
    val minutes: Long get() = totalMs / 60_000
    val hours: Long get() = totalMs / 3_600_000

    /**
     * Whether there is anything at all to draw.
     *
     * One track is enough. There was a minimum here — five minutes, on the
     * reasoning that a chart of two songs is not a chart — and it was wrong in
     * the only way that matters: someone who has just played a couple of songs
     * and gone looking for the page they heard about is told they have not
     * listened to anything, which is both untrue and indistinguishable from the
     * feature being broken. A small Replay is a small Replay, and it grows.
     */
    val isEmpty: Boolean get() = songs.isEmpty()

    /** The hour of the day with the most listening, or null if nothing was. */
    val peakHour: Int? get() = hourOfDay.withIndex()
        .filter { it.value > 0 }
        .maxByOrNull { it.value }
        ?.index
}
