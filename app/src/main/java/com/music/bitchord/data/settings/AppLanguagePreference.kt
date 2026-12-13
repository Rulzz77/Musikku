package com.music.bitchord.data.settings

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.music.bitchord.data.LocaleTags

/**
 * Keeps an explicit app-language choice independent of the device language.
 *
 * AppCompat remains the source of truth when Android or AppCompat already has
 * an application locale. The private preference is a recovery copy: it lets us
 * restore a choice made in the in-app picker before the first Activity creates
 * its Compose content, even on installs where AppCompat's locale auto-storage
 * has not yet been restored.
 */
object AppLanguagePreference {
    private const val PREFERENCES = "musikku_app_language"
    private const val KEY_TAG = "selected_tag"
    private val supportedTags = setOf("en", "id")

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    private fun supportedTag(raw: String?): String? =
        raw?.takeIf { it.isNotBlank() }
            ?.let(LocaleTags::normalizeAppTag)
            ?.takeIf { it in supportedTags }

    private fun save(context: Context, tag: String) {
        preferences(context).edit().putString(KEY_TAG, tag).apply()
    }

    /** The selected app locale, or null when the app follows the device locale. */
    fun selectedTag(context: Context): String? {
        val current = AppCompatDelegate.getApplicationLocales().get(0)?.toLanguageTag()
        if (!current.isNullOrBlank()) {
            val normalized = supportedTag(current)
            if (normalized != null) save(context, normalized)
            return normalized
        }
        return supportedTag(preferences(context).getString(KEY_TAG, null))
    }

    /** Saves an explicit choice before asking AppCompat to apply it. */
    fun select(context: Context, languageTag: String) {
        val normalized = supportedTag(languageTag) ?: return
        save(context, normalized)
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(normalized))
    }

    /**
     * Restores the explicit choice before MainActivity builds its first
     * composition. A locale already selected by Android/AppCompat wins, so
     * changing the language from Android's App info screen remains respected.
     */
    fun applySaved(context: Context) {
        val current = AppCompatDelegate.getApplicationLocales().get(0)?.toLanguageTag()
        if (!current.isNullOrBlank()) {
            supportedTag(current)?.let { save(context, it) }
            return
        }

        val saved = supportedTag(preferences(context).getString(KEY_TAG, null)) ?: return
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(saved))
    }
}
