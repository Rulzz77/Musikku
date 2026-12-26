package com.music.bitchord.ui.player

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Focused ART regression gate for the release-like R8 output.
 *
 * Resolve classes from the target application APK, not the instrumentation
 * APK: the test APK has a separate class loader and cannot load app classes.
 */
@RunWith(AndroidJUnit4::class)
class NowPlayingR8VerificationTest {
    @Test
    fun nowPlayingAndMiniPlayerClassesVerifyOnArt() {
        val targetClassLoader =
            InstrumentationRegistry.getInstrumentation().targetContext.classLoader

        val nowPlaying = Class.forName(
            "com.music.bitchord.ui.player.NowPlayingScreenKt",
            false,
            targetClassLoader,
        )
        val miniPlayer = Class.forName(
            "com.music.bitchord.ui.components.MiniPlayerKt",
            false,
            targetClassLoader,
        )

        assertTrue(nowPlaying.declaredMethods.isNotEmpty())
        assertTrue(miniPlayer.declaredMethods.isNotEmpty())

        // Force ART to resolve method signatures, including generated Compose
        // lambdas, rather than merely checking that the class names exist.
        nowPlaying.declaredMethods.forEach { it.parameterTypes; it.returnType }
        miniPlayer.declaredMethods.forEach { it.parameterTypes; it.returnType }
    }
}
