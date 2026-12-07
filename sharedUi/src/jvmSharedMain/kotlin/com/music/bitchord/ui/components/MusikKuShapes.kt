package com.music.bitchord.ui.components

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/**
 * Shared shape language for MusikKu's refreshed phone UI.
 *
 * These are geometry only: surfaces and accents still come from MaterialTheme,
 * so the active light, dark, or pink theme remains in control of the palette.
 */
object MusikKuShapes {
    val panel: Shape = RoundedCornerShape(22.dp)
    val row: Shape = RoundedCornerShape(16.dp)
    val iconTile: Shape = RoundedCornerShape(13.dp)
    val searchField: Shape = RoundedCornerShape(16.dp)
    val pill: Shape = RoundedCornerShape(percent = 50)
}
