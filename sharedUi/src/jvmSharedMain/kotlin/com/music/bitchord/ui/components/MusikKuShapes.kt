package com.music.bitchord.ui.components

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

/**
 * Shared shape language for MusikKu's refreshed phone UI.
 *
 * These are geometry only: surfaces and accents still come from MaterialTheme,
 * so the active light, dark, or pink theme remains in control of the palette.
 */
object MusikKuShapes {
    // Keep the concrete CornerBasedShape type so APIs that expose corner controls
    // can consume these tokens without widening them to the generic Shape type.
    val panel = RoundedCornerShape(22.dp)
    val row = RoundedCornerShape(16.dp)
    val iconTile = RoundedCornerShape(13.dp)
    val searchField = RoundedCornerShape(16.dp)
    val pill = RoundedCornerShape(percent = 50)
}
