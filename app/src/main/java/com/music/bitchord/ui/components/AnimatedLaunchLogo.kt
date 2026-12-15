package com.music.bitchord.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * A short launch overlay that keeps the shipped MusikKu mark intact.
 * Only the five equalizer strokes move; both circular outlines and all
 * gradients remain static and match Logo.svg.
 */
@Composable
fun AnimatedLaunchLogo(
    modifier: Modifier = Modifier,
    onFinished: () -> Unit,
) {
    var visible by remember { mutableStateOf(true) }
    val fade by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
        label = "launch-logo-fade",
    )

    LaunchedEffect(Unit) {
        delay(820)
        visible = false
        delay(190)
        onFinished()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .alpha(fade)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
        contentAlignment = Alignment.Center,
    ) {
        MusikKuAnimatedMark(modifier = Modifier.size(196.dp))
    }
}

@Composable
private fun MusikKuAnimatedMark(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "musikku-equalizer")
    val baseHeights = listOf(112f, 78f, 140f, 98f, 124f)
    val xPositions = listOf(176f, 216f, 256f, 296f, 336f)
    val levels = baseHeights.indices.map { index ->
        val level by transition.animateFloat(
            initialValue = if (index % 2 == 0) 0.66f else 0.92f,
            targetValue = if (index % 2 == 0) 1.16f else 0.70f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = 420 + index * 75,
                    easing = FastOutSlowInEasing,
                ),
                repeatMode = RepeatMode.Reverse,
                initialStartOffset = StartOffset(index * 105),
            ),
            label = "musikku-bar-$index",
        )
        level
    }

    Canvas(modifier = modifier) {
        val scaleFactor = size.width / 512f
        withTransform({
            scale(scaleFactor, scaleFactor, pivot = Offset.Zero)
        }) {
            // Original rounded-square background from Logo.svg.
            drawRoundRect(
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color(0xFF171044),
                        Color(0xFF09152F),
                        Color(0xFF031B32),
                    ),
                    start = Offset(40f, 20f),
                    end = Offset(470f, 500f),
                ),
                topLeft = Offset.Zero,
                size = Size(512f, 512f),
                cornerRadius = CornerRadius(116f, 116f),
            )

            // Static outer ring and inner guide ring: deliberately not animated.
            drawCircle(
                color = Color(0xF0101A3A),
                radius = 190f,
                center = Offset(256f, 256f),
            )
            drawCircle(
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color(0xFFE34CFF),
                        Color(0xFF7358FF),
                        Color(0xFF16E2EE),
                    ),
                    start = Offset(80f, 110f),
                    end = Offset(450f, 420f),
                ),
                radius = 190f,
                center = Offset(256f, 256f),
                style = Stroke(width = 12f),
            )
            drawCircle(
                color = Color(0x477880D5),
                radius = 162f,
                center = Offset(256f, 256f),
                style = Stroke(width = 3f),
            )

            val markBrush = Brush.linearGradient(
                colors = listOf(
                    Color(0xFF18DCEB),
                    Color(0xFF9B67FF),
                    Color(0xFFF05BE8),
                ),
                start = Offset(164f, 220f),
                end = Offset(348f, 220f),
            )

            // The five original bars keep their exact x positions and baseline.
            // Their heights gently pulse at staggered phases like an equalizer.
            baseHeights.indices.forEach { index ->
                val animatedHeight = baseHeights[index] * levels[index]
                drawLine(
                    brush = markBrush,
                    start = Offset(xPositions[index], 350f - animatedHeight),
                    end = Offset(xPositions[index], 350f),
                    strokeWidth = 24f,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}
