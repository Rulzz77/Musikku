package com.music.bitchord.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.audio_output
import com.music.bitchord.sharedui.resources.like
import com.music.bitchord.sharedui.resources.more
import com.music.bitchord.sharedui.resources.fullscreen_lyrics_empty_description
import com.music.bitchord.sharedui.resources.lyrics_not_available
import com.music.bitchord.sharedui.resources.lyrics_provider_fetching
import com.music.bitchord.sharedui.resources.open_playback_queue
import com.music.bitchord.sharedui.resources.lyrics_sources
import com.music.bitchord.sharedui.resources.player_lyrics_background_title
import com.music.bitchord.sharedui.resources.lyrics_exit_fullscreen
import com.music.bitchord.sharedui.resources.retry
import com.music.bitchord.sharedui.resources.remove_from_liked
import com.music.bitchord.sharedui.resources.repeat_all
import com.music.bitchord.sharedui.resources.repeat_off
import com.music.bitchord.sharedui.resources.repeat_one
import com.music.bitchord.sharedui.resources.shuffle_off
import com.music.bitchord.sharedui.resources.shuffle_on
import com.music.bitchord.ui.icons.BitChordIcons
import com.music.bitchord.ui.components.menuAnchor
import org.jetbrains.compose.resources.stringResource

/**
 * The compact control deck shown over the Canvas in fullscreen landscape
 * lyrics. It keeps the transport and playback modes together, and moves the
 * volume slider onto its own line when a phone's short landscape width cannot
 * fit it beside the transport.
 */
@Composable
internal fun FullscreenLyricsControls(
    likeStatus: LikeStatus,
    canLike: Boolean,
    shuffleEnabled: Boolean,
    repeatMode: Int,
    isPlaying: Boolean,
    isLoading: Boolean,
    previousEnabled: Boolean,
    nextEnabled: Boolean,
    volumeVisible: Boolean,
    volumeValue: () -> Float,
    onToggleLike: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onVolumeChangeFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier) {
        val availableWidth = maxWidth
        val tightControls = availableWidth < 360.dp
        val glyphModifier = Modifier.size(if (tightControls) 30.dp else 34.dp)
        val liked = likeStatus == LikeStatus.LIKE
        val repeatDescription = stringResource(
            when (repeatMode) {
                RepeatModes.ONE -> Res.string.repeat_one
                RepeatModes.ALL -> Res.string.repeat_all
                else -> Res.string.repeat_off
            },
        )
        val likeButton: @Composable () -> Unit = {
            if (canLike) {
                CircleGlyph(
                    icon = if (liked) BitChordIcons.HeartFilled else BitChordIcons.Heart,
                    contentDescription = stringResource(
                        if (liked) Res.string.remove_from_liked else Res.string.like,
                    ),
                    onClick = onToggleLike,
                    active = liked,
                    modifier = glyphModifier,
                )
            } else {
                Spacer(Modifier.size(34.dp))
            }
        }
        val shuffleButton: @Composable () -> Unit = {
            CircleGlyph(
                icon = BitChordIcons.Shuffle,
                contentDescription = stringResource(
                    if (shuffleEnabled) Res.string.shuffle_on else Res.string.shuffle_off,
                ),
                onClick = onToggleShuffle,
                active = shuffleEnabled,
                modifier = glyphModifier,
            )
        }
        val repeatButton: @Composable () -> Unit = {
            CircleGlyph(
                icon = BitChordIcons.Repeat,
                contentDescription = repeatDescription,
                onClick = onCycleRepeat,
                active = repeatMode != RepeatModes.OFF,
                modifier = glyphModifier,
                label = if (repeatMode == RepeatModes.ONE) "1" else null,
            )
        }

        Column {
            if (availableWidth >= 430.dp && volumeVisible) {
                // Wide landscape windows keep every playback control on the
                // same baseline, as in the reference player.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    likeButton()
                    shuffleButton()
                    Box(Modifier.weight(1f)) {
                        TransportRow(
                            isPlaying = isPlaying,
                            isLoading = isLoading,
                            previousEnabled = previousEnabled,
                            nextEnabled = nextEnabled,
                            onPrevious = onPrevious,
                            onPlayPause = onPlayPause,
                            onNext = onNext,
                            compact = true,
                            tight = tightControls,
                        )
                    }
                    repeatButton()
                    Box(Modifier.width(132.dp)) {
                        VolumeRow(
                            value = volumeValue,
                            onValueChange = onVolumeChange,
                            onValueChangeFinished = onVolumeChangeFinished,
                        )
                    }
                }
            } else if (availableWidth >= 300.dp) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    likeButton()
                    shuffleButton()
                    Box(Modifier.weight(1f)) {
                        TransportRow(
                            isPlaying = isPlaying,
                            isLoading = isLoading,
                            previousEnabled = previousEnabled,
                            nextEnabled = nextEnabled,
                            onPrevious = onPrevious,
                            onPlayPause = onPlayPause,
                            onNext = onNext,
                            compact = true,
                        )
                    }
                    repeatButton()
                }
                if (volumeVisible) {
                    VolumeRow(
                        value = volumeValue,
                        onValueChange = onVolumeChange,
                        onValueChangeFinished = onVolumeChangeFinished,
                    )
                }
            } else {
                // The small-screen arrangement avoids squeezing the play target
                // or stealing width from the skip buttons on short landscape phones.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    likeButton()
                    shuffleButton()
                    repeatButton()
                }
                TransportRow(
                    isPlaying = isPlaying,
                    isLoading = isLoading,
                    previousEnabled = previousEnabled,
                    nextEnabled = nextEnabled,
                    onPrevious = onPrevious,
                    onPlayPause = onPlayPause,
                    onNext = onNext,
                    compact = true,
                    tight = tightControls,
                )
                if (volumeVisible) {
                    VolumeRow(
                        value = volumeValue,
                        onValueChange = onVolumeChange,
                        onValueChangeFinished = onVolumeChangeFinished,
                    )
                }
            }
        }
    }
}


/** Transport controls placed over the bottom of the album-cover fallback. */
@Composable
internal fun FullscreenCoverTransport(
    shuffleEnabled: Boolean,
    repeatMode: Int,
    isPlaying: Boolean,
    isLoading: Boolean,
    previousEnabled: Boolean,
    nextEnabled: Boolean,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier) {
        val tight = maxWidth < 280.dp
        val glyphModifier = Modifier.size(if (tight) 26.dp else 34.dp)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(if (tight) 2.dp else 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircleGlyph(
                icon = BitChordIcons.Shuffle,
                contentDescription = stringResource(
                    if (shuffleEnabled) Res.string.shuffle_on else Res.string.shuffle_off,
                ),
                onClick = onToggleShuffle,
                active = shuffleEnabled,
                modifier = glyphModifier,
            )
            Box(Modifier.weight(1f)) {
                TransportRow(
                    isPlaying = isPlaying,
                    isLoading = isLoading,
                    previousEnabled = previousEnabled,
                    nextEnabled = nextEnabled,
                    onPrevious = onPrevious,
                    onPlayPause = onPlayPause,
                    onNext = onNext,
                    compact = true,
                    tight = tight,
                )
            }
            CircleGlyph(
                icon = BitChordIcons.Repeat,
                contentDescription = stringResource(
                    when (repeatMode) {
                        RepeatModes.ONE -> Res.string.repeat_one
                        RepeatModes.ALL -> Res.string.repeat_all
                        else -> Res.string.repeat_off
                    },
                ),
                onClick = onCycleRepeat,
                active = repeatMode != RepeatModes.OFF,
                modifier = glyphModifier,
                label = if (repeatMode == RepeatModes.ONE) "1" else null,
            )
        }
    }
}

/** Vertical volume capsule used on the right edge of the square cover card. */
@Composable
internal fun FullscreenCoverVolume(
    value: () -> Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .width(44.dp)
            .height(164.dp),
        contentAlignment = Alignment.Center,
    ) {
        VolumeRow(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            modifier = Modifier
                .requiredWidth(150.dp)
                .graphicsLayer { rotationZ = 90f },
        )
    }
}

/** Glass toolbar for actions that remain available while reading fullscreen lyrics. */
@Composable
internal fun FullscreenLyricsToolbar(
    onOpenQueue: () -> Unit,
    onOpenOutput: () -> Unit,
    onOpenLyricsSources: () -> Unit,
    onOpenBackground: () -> Unit,
    onOpenMenu: () -> Unit,
    onExitFullscreen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(28.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .background(Color.Black.copy(alpha = 0.24f))
            .border(1.dp, Color.White.copy(alpha = 0.16f), shape)
            .padding(horizontal = 6.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircleGlyph(
            icon = BitChordIcons.Queue,
            contentDescription = stringResource(Res.string.open_playback_queue),
            onClick = onOpenQueue,
            modifier = Modifier.size(30.dp),
        )
        CircleGlyph(
            icon = Icons.Rounded.Headphones,
            contentDescription = stringResource(Res.string.audio_output),
            onClick = onOpenOutput,
            modifier = Modifier.size(30.dp),
        )
        CircleGlyph(
            icon = BitChordIcons.LyricsQuote,
            contentDescription = stringResource(Res.string.lyrics_sources),
            onClick = onOpenLyricsSources,
            modifier = Modifier.size(30.dp),
        )
        CircleGlyph(
            icon = Icons.Rounded.Palette,
            contentDescription = stringResource(Res.string.player_lyrics_background_title),
            onClick = onOpenBackground,
            modifier = Modifier.size(30.dp),
        )
        CircleGlyph(
            icon = Icons.Rounded.MoreHoriz,
            contentDescription = stringResource(Res.string.more),
            onClick = onOpenMenu,
            modifier = Modifier.size(30.dp).menuAnchor(),
        )
        CircleGlyph(
            icon = Icons.Rounded.FullscreenExit,
            contentDescription = stringResource(Res.string.lyrics_exit_fullscreen),
            onClick = onExitFullscreen,
            modifier = Modifier.size(30.dp),
        )
    }
}

/**
 * Full-width empty/loading state for fullscreen lyrics. Keeping this outside
 * the split Canvas/lyrics layout gives the message the actual screen centre.
 */
@Composable
internal fun FullscreenLyricsEmptyState(
    looking: Boolean,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (looking) {
            CircularProgressIndicator(
                modifier = Modifier.size(30.dp),
                color = Color.White.copy(alpha = 0.86f),
                strokeWidth = 2.dp,
            )
        } else {
            Icon(
                imageVector = BitChordIcons.LyricsQuote,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.82f),
                modifier = Modifier.size(34.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = stringResource(
                if (looking) Res.string.lyrics_provider_fetching
                else Res.string.lyrics_not_available,
            ),
            color = Color.White,
            style = androidx.compose.material3.MaterialTheme.typography.titleLarge,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        if (!looking) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(Res.string.fullscreen_lyrics_empty_description),
                color = Color.White.copy(alpha = 0.78f),
                style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onRetry) {
                Text(
                    text = stringResource(Res.string.retry),
                    color = Color.White,
                )
            }
        }
    }
}

