package com.music.bitchord.ui.player

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer

/**
 * Creates the single muted, video-only Media3 player used by MusicVideoEngine.
 *
 * Kept separate from the engine so the exact production configuration can be
 * verified on an Android runtime without loading a remote YouTube stream.
 */
@UnstableApi
internal object MusicVideoPlayerFactory {
    fun create(context: Context): ExoPlayer =
        ExoPlayer.Builder(
            context.applicationContext,
            DefaultRenderersFactory(context.applicationContext).setEnableDecoderFallback(true),
        )
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(2_000, 12_000, 300, 750)
                    .build(),
            )
            .build()
            .apply {
                volume = 0f
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .build()
            }
}
