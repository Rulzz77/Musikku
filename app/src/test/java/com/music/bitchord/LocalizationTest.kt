package com.music.bitchord

import com.music.bitchord.ui.components.SUPPORTED_LANGUAGES
import com.music.bitchord.ui.components.languageDisplayNameRes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class LocalizationTest {

    @Test
    fun supportedLanguages_containsIndonesian() {
        val idLanguage = SUPPORTED_LANGUAGES.firstOrNull { it.tag == "id" }
        assertNotNull("Indonesian must be available in the app language picker", idLanguage)
        assertEquals(R.string.indonesian, idLanguage?.nameRes)
        assertEquals(R.string.indonesian, languageDisplayNameRes("id"))
        assertEquals(R.string.indonesian, languageDisplayNameRes("in"))
    }

    @Test
    fun indonesianSharedComposeResourcesContainsEveryBaseKey() {
        val workingDirectory = File(".").canonicalFile
        // Gradle may run this test with either the repository root or app/ as
        // its working directory; sharedUi is a sibling of app, never below it.
        val projectRoot = if (File(workingDirectory, "sharedUi").isDirectory) {
            workingDirectory
        } else {
            workingDirectory.parentFile ?: workingDirectory
        }
        val resourceRoot = File(projectRoot, "sharedUi/src/commonMain/composeResources")
        val baseFile = File(resourceRoot, "values/strings.xml")
        val indonesianFile = File(resourceRoot, "values-id/strings.xml")

        assertTrue("Shared Compose base strings must exist", baseFile.exists())
        assertTrue("Indonesian shared Compose strings must exist", indonesianFile.exists())

        val factory = DocumentBuilderFactory.newInstance()
        val builder = factory.newDocumentBuilder()
        val baseDoc = builder.parse(baseFile)
        val indonesianDoc = builder.parse(indonesianFile)

        fun keys(document: org.w3c.dom.Document): Set<String> {
            val result = mutableSetOf<String>()
            for (tagName in listOf("string", "plurals", "string-array")) {
                val nodes = document.getElementsByTagName(tagName)
                for (index in 0 until nodes.length) {
                    val element = nodes.item(index) as org.w3c.dom.Element
                    if (element.getAttribute("translatable") == "false") continue
                    element.getAttribute("name").takeIf { it.isNotBlank() }?.let(result::add)
                }
            }
            return result
        }

        val missingKeys = keys(baseDoc) - keys(indonesianDoc)
        assertTrue(
            "Indonesian shared Compose catalogue is missing " + missingKeys.size + " keys: " + missingKeys,
            missingKeys.isEmpty(),
        )
    }

    @Test
    fun indonesianCommonUiLabelsAreTranslated() {
        val workingDirectory = File(".").canonicalFile
        val projectRoot = if (File(workingDirectory, "sharedUi").isDirectory) {
            workingDirectory
        } else {
            workingDirectory.parentFile ?: workingDirectory
        }
        val appStrings = File(projectRoot, "app/src/main/res/values-id/strings.xml")
        val sharedStrings = File(projectRoot, "sharedUi/src/commonMain/composeResources/values-id/strings.xml")
        assertTrue("Indonesian Android strings must exist", appStrings.exists())
        assertTrue("Indonesian shared player strings must exist", sharedStrings.exists())

        fun value(file: File, key: String): String {
            val document = DocumentBuilderFactory.newInstance()
                .newDocumentBuilder()
                .parse(file)
            val nodes = document.getElementsByTagName("string")
            for (index in 0 until nodes.length) {
                val element = nodes.item(index) as org.w3c.dom.Element
                if (element.getAttribute("name") == key) return element.textContent.trim()
            }
            throw AssertionError("Missing Indonesian string '$key' in $file")
        }

        val appExpected = mapOf(
            "settings_search_hint" to "Cari pengaturan",
            "auto_empty_liked_title" to "Belum ada lagu yang disukai",
            "cast_dialog_subtitle" to "Putar melalui Chromecast atau speaker Google Cast",
            "switch_to_grid_view" to "Beralih ke tampilan kisi",
            "listen_together_server_online" to "Daring · %1\$d ms",
            "queue_like_sign_in" to "Masuk untuk menyukai lagu daring",
            "audio_pipeline_verdict_dsd_pcm" to "Tidak — DSD dikonversi ke PCM",
            "audio_pipeline_route" to "Rute",
            "audio_pipeline_usb_capability" to "Kemampuan perangkat USB",
            "audio_pipeline_fallback" to "Penyesuaian keluaran",
            "audio_pipeline_verdict_converted_downstream" to "dikonversi pada tahap berikutnya",
            "audio_pipeline_bluetooth_hearing_aid" to "Alat bantu dengar",
        )
        appExpected.forEach { (key, expected) ->
            assertEquals("Incorrect Indonesian Android string: $key", expected, value(appStrings, key))
        }

        val sharedExpected = mapOf(
            "audio_output" to "Keluaran audio",
            "lyrics_offset_description" to "Nilai positif membuat lirik muncul lebih lambat",
            "personal_phone" to "Ponsel milik %1\$s",
            "player_lyrics_background_title" to "Latar belakang lirik",
            "player_lyrics_background_description" to "Pilih tampilan latar untuk lirik layar penuh.",
            "player_lyrics_background_dynamic_title" to "Dinamis (Kawarp)",
            "player_lyrics_background_artist_image_title" to "Gambar artis",
            "player_lyrics_background_cover_art_title" to "Sampul album",
            "player_lyrics_background_cover_colors_title" to "Warna sampul",
            "player_lyrics_background_image_blur" to "Buramkan gambar",
            "close" to "Tutup",
        )
        sharedExpected.forEach { (key, expected) ->
            assertEquals("Incorrect Indonesian shared player string: $key", expected, value(sharedStrings, key))
        }
    }

    @Test
    fun previouslyMissedUiSurfacesDoNotHardcodeEnglishLabels() {
        val workingDirectory = File(".").canonicalFile
        val projectRoot = if (File(workingDirectory, "sharedUi").isDirectory) {
            workingDirectory
        } else {
            workingDirectory.parentFile ?: workingDirectory
        }
        val sourceChecks = mapOf(
            "sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/LyricsBackgroundSheet.kt" to listOf(
                "title = \"Lyrics background\"",
                "text = \"Choose how the fullscreen lyrics are backed\"",
                "Animated colour mesh that slowly drifts",
                "Artist photography behind the lyrics",
                "text = \"Image blur\"",
                "contentDescription = \"Selected\"",
            ),
            "sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/PlayerDrawer.kt" to
                listOf("contentDescription = \"Close\""),
            "sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/MusicVideoLayout.kt" to
                listOf("?: \"Auto\""),
            "app/src/main/java/com/music/bitchord/ui/components/AudioPopupCard.kt" to
                listOf("contentDescription = \"Close\""),
            "app/src/main/java/com/music/bitchord/ui/components/AudioPipelineDialog.kt" to listOf(
                "\"System Managed\"",
                "\"USB Device Capability\"",
                "PipelineRow(\"Route\"",
                "PipelineRow(\"Fallback\"",
                "\"No — loudness normalization\"",
                "\"No — equalizer\"",
                "\"No — spatial audio\"",
            ),
        )

        sourceChecks.forEach { (relativePath, forbiddenLiterals) ->
            val file = File(projectRoot, relativePath)
            assertTrue("Source file must exist: $relativePath", file.exists())
            val source = file.readText()
            forbiddenLiterals.forEach { literal ->
                assertFalse(
                    "$relativePath still hardcodes user-visible English text: $literal",
                    source.contains(literal),
                )
            }
        }
    }

    @Test
    fun supportedLanguages_containsOnlyEnglishAndIndonesian() {
        assertEquals(listOf("en", "id"), SUPPORTED_LANGUAGES.map { it.tag })
        assertEquals(R.string.english, languageDisplayNameRes("en"))
        assertEquals(R.string.indonesian, languageDisplayNameRes("id"))
        assertEquals(R.string.indonesian, languageDisplayNameRes("in"))
        // Previously supported locales now resolve to the English fallback.
        assertEquals(R.string.english, languageDisplayNameRes("vi"))
    }

    @Test
    fun localesConfig_matchesSupportedLanguages() {
        val projectRoot = File(".").canonicalFile
        val resDir = if (File(projectRoot, "app/src/main/res").exists()) {
            File(projectRoot, "app/src/main/res")
        } else {
            File(projectRoot, "src/main/res")
        }
        val localesConfigFile = File(resDir, "xml/locales_config.xml")
        assertTrue("locales_config.xml must exist", localesConfigFile.exists())

        val factory = DocumentBuilderFactory.newInstance()
        val builder = factory.newDocumentBuilder()
        val doc = builder.parse(localesConfigFile)
        val localeNodes = doc.getElementsByTagName("locale")

        val configuredLocales = mutableListOf<String>()
        for (i in 0 until localeNodes.length) {
            val node = localeNodes.item(i)
            val name = node.attributes.getNamedItem("android:name")?.nodeValue
            if (name != null) configuredLocales.add(name)
        }

        assertEquals(SUPPORTED_LANGUAGES.map { it.tag }, configuredLocales)
    }
}
