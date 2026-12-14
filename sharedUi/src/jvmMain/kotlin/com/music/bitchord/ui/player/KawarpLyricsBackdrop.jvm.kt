package com.music.bitchord.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap

/**
 * Desktop has no Android AGSL RuntimeShader. Keep its established mesh backdrop
 * rather than introducing a renderer that cannot run on this target.
 */
@Composable
actual fun KawarpLyricsBackdrop(
    imageUrl: String?,
    canvasFrame: ImageBitmap?,
    fallbackMesh: ArtworkMesh?,
    isPlaying: Boolean,
    modifier: Modifier,
) {
    ArtworkMeshBackdrop(
        mesh = fallbackMesh,
        modifier = modifier,
        ambientMotion = true,
        isPlaying = isPlaying,
    )
}
