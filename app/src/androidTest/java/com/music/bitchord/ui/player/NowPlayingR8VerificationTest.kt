package com.music.bitchord.ui.player

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Focused ART regression gate for the release-like R8 output.
 *
 * Resolve the class from the target application APK, not the instrumentation
 * APK: the test APK has a separate class loader and cannot load app classes.
 */
@RunWith(AndroidJUnit4::class)
class NowPlayingR8VerificationTest {
    @Test
    fun nowPlayingScreenClassVerifiesOnArt() {
        val targetClassLoader =
            InstrumentationRegistry.getInstrumentation().targetContext.classLoader

        // This is the exact generated Compose file facade named by the
        // production VerifyError. Load it and resolve every method signature
        // so ART has to verify the shrunk class rather than just its name.
        val nowPlaying = Class.forName(
            "com.music.bitchord.ui.player.NowPlayingScreenKt",
            false,
            targetClassLoader,
        )

        val methods = nowPlaying.declaredMethods
        assertTrue(methods.isNotEmpty())
        methods.forEach { method ->
            method.parameterTypes
            method.returnType
            method.exceptionTypes
        }
    }
}
