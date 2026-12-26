package com.music.bitchord.ui.player

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Focused ART regression gate for the release-like R8 output.
 *
 * Do not run the general AutoMix instrumentation suite against this APK:
 * those tests exercise internal implementation classes which are correctly
 * removed/rewritten by release shrinking and are unrelated to this verifier
 * regression. Loading the two Compose facades and resolving their methods is
 * the targeted check for the reported MiniPlayer -> Now Playing crash.
 */
@RunWith(AndroidJUnit4::class)
class NowPlayingR8VerificationTest {
    @Test
    fun nowPlayingAndMiniPlayerClassesVerifyOnArt() {
        val nowPlaying = Class.forName(
            "com.music.bitchord.ui.player.NowPlayingScreenKt",
            false,
            javaClass.classLoader,
        )
        val miniPlayer = Class.forName(
            "com.music.bitchord.ui.player.MiniPlayerKt",
            false,
            javaClass.classLoader,
        )

        assertTrue(nowPlaying.declaredMethods.isNotEmpty())
        assertTrue(miniPlayer.declaredMethods.isNotEmpty())

        // Force ART to resolve method signatures, including generated Compose
        // lambdas, rather than merely checking that the class names exist.
        nowPlaying.declaredMethods.forEach { it.parameterTypes; it.returnType }
        miniPlayer.declaredMethods.forEach { it.parameterTypes; it.returnType }
    }
}
