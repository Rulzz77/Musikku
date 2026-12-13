package com.music.bitchord.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import com.music.bitchord.data.lyrics.LyricLine
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import com.music.bitchord.sharedui.resources.lyrics_auto_sync
import com.music.bitchord.sharedui.resources.lyrics_auto_sync_failed
import com.music.bitchord.sharedui.resources.lyrics_auto_sync_listening
import com.music.bitchord.sharedui.resources.lyrics_auto_sync_needs_playback
import com.music.bitchord.sharedui.resources.lyrics_auto_sync_synced
import com.music.bitchord.sharedui.resources.lyrics_auto_sync_undo
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.cancel
import com.music.bitchord.sharedui.resources.decrease_lyrics_offset
import com.music.bitchord.sharedui.resources.increase_lyrics_offset
import com.music.bitchord.sharedui.resources.lyrics_offset
import com.music.bitchord.sharedui.resources.lyrics_offset_description
import com.music.bitchord.sharedui.resources.lyrics_offset_reset
import com.music.bitchord.sharedui.resources.lyrics_offset_this_song
import com.music.bitchord.sharedui.resources.lyrics_offset_all_songs
import dev.chrisbanes.haze.HazeState
import org.jetbrains.compose.resources.stringResource
import java.util.Locale
import kotlin.math.roundToInt

private val ControlShape = RoundedCornerShape(16.dp)
private const val StepMs = 100

/** A shared player drawer for shifting synced lyrics against the playback clock. */
@Composable
internal fun LyricsOffsetSheet(
    videoId: String,
    lyrics: List<LyricLine>,
    isPlaying: Boolean,
    currentPositionMs: () -> Long,
    hazeState: HazeState,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    fullscreen: Boolean = false,
) {
    val syncState by PlayerPlatform.host.lyricsAutoSync.collectAsStateWithLifecycle()
    val latestIsPlaying by rememberUpdatedState(isPlaying)
    val latestPosition by rememberUpdatedState(currentPositionMs)
    val hasTimedLyrics = remember(lyrics) {
        lyrics.count { !it.isGap && (it.timeMs > 0L || it.sungUntilMs != null) } >= 3
    }
    val activeSync = when (val state = syncState) {
        is LyricsAutoSyncState.Listening -> state.takeIf { it.songId == videoId }
        is LyricsAutoSyncState.Synced -> state.takeIf { it.songId == videoId }
        is LyricsAutoSyncState.Failed -> state.takeIf { it.songId == videoId }
        LyricsAutoSyncState.Idle -> null
    }
    DisposableEffect(videoId) {
        onDispose { PlayerPlatform.host.cancelLyricsAutoSync() }
    }
    var thisSong by remember(videoId) { mutableStateOf(true) }
    val globalMs by PlayerSettings.lyricsOffsetMs.collectAsStateWithLifecycle()
    val songOffsets by PlayerSettings.songLyricsOffsets.collectAsStateWithLifecycle()
    val songOffsetMs = songOffsets[videoId] ?: 0
    val offsetMs = if (thisSong) songOffsetMs else globalMs
    val setOffsetMs: (Int) -> Unit = {
        if (thisSong) PlayerSettings.setSongLyricsOffsetMs(videoId, it) else PlayerSettings.setLyricsOffsetMs(it)
    }
    val haptics = rememberHaptics()

    PlayerDrawer(
        hazeState = hazeState,
        title = stringResource(Res.string.lyrics_offset),
        onDismiss = onDismiss,
        modifier = modifier,
        alignment = if (fullscreen) Alignment.CenterEnd else Alignment.BottomCenter,
        panelMaxWidth = if (fullscreen) FULLSCREEN_PLAYER_PANEL_MAX_WIDTH else DRAWER_MAX_WIDTH,
        panelShape = if (fullscreen) FULLSCREEN_PLAYER_PANEL_SHAPE else DRAWER_SHAPE,
        slideFromEnd = fullscreen,
        titleGap = 8.dp,
    ) {
        Text(
            text = stringResource(Res.string.lyrics_offset_description),
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.55f),
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, top = 3.dp, bottom = 14.dp),
        )
        Row(
            modifier = Modifier
                .padding(bottom = 12.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.05f))
                .padding(3.dp),
        ) {
            ScopePill(stringResource(Res.string.lyrics_offset_this_song), selected = thisSong) {
                haptics.play(Haptic.Select)
                thisSong = true
            }
            ScopePill(stringResource(Res.string.lyrics_offset_all_songs), selected = !thisSong) {
                haptics.play(Haptic.Select)
                thisSong = false
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(ControlShape)
                .background(Color.White.copy(alpha = 0.05f))
                .padding(horizontal = 12.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = formatOffset(offsetMs),
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                ),
                color = Color.White,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OffsetButton(
                    label = "−",
                    contentDescription = stringResource(Res.string.decrease_lyrics_offset),
                    enabled = offsetMs > MIN_LYRICS_OFFSET_MS,
                ) {
                    haptics.play(Haptic.Select)
                    setOffsetMs(offsetMs - StepMs)
                }
                ThinSlider(
                    value = offsetToFraction(offsetMs),
                    onValueChange = { setOffsetMs(fractionToOffset(it)) },
                    idleHeight = 6.dp,
                    activeHeight = 10.dp,
                    modifier = Modifier.weight(1f),
                )
                OffsetButton(
                    label = "+",
                    contentDescription = stringResource(Res.string.increase_lyrics_offset),
                    enabled = offsetMs < MAX_LYRICS_OFFSET_MS,
                ) {
                    haptics.play(Haptic.Select)
                    setOffsetMs(offsetMs + StepMs)
                }
            }
        }

        when (val state = activeSync) {
            is LyricsAutoSyncState.Listening -> {
                Text(
                    text = stringResource(
                        Res.string.lyrics_auto_sync_listening,
                        (state.progress.coerceIn(0f, 1f) * 100).roundToInt(),
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.7f),
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
            is LyricsAutoSyncState.Synced -> {
                Row(
                    modifier = Modifier.padding(top = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(Res.string.lyrics_auto_sync_synced, formatOffset(state.offsetMs)),
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.75f),
                    )
                    Text(
                        text = stringResource(Res.string.lyrics_auto_sync_undo),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable { PlayerSettings.setSongLyricsOffsetMs(videoId, state.previousOffsetMs) }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
            is LyricsAutoSyncState.Failed -> {
                Text(
                    text = stringResource(
                        if (state.needsPlayback) Res.string.lyrics_auto_sync_needs_playback
                        else Res.string.lyrics_auto_sync_failed,
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.72f),
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
            null, LyricsAutoSyncState.Idle -> Unit
        }

        Text(
            text = stringResource(
                if (activeSync is LyricsAutoSyncState.Listening) Res.string.cancel
                else Res.string.lyrics_auto_sync,
            ),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = Color.White.copy(alpha = if (hasTimedLyrics && thisSong) 0.9f else 0.35f),
            modifier = Modifier
                .padding(top = 10.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = if (hasTimedLyrics && thisSong) 0.10f else 0.04f))
                .clickable(enabled = hasTimedLyrics && thisSong) {
                    haptics.play(Haptic.Tap)
                    if (activeSync is LyricsAutoSyncState.Listening) {
                        PlayerPlatform.host.cancelLyricsAutoSync()
                    } else {
                        PlayerPlatform.host.startLyricsAutoSync(
                            songId = videoId,
                            lines = lyrics,
                            isPlaying = { latestIsPlaying },
                            currentPositionMs = { latestPosition() },
                            previousOffsetMs = songOffsetMs,
                        )
                    }
                }
                .padding(horizontal = 16.dp, vertical = 9.dp),
        )

        Text(
            text = stringResource(Res.string.lyrics_offset_reset),
            style = MaterialTheme.typography.labelLarge,
            color = Color.White.copy(alpha = if (offsetMs == 0) 0.35f else 0.8f),
            modifier = Modifier
                .padding(top = 12.dp)
                .clip(CircleShape)
                .clickable(enabled = offsetMs != 0) {
                    haptics.play(Haptic.Tap)
                    setOffsetMs(0)
                }
                .padding(horizontal = 18.dp, vertical = 9.dp),
        )
    }
}

@Composable
private fun ScopePill(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelLarge,
        color = Color.White.copy(alpha = if (selected) 0.95f else 0.55f),
        modifier = Modifier
            .clip(CircleShape)
            .background(Color.White.copy(alpha = if (selected) 0.14f else 0f))
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
private fun OffsetButton(
    label: String,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.semantics { this.contentDescription = contentDescription },
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleLarge,
            color = Color.White.copy(alpha = if (enabled) 0.85f else 0.25f),
        )
    }
}

private fun offsetToFraction(offsetMs: Int): Float =
    (offsetMs - MIN_LYRICS_OFFSET_MS).toFloat() /
        (MAX_LYRICS_OFFSET_MS - MIN_LYRICS_OFFSET_MS)

private fun fractionToOffset(fraction: Float): Int {
    val raw = MIN_LYRICS_OFFSET_MS +
        fraction.coerceIn(0f, 1f) *
        (MAX_LYRICS_OFFSET_MS - MIN_LYRICS_OFFSET_MS)
    return (raw / StepMs).roundToInt() * StepMs
}

private fun formatOffset(offsetMs: Int): String = String.format(
    Locale.getDefault(),
    "%+.1f s",
    offsetMs / 1_000f,
)
