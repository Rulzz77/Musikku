package com.music.bitchord.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap

/**
 * Renders the fullscreen lyrics ambient backdrop with Kawarp's domain-warped
 * Kawase blur on Android 13+, and the existing mesh on platforms without AGSL.
 *
 * [canvasFrame] takes precedence over the still cover so a playing Canvas can
 * supply the colours without placing a blurred video over the lyric text.
 */
@Composable
expect fun KawarpLyricsBackdrop(
    imageUrl: String?,
    canvasFrame: ImageBitmap?,
    /** True while a known Canvas is waiting to paint its first frame. */
    canvasExpected: Boolean,
    fallbackMesh: ArtworkMesh?,
    modifier: Modifier = Modifier,
)
