package com.music.bitchord.ui.player

import android.content.Context
import android.net.Uri
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.canvas.CanvasArtwork
import com.music.bitchord.data.canvas.CanvasRepository
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.lyrics.CommunityTtmlLyricsApi
import com.music.bitchord.data.lyrics.CommunityTtmlLyricsStore
import com.music.bitchord.data.lyrics.CustomLyrics
import com.music.bitchord.data.lyrics.CustomLyricsStore
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsTranslation
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.LastPlayerScreen
import com.music.bitchord.data.settings.LyricsBackgroundMode
import com.music.bitchord.ui.performance.DevicePerformanceProfile
import com.music.bitchord.playback.MusicOnlyPlayback
import com.music.bitchord.playback.AudioOutputStatus
import com.music.bitchord.playback.AudioRouting
import com.music.bitchord.playback.AutoMixVisualFeed
import com.music.bitchord.playback.audio.bitperfect.BitPerfectOutput
import com.music.bitchord.playback.audio.bitperfect.DacVolume
import com.music.bitchord.playback.cast.CastController
import com.music.bitchord.ui.components.backdrop.backdrops.SnapshotBackdrop
import com.music.bitchord.ui.components.backdrop.backdrops.rememberSnapshotBackdrop
import com.music.bitchord.ui.components.backdrop.backdrops.snapshotBackdropSource
import com.music.bitchord.ui.components.isGlassSupported
import com.music.bitchord.ui.components.menuBackdropFrost
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The phone's answers to [PlayerHost]: AppSettings, the Media3 Canvas decoder,
 * AudioRouting and the music stream's volume, the party, and the lyric
 * translation endpoint — each exactly what the player read directly before it
 * moved into the shared module.
 */
class AndroidPlayerHost(context: Context) : PlayerHost {
    private val lyricsAutoSyncEngine by lazy(LazyThreadSafetyMode.NONE) {
        com.music.bitchord.playback.audio.LyricsAutoSyncEngine(
            saveOffset = AppSettings::setSongLyricsOffsetMs,
        )
    }

    override val lyricsAutoSync get() = lyricsAutoSyncEngine.state

    override fun startLyricsAutoSync(
        songId: String,
        lines: List<LyricLine>,
        isPlaying: () -> Boolean,
        currentPositionMs: () -> Long,
        previousOffsetMs: Int,
    ) {
        lyricsAutoSyncEngine.start(songId, lines, isPlaying, currentPositionMs, previousOffsetMs)
    }

    override fun cancelLyricsAutoSync() {
        lyricsAutoSyncEngine.cancel()
    }

    private val app = context.applicationContext
    private val devicePerformanceProfile by lazy { DevicePerformanceProfile.detect(app) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val main = Handler(Looper.getMainLooper())

    override val autoMixVisualState get() = AutoMixVisualFeed.state

    override fun onAutoMixScrubIntent() = AutoMixVisualFeed.cancel()

    @Composable
    override fun autoMixIncomingReveal(
        eased: () -> Float,
        reducedMotion: () -> Boolean,
        generation: Long,
        blur: Boolean,
    ): Modifier = androidAutoMixIncomingReveal(eased, reducedMotion, generation, blur)

    override val supportsAutoMixCanvas: Boolean get() = true


    override val settings: PlayerSettingsSource = object : PlayerSettingsSource {
        override val animatedCanvas get() = AppSettings.animatedCanvas
        override val audioQualityCellular get() = AppSettings.audioQualityCellular
        override val audioQualityWifi get() = AppSettings.audioQualityWifi
        override val canvasOverCellular get() = AppSettings.canvasOverCellular
        override val fullBleedArtwork get() = AppSettings.fullBleedArtwork
        override val showTotalDuration get() = AppSettings.showTotalDuration
        override val hideSongStatus get() = AppSettings.hideSongStatus
        override val hideLyricsPreview get() = AppSettings.hideLyricsPreview
        override val showQueueHistory get() = AppSettings.showQueueHistory
        override val hideVolumeBar get() = AppSettings.hideVolumeBar
        override val hideStatusBar get() = AppSettings.hideStatusBarInPlayer
        override val lastPlayerScreen get() = AppSettings.lastPlayerScreen
        override val playerTheme get() = AppSettings.playerTheme
        override val lyricsBlur get() = AppSettings.lyricsBlur
        override val lyricsBackgroundMode get() = AppSettings.lyricsBackgroundMode
        override val lyricsBackgroundBlurPx get() = AppSettings.lyricsBackgroundBlurPx
        override val lyricsOffsetMs get() = AppSettings.lyricsOffsetMs
        override val songLyricsOffsets get() = AppSettings.songLyricsOffsets
        override val lyricsSourceOrder get() = AppSettings.lyricsSourceOrder
        override val meteredConnection get() = AppSettings.meteredConnection
        override val preferUsbDac get() = AppSettings.preferUsbDac
        override val prioritizeSpotifyCanvas get() = AppSettings.prioritizeSpotifyCanvas
        override val reduceAnimation get() = AppSettings.reduceAnimation
        override val reduceDynamicBlur get() = AppSettings.reduceDynamicBlur
        override val disableBlendEffects get() = AppSettings.disableBlendEffects
        override val showNerdStats get() = AppSettings.showNerdStats
        override val showListenTogetherButton get() = AppSettings.showListenTogetherButton
        override val smartAnalysis get() = AppSettings.smartAnalysis
        override val automixDetail get() = AppSettings.automixDetail
        override val smartFadeEnabled get() = AppSettings.smartFadeEnabled
        override val autoMixArtwork get() = AppSettings.autoMixArtwork
        override val smartMixInProgress get() = AppSettings.smartMixInProgress
        override val smartMixBlend get() = AppSettings.smartMixBlend
        override val smartMixView get() = AppSettings.smartMixView
        override val smartMixProgress get() = AppSettings.smartMixProgress
        override val smartMixPreview get() = AppSettings.smartMixPreview
        override val smartTransitionWindow get() = AppSettings.smartTransitionWindow
        override val spotifyCanvasAutoHide get() = AppSettings.spotifyCanvasAutoHide
        override val syncedLyrics get() = AppSettings.syncedLyrics
        override val translationLanguage get() = AppSettings.translationLanguage
        override val versionAlignmentInProgress get() = AppSettings.versionAlignmentInProgress

        override fun setLastPlayerScreen(value: LastPlayerScreen) = AppSettings.setLastPlayerScreen(value)
        override fun setLyricsOffsetMs(value: Int) = AppSettings.setLyricsOffsetMs(value)
        override fun setSongLyricsOffsetMs(videoId: String, value: Int) =
            AppSettings.setSongLyricsOffsetMs(videoId, value)
        override fun setLyricsBackgroundMode(value: LyricsBackgroundMode) = AppSettings.setLyricsBackgroundMode(value)
        override fun setLyricsBackgroundBlurPx(value: Int) = AppSettings.setLyricsBackgroundBlurPx(value)
        override fun setMixViewOpen(open: Boolean) {
            AppSettings.mixViewOpen.value = open
        }
    }

    // Low-memory devices keep the still cover and never resolve or stream a decorative Canvas.
    override fun cachedCanvas(song: Song): CanvasArtwork? =
        if (devicePerformanceProfile.disableDecorativeVideo) null else CanvasRepository.cached(song)

    override suspend fun canvasFor(song: Song): CanvasArtwork? =
        if (devicePerformanceProfile.disableDecorativeVideo) null else CanvasRepository.canvasFor(song)

    // Fullscreen lyrics is an intentional foreground video surface. Resolve
    // on demand even on Lite devices; normal decorative Canvas stays disabled.
    override fun cachedCanvasForFullscreenLyrics(song: Song): CanvasArtwork? =
        CanvasRepository.cached(song)

    override suspend fun canvasForFullscreenLyrics(song: Song): CanvasArtwork? =
        CanvasRepository.canvasFor(song)

    override suspend fun bestPartMs(song: Song): Long? =
        com.music.bitchord.ui.replay.year.BestParts.startFor(app, song)
            .takeIf { it.source != com.music.bitchord.ui.replay.year.BestPartStart.Source.FALLBACK }
            ?.startMs

    @Composable
    override fun CanvasVideo(spec: CanvasVideoSpec, modifier: Modifier) = AndroidCanvasVideo(spec, modifier)

    override val musicVideoSupported: Boolean get() = true

    @Composable
    override fun MusicVideo(videoId: String, fit: Boolean, onRenderedChanged: (Boolean) -> Unit, modifier: Modifier) =
        AndroidMusicVideo(videoId, fit, onRenderedChanged, modifier)

    override fun showsMusicVideoPicture(videoId: String): Boolean = MusicOnlyPlayback.showsPicture(videoId)

    override val musicVideoAspect: StateFlow<Float> get() = MusicVideoEngine.aspect

    override val musicVideoQuality: StateFlow<MusicVideoQualityUi> get() = MusicVideoEngine.quality

    override val musicVideoFailedId: StateFlow<String?> get() = MusicVideoEngine.failedVideoId

    override fun setMusicVideoQuality(height: Int?) = MusicVideoEngine.setQuality(height)

    @Composable
    override fun rememberRemoteArtworkUrl(song: Song?): String? =
        com.music.bitchord.ui.components.rememberRemoteArtworkUrl(song)

    // Lazy, all three: the player is not the first thing the process does, and
    // none of these objects should be woken for a launch that never opens it.
    override val volume: SystemVolume by lazy { CastAwareVolume(MusicStreamVolume(app), scope) }

    @Composable
    override fun rememberAudioOutputs(): List<AudioOutputDevice> {
        val outputs = rememberAndroidAudioOutputs()
        val cast by CastController.state.collectAsStateWithLifecycle()
        // While a Cast receiver is the speaker, no output of this phone is the one
        // playing, so none of its local outputs is marked active.
        return if (cast.casting) outputs.map { it.copy(isActive = false) } else outputs
    }

    @Composable
    override fun rememberOutputPicker(onOpen: () -> Unit): () -> Unit = rememberAndroidOutputPicker(onOpen)

    override fun selectAudioOutput(id: Int?) {
        // Picking an output of this phone is picking this phone: the receiver
        // is let go of, and the music carries on here if it was playing.
        if (CastController.state.value.casting) CastController.disconnect(resumeHere = true)
        AudioRouting.select(id)
    }

    override val outputFormat: StateFlow<OutputFormatUi> by lazy {
        combine(AudioOutputStatus.current, BitPerfectOutput.status) { status, bitPerfect ->
            status.toOutputFormat(bitPerfect)
        }.stateIn(
            scope,
            SharingStarted.Eagerly,
            AudioOutputStatus.current.value.toOutputFormat(BitPerfectOutput.status.value),
        )
    }

    override val party: StateFlow<PartyUi> by lazy {
        ListenTogether.state
            .map { it.toPartyUi() }
            .stateIn(scope, SharingStarted.Eagerly, ListenTogether.state.value.toPartyUi())
    }

    override suspend fun translateLyrics(
        trackId: String,
        lines: List<LyricLine>,
        targetLanguageTag: String,
    ): LyricsTranslationResult =
        when (val result = LyricsTranslation.translate(trackId, lines, targetLanguageTag)) {
            is LyricsTranslation.Result.Translated -> LyricsTranslationResult.Translated(result.lines)
            is LyricsTranslation.Result.SameLanguage -> LyricsTranslationResult.SameLanguage(result.language)
            LyricsTranslation.Result.Unavailable -> LyricsTranslationResult.Unavailable
        }

    override suspend fun romanizeLyrics(
        trackId: String,
        lines: List<LyricLine>,
        targetLanguageTag: String,
    ): LyricsRomanizationResult =
        when (val result = LyricsTranslation.romanize(trackId, lines, targetLanguageTag)) {
            is LyricsTranslation.RomanizationResult.Romanized -> LyricsRomanizationResult.Romanized(result.lines)
            LyricsTranslation.RomanizationResult.AlreadyRomanized -> LyricsRomanizationResult.AlreadyRomanized
            LyricsTranslation.RomanizationResult.Unavailable -> LyricsRomanizationResult.Unavailable
        }

    override fun showMessage(message: String) {
        main.post { Toast.makeText(app, message, Toast.LENGTH_SHORT).show() }
    }

    override val castState: StateFlow<CastUi> by lazy {
        CastController.ensureStarted(app)
        CastController.state
            .map { CastUi(supported = it.supported, connectedName = it.connectedName, connecting = it.connecting) }
            .stateIn(scope, SharingStarted.Eagerly, CastUi())
    }

    @Composable
    override fun LyricsTtmlImportAction(
        trackId: String,
        trackTitle: String,
        onImported: () -> Unit,
    ) {
        val context = LocalContext.current
        val pickerScope = rememberCoroutineScope()
        var importing by remember(trackId) { mutableStateOf(false) }
        var hasImported by remember(trackId) {
            mutableStateOf(CommunityTtmlLyricsStore.has(app.filesDir, trackId))
        }

        val documentPicker = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri != null) {
                pickerScope.launch {
                    importing = true
                    var importedTtml: String? = null
                    try {
                        importedTtml = withContext(Dispatchers.IO) {
                            val ttml = readCommunityTtml(context, uri) ?: return@withContext null
                            ttml.takeIf { CommunityTtmlLyricsStore.save(app.filesDir, trackId, it) }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        importedTtml = null
                    } finally {
                        importing = false
                    }

                    if (importedTtml != null) {
                        hasImported = true
                        onImported()
                        when (CommunityTtmlLyricsApi.uploadIfNeeded(context, trackId, trackTitle, importedTtml!!)) {
                            CommunityTtmlLyricsApi.UploadResult.SYNCED,
                            CommunityTtmlLyricsApi.UploadResult.ALREADY_PRESENT ->
                                showMessage(context.getString(R.string.ttml_imported_synced))
                            CommunityTtmlLyricsApi.UploadResult.PENDING_REVIEW ->
                                showMessage(context.getString(R.string.ttml_imported_pending_review))
                            CommunityTtmlLyricsApi.UploadResult.CONFLICT ->
                                showMessage(context.getString(R.string.ttml_saved_local_conflict))
                            CommunityTtmlLyricsApi.UploadResult.UNAVAILABLE ->
                                showMessage(context.getString(R.string.ttml_saved_local_unavailable))
                        }
                    } else {
                        showMessage(context.getString(R.string.ttml_invalid_file))
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color.White.copy(alpha = 0.075f))
                    .clickable(enabled = !importing) {
                        documentPicker.launch(arrayOf("*/*"))
                    }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.10f)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (importing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = Color.White,
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Text(
                            text = "TTML",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        )
                    }
                }
                Spacer(Modifier.width(13.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.ttml_import_title),
                        color = Color.White,
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                    Text(
                        text = stringResource(R.string.ttml_import_description),
                        color = Color.White.copy(alpha = 0.58f),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }

            if (hasImported) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = 0.045f))
                        .clickable(enabled = !importing) {
                            pickerScope.launch {
                                val removed = withContext(Dispatchers.IO) {
                                    CommunityTtmlLyricsStore.remove(app.filesDir, trackId)
                                }
                                if (removed) {
                                    hasImported = false
                                    showMessage(context.getString(R.string.ttml_removed, trackTitle))
                                    onImported()
                                } else {
                                    showMessage(context.getString(R.string.ttml_remove_failed))
                                }
                            }
                        }
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.ttml_remove_imported),
                        color = Color(0xFFFFB4AB),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }

    @Composable
    override fun LyricsCustomImportAction(
        trackId: String,
        trackTitle: String,
        onImported: () -> Unit,
    ) {
        val context = LocalContext.current
        val pickerScope = rememberCoroutineScope()
        var raw by remember(trackId) {
            mutableStateOf(CustomLyricsStore.readRaw(app.filesDir, trackId).orEmpty())
        }
        var draft by remember(trackId) { mutableStateOf(raw) }
        var importing by remember(trackId) { mutableStateOf(false) }
        var editing by remember(trackId) { mutableStateOf(false) }

        val documentPicker = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri != null) {
                pickerScope.launch {
                    importing = true
                    val imported = withContext(Dispatchers.IO) {
                        readCustomLyricsDocument(context, uri)
                    }
                    val saved = imported != null && withContext(Dispatchers.IO) {
                        CustomLyricsStore.save(app.filesDir, trackId, imported)
                    }
                    importing = false
                    if (saved && imported != null) {
                        raw = imported
                        draft = imported
                        onImported()
                        showMessage(context.getString(R.string.custom_lyrics_imported, trackTitle))
                    } else {
                        showMessage(context.getString(R.string.custom_lyrics_invalid_file))
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color.White.copy(alpha = 0.075f))
                    .clickable(enabled = !importing) { documentPicker.launch(arrayOf("*/*")) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.10f)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (importing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = Color.White,
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Text(
                            text = "LRC",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        )
                    }
                }
                Spacer(Modifier.width(13.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.custom_lyrics_import_title),
                        color = Color.White,
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                    Text(
                        text = stringResource(R.string.custom_lyrics_import_description),
                        color = Color.White.copy(alpha = 0.58f),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.045f))
                    .clickable(enabled = !importing) {
                        draft = raw
                        editing = true
                    }
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(if (raw.isBlank()) R.string.custom_lyrics_write else R.string.custom_lyrics_edit),
                    color = Color.White.copy(alpha = 0.88f),
                    style = MaterialTheme.typography.labelLarge,
                )
            }

            if (raw.isNotBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = 0.035f))
                        .clickable(enabled = !importing) {
                            pickerScope.launch {
                                val removed = withContext(Dispatchers.IO) {
                                    CustomLyricsStore.remove(app.filesDir, trackId)
                                }
                                if (removed) {
                                    raw = ""
                                    draft = ""
                                    onImported()
                                    showMessage(context.getString(R.string.custom_lyrics_removed, trackTitle))
                                } else {
                                    showMessage(context.getString(R.string.custom_lyrics_remove_failed))
                                }
                            }
                        }
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.custom_lyrics_remove),
                        color = Color(0xFFFFB4AB),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }

        if (editing) {
            AlertDialog(
                onDismissRequest = { editing = false },
                title = { Text(stringResource(R.string.custom_lyrics_edit_title)) },
                text = {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 180.dp, max = 360.dp),
                        minLines = 8,
                        maxLines = 14,
                        placeholder = { Text(stringResource(R.string.custom_lyrics_placeholder)) },
                    )
                },
                confirmButton = {
                    TextButton(
                        enabled = !importing,
                        onClick = {
                            pickerScope.launch {
                                importing = true
                                val saved = withContext(Dispatchers.IO) {
                                    CustomLyricsStore.save(app.filesDir, trackId, draft)
                                }
                                importing = false
                                if (saved) {
                                    raw = draft
                                    editing = false
                                    onImported()
                                    showMessage(context.getString(R.string.custom_lyrics_saved, trackTitle))
                                } else {
                                    showMessage(context.getString(R.string.custom_lyrics_invalid_text))
                                }
                            }
                        },
                    ) { Text(stringResource(R.string.save)) }
                },
                dismissButton = {
                    TextButton(onClick = { editing = false }) { Text(stringResource(R.string.cancel)) }
                },
            )
        }
    }

    @Composable
    override fun CastDialog(hazeState: HazeState, onDismiss: () -> Unit, fullscreen: Boolean) =
        com.music.bitchord.ui.components.CastDialog(hazeState = hazeState, onDismiss = onDismiss, fullscreen = fullscreen)

    @Composable
    override fun AudioPipelineDialog(hazeState: HazeState, isPlaying: Boolean, onDismiss: () -> Unit, fullscreen: Boolean) =
        com.music.bitchord.ui.components.AudioPipelineDialog(
            hazeState = hazeState,
            onDismiss = onDismiss,
            isPlaying = isPlaying,
            fullscreen = fullscreen,
        )

    // The ⋯ menu's own material: a still of the player, blurred under each
    // panel exactly as [menuBackdropFrost] blurs it under the menu. Below
    // Android 12 there is no RenderEffect to blur it with.
    @Composable
    override fun rememberPlayerFrost(): PlayerFrost? {
        if (!isGlassSupported()) return null
        val backdrop = rememberSnapshotBackdrop()
        return remember(backdrop) { BackdropPlayerFrost(backdrop) }
    }

    // The phone is the platform that can turn picked lyrics into a picture: a
    // bitmap, a canvas, the gallery and the chooser are all Android's here. The
    // desktop has no answer to it, so it never sees the pick mode at all.
    override val lyricsShareAvailable: Boolean get() = true

    @Composable
    override fun LyricsShareSheet(
        hazeState: HazeState,
        request: LyricsShareRequest,
        onDismiss: () -> Unit,
    ) = AndroidLyricsShareSheet(hazeState = hazeState, request = request, onDismiss = onDismiss)
}

/**
 * The output's format line, and whether the track is reaching the DAC
 * bit-perfect. On the exclusive output the format is the one written to
 * the DAC, not the ordinary AudioTrack's, which is idle meanwhile.
 */
private fun AudioOutputStatus.Snapshot.toOutputFormat(bitPerfect: BitPerfectOutput.Status): OutputFormatUi {
    val encoding = if (bitPerfect.active) "${bitPerfect.outputBits}-bit PCM" else AudioOutputStatus.encodingLabel(this)
    val rate = (if (bitPerfect.active) bitPerfect.sampleRateHz else actualSampleRateHz)?.takeIf { it > 0 }
    val format = if (rate == null) {
        encoding
    } else {
        "$encoding · ${"%.1f".format(Locale.ROOT, rate / 1000f).removeSuffix(".0")} kHz"
    }
    val dacLimited = bitPerfect.active && bitPerfect.dacLimited
    return OutputFormatUi(
        summary = if (dacLimited) "$format · DAC max" else format,
        bitPerfect = bitPerfect.active && bitPerfect.exact,
        dacLimited = dacLimited,
    )
}

private fun ListenTogether.State.toPartyUi() = PartyUi(
    inParty = inParty,
    controlsLocked = controlsLocked,
    members = members,
    you = you,
    code = code,
    hasPrevious = queue.index > 0,
    hasNext = queue.index >= 0 && queue.index < queue.items.lastIndex,
)

/**
 * The volume bar's level: the receiver's while the music is on one, the DAC's
 * own while direct USB output drives it, the music stream's otherwise. The two are different numbers on different devices, and
 * the bar must never show one while moving the other.
 */
private class CastAwareVolume(
    private val system: SystemVolume,
    scope: CoroutineScope,
) : SystemVolume {
    override val level: StateFlow<Float> = combine(
        system.level,
        CastController.volume,
        CastController.state.map { it.casting },
        DacVolume.level,
    ) { phone, receiver, casting, dac ->
        when {
            casting -> receiver
            // Direct USB: the music stream no longer reaches the DAC, so its
            // own hardware volume is the only one that means anything.
            dac != null -> dac
            else -> phone
        }
    }
        .stateIn(scope, SharingStarted.Eagerly, system.level.value)

    override fun set(level: Float) {
        when {
            CastController.state.value.casting -> CastController.setVolume(level)
            DacVolume.level.value != null -> DacVolume.set(level)
            else -> system.set(level)
        }
    }

    override fun refresh() = system.refresh()
}

/**
 * The music stream's volume. Hardware keys and the system panel change it
 * behind the app's back, so Settings is watched and the level follows.
 */
private class MusicStreamVolume(private val context: Context) : SystemVolume {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val _level = MutableStateFlow(read())
    override val level: StateFlow<Float> = _level.asStateFlow()

    init {
        context.contentResolver.registerContentObserver(
            Settings.System.CONTENT_URI,
            true,
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) = refresh()
            },
        )
    }

    private fun max(): Int = manager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 15

    private fun read(): Float =
        (manager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0).toFloat() / max()

    override fun set(level: Float) {
        manager?.setStreamVolume(AudioManager.STREAM_MUSIC, (level * max()).roundToInt(), 0)
    }

    override fun refresh() {
        _level.value = read()
    }
}

private class BackdropPlayerFrost(private val backdrop: SnapshotBackdrop) : PlayerFrost {
    @Composable
    override fun Modifier.frostSource(): Modifier = snapshotBackdropSource(backdrop)

    override fun capture() = backdrop.capture()

    override fun release() = backdrop.release()

    override fun Modifier.frostPanel(shape: Shape, fill: Color): Modifier = menuBackdropFrost(backdrop, shape, fill)
}

private fun readCustomLyricsDocument(context: Context, uri: Uri): String? {
    val input = context.contentResolver.openInputStream(uri) ?: return null
    input.use { stream ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            total += count
            if (total > CustomLyrics.MAX_BYTES) return null
            output.write(buffer, 0, count)
        }
        val text = output.toString(Charsets.UTF_8.name())
        return text.takeIf { CustomLyrics.parse(it) != null }
    }
}

private fun readCommunityTtml(context: Context, uri: Uri): String? {
    val input = context.contentResolver.openInputStream(uri) ?: return null
    input.use { stream ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            total += count
            if (total > CommunityTtmlLyricsStore.MAX_TTML_BYTES) return null
            output.write(buffer, 0, count)
        }
        return output.toString(Charsets.UTF_8.name()).takeIf { it.isNotBlank() }
    }
}
