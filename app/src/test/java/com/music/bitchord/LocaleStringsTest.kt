package com.music.bitchord

import com.music.bitchord.ui.components.SUPPORTED_LANGUAGES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Every language the app offers must translate every key in values/strings.xml. A missing key
 * doesn't crash, it silently falls back to English mid-screen, so this catches it at test time.
 */
@RunWith(Parameterized::class)
class LocaleStringsTest(private val tag: String) {

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun locales(): List<String> = SUPPORTED_LANGUAGES.map { it.tag }.filter { it != "en" }

        private val resDir: File by lazy {
            val projectRoot = File(".").canonicalFile
            if (File(projectRoot, "app/src/main/res").exists()) {
                File(projectRoot, "app/src/main/res")
            } else {
                File(projectRoot, "src/main/res")
            }
        }

        private fun parse(file: File): Document =
            DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)

        /** Keys that need translating: `translatable="false"` entries are excluded. */
        private fun translatableKeys(doc: Document): Set<String> {
            val keys = mutableSetOf<String>()
            for (tagName in listOf("string", "plurals", "string-array")) {
                val nodes = doc.getElementsByTagName(tagName)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as Element
                    if (element.getAttribute("translatable") == "false") continue
                    val name = element.getAttribute("name")
                    if (name.isNotEmpty()) keys.add(name)
                }
            }
            return keys
        }


        /** Keys explicitly exempt from translation should be product names only. */
        private fun nonTranslatableKeys(doc: Document): Set<String> {
            val keys = mutableSetOf<String>()
            for (tagName in listOf("string", "plurals", "string-array")) {
                val nodes = doc.getElementsByTagName(tagName)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as Element
                    if (element.getAttribute("translatable") != "false") continue
                    val name = element.getAttribute("name")
                    if (name.isNotEmpty()) keys.add(name)
                }
            }
            return keys
        }

        private val baseKeys: Set<String> by lazy {
            translatableKeys(parse(File(resDir, "values/strings.xml")))
        }

        /**
         * App language tags are BCP-47 (`zh-CN` / `zh-TW`) while Android
         * resource directories use `-r` regions (`values-zh`, `values-zh-rTW`).
         * Mirrors what Android resolves at runtime: Simplified is the bare
         * `zh` catalogue, Traditional is `zh-rTW`.
         */
        internal fun tagToQualifier(tag: String): String = when (tag) {
            "zh-CN" -> "zh"
            "zh-TW" -> "zh-rTW"
            else -> tag
        }
    }

    @Test
    fun onlyEnglishAndIndonesianAreOffered() {
        assertEquals(listOf("en", "id"), SUPPORTED_LANGUAGES.map { it.tag })
    }


    @Test
    fun onlyBrandNamesAreExemptFromTranslation() {
        val base = parse(File(resDir, "values/strings.xml"))
        assertEquals(setOf("search_source_youtube"), nonTranslatableKeys(base))
    }


    @Test
    fun sharedUiStrings_haveMatchingEnglishAndIndonesianKeys() {
        val projectRoot = resDir.parentFile.parentFile.parentFile.parentFile
        val sharedResources = File(projectRoot, "sharedUi/src/commonMain/composeResources")
        val englishFile = File(sharedResources, "values/strings.xml")
        val indonesianFile = File(sharedResources, "values-id/strings.xml")

        assertTrue("Shared English Compose strings must exist", englishFile.exists())
        assertTrue("Shared Indonesian Compose strings must exist", indonesianFile.exists())

        val englishKeys = translatableKeys(parse(englishFile))
        val indonesianKeys = translatableKeys(parse(indonesianFile))
        val missing = englishKeys - indonesianKeys
        val extra = indonesianKeys - englishKeys

        assertTrue("Indonesian Compose resources are missing: $missing", missing.isEmpty())
        assertTrue("Indonesian Compose resources contain unexpected keys: $extra", extra.isEmpty())
    }

    @Test
    fun strings_containsAllBaseKeys() {
        val qualifier = tagToQualifier(tag)
        val localeFile = File(resDir, "values-$qualifier/strings.xml")
        assertTrue("values-$qualifier/strings.xml must exist (for language tag $tag)", localeFile.exists())

        val missingKeys = baseKeys - translatableKeys(parse(localeFile))
        assertTrue(
            "values-$qualifier/strings.xml (language $tag) is missing ${missingKeys.size} keys from values/strings.xml: $missingKeys",
            missingKeys.isEmpty(),
        )
    }
    @Test
    fun settingsHomeLabels_haveIndonesianTranslations() {
        val document = parse(File(resDir, "values-id/strings.xml"))
        val values = buildMap {
            val nodes = document.getElementsByTagName("string")
            for (i in 0 until nodes.length) {
                val element = nodes.item(i) as Element
                put(element.getAttribute("name"), element.textContent.trim())
            }
        }
        val expected = mapOf(
            "settings" to "Pengaturan",
            "settings_search_hint" to "Cari pengaturan",
            "quick_access" to "Akses cepat",
            "theme" to "Tema",
            "check_for_updates" to "Periksa pembaruan",
            "account_integrations" to "Akun & integrasi",
            "not_signed_in" to "Belum masuk",
            "listen_together" to "Dengar bersama",
            "audio_quality" to "Kualitas audio",
            "source" to "Sumber",
            "direct_source_stream" to "Streaming langsung dari sumber",
            "on_wifi" to "Saat Wi-Fi",
            "on_mobile_data" to "Saat data seluler",
        )
        for ((key, translated) in expected) {
            assertEquals("values-id/strings.xml: $key", translated, values[key])
        }
    }

}
