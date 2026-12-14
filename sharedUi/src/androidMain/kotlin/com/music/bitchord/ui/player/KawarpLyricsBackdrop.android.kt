package com.music.bitchord.ui.player

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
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
private const val KAWARP_COVER_TRANSITION_MS = 500
/** Only the still-cover fallback uses its own slow, subtle domain warp. */
private const val KAWARP_ANIMATION_SPEED = 0.14f

/**
 * Android's native AGSL port of Kawarp remains the animated fallback for still
 * covers and tracks without Canvas. A playing Canvas uses a separate low-resolution
 * ambient image layer: the exact frame sampled from its existing decoder is enlarged
 * and GPU-blurred, so the background follows the video rather than an independent warp.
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

    // A live Canvas frame is rendered directly by the ambient layer below.
    // Kawarp is reserved for a still-cover fallback, never for moving Canvas frames.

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
    LaunchedEffect(engine, coverImage, canvasFrame == null) {
        // The live Canvas path below is already a blurred representation of the
        // current video frame. Do not send 30fps samples through Kawarp's CPU
        // pre-blur pipeline; it is only needed for the still-cover fallback.
        if (canvasFrame != null) return@LaunchedEffect
        val target = engine ?: return@LaunchedEffect
        val bitmap = coverImage ?: return@LaunchedEffect
        target.setBlurPasses(KAWARP_BLUR_PASSES)
        target.setTransitionDuration(KAWARP_COVER_TRANSITION_MS)
        target.setCover(bitmap.toKawarpBitmap())

        if (!engineReady) {
            withTimeoutOrNull(5_000L) {
                while (!target.isReady()) withFrameNanos { }
            }
            engineReady = target.isReady()
        }
    }

    val reduceAnimation by PlayerSettings.reduceAnimation.collectAsStateWithLifecycle()
    var frameTick by remember(engine) { mutableIntStateOf(0) }
    LaunchedEffect(engine, engineReady, reduceAnimation, isPlaying, canvasFrame == null) {
        if (canvasFrame != null || engine == null || !engineReady || reduceAnimation || !isPlaying) {
            return@LaunchedEffect
        }
        while (isActive) {
            withFrameNanos { frameTick++ }
        }
    }

    Box(modifier = modifier) {
        // Keep the static-cover palette as the API 26–32 / first-frame fallback.
        ArtworkMeshBackdrop(
            mesh = fallbackMesh,
            modifier = Modifier.fillMaxSize(),
            fallback = Color(0xFF2A2532),
            scrimStrength = FULLSCREEN_KAWARP_FALLBACK_SCRIM,
            ambientMotion = canvasFrame == null && (engine == null || !engineReady),
            isPlaying = isPlaying,
        )

        if (canvasFrame == null && engine != null && engineReady) {
            Canvas(Modifier.fillMaxSize()) {
                frameTick
                drawIntoCanvas { canvas ->
                    val nativeCanvas = canvas.nativeCanvas
                    if (nativeCanvas.isHardwareAccelerated) {
                        engine.draw(nativeCanvas, size.width, size.height)
                    }
                }
            }
        }

        // The same live frame as the sharp Canvas pane is enlarged and blurred
        // on the GPU. No separate colour oscillator: motion comes from the video.
        canvasFrame?.let { frame ->
            CanvasAmbientFrameBackdrop(frame = frame)
        }
    }
}

private const val FULLSCREEN_KAWARP_FALLBACK_SCRIM = 0.20f

/**
 * Spicy-style Canvas ambient: one tiny live video sample fills the lyric window.
 * The sample is intentionally enlarged before the GPU blur, producing a soft
 * colour field with no recognizable frame detail or hard pane boundary.
 */
@Composable
private fun CanvasAmbientFrameBackdrop(frame: ImageBitmap) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF17151D)),
    ) {
        Image(
            bitmap = frame,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = 1.18f
                    scaleY = 1.18f
                    alpha = 0.92f
                }
                .blur(48.dp),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.12f),
                        0.58f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.42f),
                    ),
                ),
        )
    }
}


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
