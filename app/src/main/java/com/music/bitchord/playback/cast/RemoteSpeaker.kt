package com.music.bitchord.playback.cast

import androidx.media3.common.MediaItem
import androidx.media3.common.Player

/**
 * A Cast receiver playing the phone's queue. The phone remains the owner of
 * the queue and is held paused while the receiver owns the clock; the session
 * player reports the receiver's state in place of the paused local one.
 */
interface RemoteSpeaker {
    var sink: CastSink?

    /** Whether this receiver is the speaker. Everything else is meaningful only while it is. */
    val active: Boolean
    val playWhenReady: Boolean
    val isPlaying: Boolean

    /** In [Player]'s own terms. */
    val playbackState: Int
    val positionMs: Long

    /** [C.TIME_UNSET] when the receiver does not know yet. */
    val durationMs: Long

    /** 0..100. */
    val deviceVolume: Int

    fun play()
    fun pause()
    fun seekTo(positionMs: Long)

    /** Queue-screen inverse only: accept a load/stop with an explicit clock and play intent. */
    fun restoreQueueCurrent(item: MediaItem?, positionMs: Long, playWhenReady: Boolean): Boolean = false

    /** 0..1 of the receiver's own range. */
    fun setVolume(fraction: Float)

    /** A new track became the phone's current one. */
    fun onLocalTransition(item: MediaItem?, reason: Int)

    /** The phone's queue changed under the playing track. */
    fun onLocalQueueChanged()
    fun onLocalRepeatChanged(repeatMode: Int)

    /** Something started the phone's own (paused) player while this is the speaker. */
    fun onLocalStartedPlaying(player: Player)
}

/**
 * Every receiver, as one: whichever is the speaker answers, and the phone's
 * moves are told to all of them (each ignores them unless it is active).
 */
class Speakers(private val all: List<RemoteSpeaker>) : RemoteSpeaker {

    private val current: RemoteSpeaker get() = all.firstOrNull { it.active } ?: all.first()

    override var sink: CastSink? = null
        set(value) {
            field = value
            all.forEach { it.sink = value }
        }

    override val active: Boolean get() = all.any { it.active }
    override val playWhenReady: Boolean get() = current.playWhenReady
    override val isPlaying: Boolean get() = current.isPlaying
    override val playbackState: Int get() = current.playbackState
    override val positionMs: Long get() = current.positionMs
    override val durationMs: Long get() = current.durationMs
    override val deviceVolume: Int get() = current.deviceVolume

    override fun play() = current.play()
    override fun pause() = current.pause()
    override fun seekTo(positionMs: Long) = current.seekTo(positionMs)
    override fun restoreQueueCurrent(item: MediaItem?, positionMs: Long, playWhenReady: Boolean): Boolean =
        active && current.restoreQueueCurrent(item, positionMs, playWhenReady)
    override fun setVolume(fraction: Float) = current.setVolume(fraction)

    override fun onLocalTransition(item: MediaItem?, reason: Int) = all.forEach { it.onLocalTransition(item, reason) }
    override fun onLocalQueueChanged() = all.forEach { it.onLocalQueueChanged() }
    override fun onLocalRepeatChanged(repeatMode: Int) = all.forEach { it.onLocalRepeatChanged(repeatMode) }
    override fun onLocalStartedPlaying(player: Player) = all.forEach { it.onLocalStartedPlaying(player) }
}
