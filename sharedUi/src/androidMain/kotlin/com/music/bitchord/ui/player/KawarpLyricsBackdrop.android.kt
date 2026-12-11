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
private const val KAWARP_ANIMATION_SPEED = 0.1f
// Keep the shader to 15fps; the video itself is decoded independently.
private const val KAWARP_FRAME_INTERVAL_NS = 66_666_667L

/**
 * Android's native AGSL port of Kawarp. It pre-blurs the 128px source with
 * eight Kawase passes off-thread, then runs the simplex domain warp and
 * colour treatment in one GPU shader per frame. The original Canvas video
 * remains in its own pane; only its small captured frame is used as input.
 */
@Composable
actual fun KawarpLyricsBackdrop(
    imageUrl: String?,
    canvasFrame: ImageBitmap?,
    canvasExpected: Boolean,
    fallbackMesh: ArtworkMesh?,
    modifier: Modifier,
) {
    val context = LocalPlatformContext.current
    var coverImage by remember(imageUrl) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(imageUrl, context, canvasExpected) {
        coverImage = null
        // A live Canvas has its own TextureView renderer. Do not initialize
        // an additional full-screen shader source while that video is mounted.
        if (canvasExpected) return@LaunchedEffect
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

    // With a real video Canvas on screen, the mesh remains a static,
    // low-cost backdrop. Canvas frames are not pushed through a second GPU
    // effect while ExoPlayer is rendering the actual video.
    val source = if (canvasExpected) null else canvasFrame ?: coverImage

    // A live TextureView owns the Canvas pane's video output. Do not even
    // construct the optional AGSL engine for that composition; retain it only
    // for tracks that have no Canvas video.
    val engine = remember(canvasExpected) {
        if (canvasExpected || Build.VERSION.SDK_INT < 33 || !KawarpEngine.isSupported()) {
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
                    setTransitionDuration(500)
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
    LaunchedEffect(engine, source, canvasExpected) {
        if (canvasExpected) return@LaunchedEffect
        val target = engine ?: return@LaunchedEffect
        val bitmap = source ?: return@LaunchedEffect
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
    LaunchedEffect(engine, engineReady, reduceAnimation, canvasExpected) {
        // Never run the full-screen AGSL shader while a Canvas TextureView is
        // present. Its separate video decoder gets the GPU frame budget; the
        // existing artwork mesh stays behind it as a static backdrop.
        if (engine == null || !engineReady || reduceAnimation || canvasExpected) {
            return@LaunchedEffect
        }
        var lastDrawNanos = 0L
        while (isActive) {
            withFrameNanos { frameTimeNanos ->
                if (lastDrawNanos == 0L || frameTimeNanos - lastDrawNanos >= KAWARP_FRAME_INTERVAL_NS) {
                    frameTick++
                    lastDrawNanos = frameTimeNanos
                }
            }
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
        )

        if (engine != null && engineReady && !canvasExpected) {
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
