package com.music.bitchord.playback

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.selects.select

/**
 * Chooses the first path that can actually start playback.
 *
 * The YouTube leg is represented as [Result] because a failed fallback is not
 * a winner: when it fails first, a still-running module lookup gets to finish.
 * A successful fallback returns null to its caller, which already owns the
 * fallback URL and can hand the unfinished module lookup to quality-upgrade.
 *
 * Neither deferred is cancelled here. The caller decides whether the losing
 * lookup is still useful (manifest handling and late quality upgrades both
 * need that distinction).
 */
internal object StreamResolutionRace {
    suspend fun <T> firstPlayable(
        moduleLookup: Deferred<T?>,
        youtubeFallback: Deferred<Result<String>>,
    ): T? = select {
        moduleLookup.onAwait { it }
        youtubeFallback.onAwait { resolved ->
            if (resolved.isSuccess) null else moduleLookup.await()
        }
    }
}
