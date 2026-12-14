package com.music.bitchord.ui.player

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.music.bitchord.ui.graphics.toImageBitmap
import com.music.bitchord.ui.graphics.forPixelAccess
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.kawarp.KawarpEngine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull

private const val KAWARP_COVER_DECODE_PX = 512
private const val KAWARP_BLUR_PASSES = 8
/**
 * Keep the moving Canvas close to Spicy's seven-pass page background blur.
 * The 96px capture and latest-frame-wins loader keep the stronger blur bounded.
 */
private const val KAWARP_CANVAS_BLUR_PASSES = 7
private const val KAWARP_COVER_TRANSITION_MS = 500
/** Blend across more than one 160ms capture so scene cuts dissolve instead of snapping. */
private const val KAWARP_CANVAS_TRANSITION_MS = 360
/** Match Spicy's slow ambient drift rather than making the colour field look like a visualizer. */
private const val KAWARP_ANIMATION_SPEED = 0.14f

/**
 * Android's native AGSL port of Kawarp. Still covers use eight CPU Kawase passes;
 * frequently refreshed Canvas samples use seven, matching Spicy's page-background
 * blur while retaining a small capture and a coalescing loader. The simplex domain
 * warp and colour treatment then run in one GPU shader per frame. The original
 * Canvas video remains sharp in its own pane; only its captured frame feeds this
 * soft, full-screen colour field behind the lyrics.
 */
@Composable
actual fun KawarpLyricsBackdrop(
    imageUrl: String?,
    canvasFrame: ImageBitmap?,
    fallbackMesh: ArtworkMesh?,
    isPlaying: Boolean,
    modifier: Modifier,
) {
    val context = LocalPlatformContext.current
    var coverImage by remember(imageUrl) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(imageUrl, context) {
        coverImage = null
        val url = imageUrl?.takeIf(String::isNotBlank) ?: return@LaunchedEffect
        val request = ImageRequest.Builder(context)
            .data(url)
            .size(KAWARP_COVER_DECODE_PX)
            .forPixelAccess()
            .build()
        val result = runCatching {
            SingletonImageLoader.get(context).execute(request)
        }.getOrNull()
        coverImage = (result as? SuccessResult)?.image?.toImageBitmap()
    }

    // Prefer a current Canvas frame; the still cover is the immediate poster
    // and the fallback for songs without motion artwork.
    val source = canvasFrame ?: coverImage

    val engine = remember {
        if (Build.VERSION.SDK_INT < 33 || !KawarpEngine.isSupported()) {
            null
        } else {
            runCatching {
                KawarpEngine().apply {
                    setWarpIntensity(1f)
                    setBlurPasses(KAWARP_BLUR_PASSES)
                    setAnimationSpeed(KAWARP_ANIMATION_SPEED)
                    // Kawarp's shader saturation (1.5) followed by Spicy's
                    // CSS saturate(2.5) is a combined 3.75 multiplier.
                    setSaturation(3.75f)
                    setDithering(0.008f)
                    setScale(1f)
                    setTintIntensity(0f)
                    setTransitionDuration(KAWARP_COVER_TRANSITION_MS)
                    // Spicy's dynamic background CSS also applies brightness(0.65).
                    setBrightness(0.65f)
                    setContrast(1f)
                    setAutoDarken(0f)
                    setPlaybackReactive(false)
                }
            }.getOrNull()
        }
    }

    var engineReady by remember(engine) { mutableStateOf(engine?.isReady() == true) }
    LaunchedEffect(engine, source) {
        val target = engine ?: return@LaunchedEffect
        val bitmap = source ?: return@LaunchedEffect
        // Canvas frames arrive much more frequently than still covers. Keep the
        // full Spicy-like page blur, but let each new 160ms sample dissolve across
        // 360ms. The engine's latest-frame-wins queue drops stale work if the CPU
        // cannot finish every sample, rather than letting blur jobs accumulate.
        target.setBlurPasses(if (canvasFrame != null) KAWARP_CANVAS_BLUR_PASSES else KAWARP_BLUR_PASSES)
        target.setTransitionDuration(
            if (canvasFrame != null) KAWARP_CANVAS_TRANSITION_MS else KAWARP_COVER_TRANSITION_MS,
        )
        target.setCover(bitmap.toKawarpBitmap())

        // Keep the mesh visible until the first off-thread Kawase pass finishes.
        // Subsequent Canvas samples crossfade inside Kawarp without blanking.
        if (!engineReady) {
            withTimeoutOrNull(5_000L) {
                while (!target.isReady()) withFrameNanos { }
            }
            engineReady = target.isReady()
        }
    }

    val reduceAnimation by PlayerSettings.reduceAnimation.collectAsStateWithLifecycle()
    var frameTick by remember(engine) { mutableIntStateOf(0) }
    LaunchedEffect(engine, engineReady, reduceAnimation, isPlaying) {
        if (engine == null || !engineReady || reduceAnimation || !isPlaying) return@LaunchedEffect
        while (isActive) {
            withFrameNanos { frameTick++ }
        }
    }

    Box(modifier = modifier) {
        // Existing renderer remains a safe fallback on API 26–32 and while
        // the first AGSL cover is being prepared.
        ArtworkMeshBackdrop(
            mesh = fallbackMesh,
            modifier = Modifier.fillMaxSize(),
            fallback = androidx.compose.ui.graphics.Color(0xFF2A2532),
            scrimStrength = FULLSCREEN_KAWARP_FALLBACK_SCRIM,
            ambientMotion = engine == null || !engineReady,
            isPlaying = isPlaying,
        )

        if (engine != null && engineReady) {
            Canvas(Modifier.fillMaxSize()) {
                // Read the frame clock in the draw phase; do not recompose the
                // player or lyric column for every animation frame.
                frameTick
                drawIntoCanvas { canvas ->
                    val nativeCanvas = canvas.nativeCanvas
                    if (nativeCanvas.isHardwareAccelerated) {
                        engine.draw(nativeCanvas, size.width, size.height)
                    }
                }
            }
        }
    }
}

private const val FULLSCREEN_KAWARP_FALLBACK_SCRIM = 0.20f


/**
 * Kawarp's CPU prefilter reads source pixels. Canvas snapshots can be backed
 * by a hardware bitmap, so make the small captured frame CPU-readable first.
 */
private fun ImageBitmap.toKawarpBitmap(): Bitmap {
    val bitmap = asAndroidBitmap()
    return if (bitmap.config == Bitmap.Config.HARDWARE) {
        bitmap.copy(Bitmap.Config.ARGB_8888, false)
    } else {
        bitmap
    }
}
