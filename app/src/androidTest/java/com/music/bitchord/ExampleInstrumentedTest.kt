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

    private fun verifyAppClass(className: String) {
        val loader = InstrumentationRegistry.getInstrumentation().targetContext.classLoader
        val loaded = Class.forName(className, true, loader)

        // Resolve declared method signatures as well as the class itself.
        // A VerifyError here fails the instrumented test just as it would the app.
        loaded.declaredMethods.forEach { method ->
            method.returnType
            method.parameterTypes
        }
        assertNotNull("Could not load $className on Android Runtime", loaded)
    }
}
