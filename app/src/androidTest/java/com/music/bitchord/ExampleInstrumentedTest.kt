package com.music.bitchord

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * These checks run on ART, not the host JVM. Loading the file-facade classes
 * forces Android to verify the DEX methods used by the Appearance and player
 * surfaces before a user reaches them.
 */
@RunWith(AndroidJUnit4::class)
class ExampleInstrumentedTest {
    @Test
    fun useAppContext() {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(
            "Expected a MusikKu application id, got ${appContext.packageName}",
            appContext.packageName.startsWith("id.musikku."),
        )
    }

    @Test
    fun nowPlayingScreenPassesArtVerification() {
        verifyAppClass("com.music.bitchord.ui.player.NowPlayingScreenKt")
    }

    @Test
    fun miniPlayerPassesArtVerification() {
        verifyAppClass("com.music.bitchord.ui.components.MiniPlayerKt")
    }

    @Test
    fun appearanceSettingsPassArtVerification() {
        verifyAppClass("com.music.bitchord.ui.screens.SettingsSheetKt")
    }

    @Test
    fun playbackServicePassesArtVerification() {
        verifyAppClass("com.music.bitchord.playback.PlaybackService")
    }

    @Test
    fun canvasArtworkPlayerPassesArtVerification() {
        verifyAppClass("com.music.bitchord.ui.player.CanvasArtworkPlayerKt")
    }

    @Test
    fun musicVideoPlayerPassesArtVerification() {
        verifyAppClass("com.music.bitchord.ui.player.MusicVideoPlayerKt")
    }

    @Test
    fun mainActivityPassesArtVerification() {
        verifyAppClass("com.music.bitchord.MainActivity")
    }

    private fun verifyAppClass(className: String) {
        val loader = InstrumentationRegistry.getInstrumentation().targetContext.classLoader
        val loaded = Class.forName(className, false, loader)

        // Resolve declared method and constructor signatures as well as the class itself.
        // A VerifyError here fails the instrumented test just as it would the app.
        loaded.declaredMethods.forEach { method ->
            method.returnType
            method.parameterTypes
            method.exceptionTypes
        }
        loaded.declaredConstructors.forEach { constructor ->
            constructor.parameterTypes
            constructor.exceptionTypes
        }
        assertNotNull("Could not load $className on Android Runtime", loaded)
    }
}
