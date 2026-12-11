package com.music.bitchord.data.settings

import android.content.SharedPreferences
import com.music.bitchord.data.model.EntityType
import com.music.bitchord.data.model.SearchHistoryEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchHistoryPersistenceTest {

    @Test
    fun `corrupt track search history is snapshotted before a later query is stored`() {
        val prefs = FakeSharedPreferences()
        val damaged = """[{"id":"""
        prefs.edit().putString("search_history", damaged).commit()
        SearchHistory.initForTesting(prefs)

        assertTrue(SearchHistory.recent.value.isEmpty())
        assertEquals(damaged, prefs.getString("search_history.recovery.1", null))

        SearchHistory.record(
            SearchHistoryEntity(
                id = "track-1",
                title = "Song",
                subtitle = "Artist",
                artworkUrl = null,
                entityType = EntityType.TRACK,
            ),
        )

        assertTrue(prefs.getString("search_history", null).orEmpty().contains("track-1"))
        assertEquals(damaged, prefs.getString("search_history.recovery.1", null))
    }

    @Test
    fun `corrupt addon history is preserved before a replacement query is stored`() {
        val prefs = FakeSharedPreferences()
        val damaged = """["old query","""
        prefs.edit().putString("addon_search_history", damaged).commit()
        SearchHistory.initForTesting(prefs)

        assertTrue(SearchHistory.addonRecent.value.isEmpty())
        assertEquals(damaged, prefs.getString("addon_search_history.recovery.1", null))

        SearchHistory.recordAddonQuery("new query")

        assertTrue(prefs.getString("addon_search_history", null).orEmpty().contains("new query"))
        assertEquals(damaged, prefs.getString("addon_search_history.recovery.1", null))
    }

    @Test
    fun `track search history remains read only when all recovery slots are occupied`() {
        val prefs = FakeSharedPreferences()
        val damaged = """not-json"""
        val edit = prefs.edit().putString("search_history", damaged)
        for (index in 1..5) edit.putString("search_history.recovery.$index", "older-$index")
        edit.commit()
        SearchHistory.initForTesting(prefs)

        SearchHistory.record(
            SearchHistoryEntity(
                id = "new-track",
                title = "New Song",
                subtitle = "Artist",
                artworkUrl = null,
                entityType = EntityType.TRACK,
            ),
        )

        assertEquals(damaged, prefs.getString("search_history", null))
    }

    private class FakeSharedPreferences : SharedPreferences {
        private val data = mutableMapOf<String, Any?>()

        override fun getAll(): Map<String, *> = HashMap(data)
        override fun getString(key: String?, defValue: String?): String? =
            data[key] as? String ?: defValue

        override fun getStringSet(key: String?, defValues: Set<String>?): Set<String>? =
            data[key] as? Set<String> ?: defValues

        override fun getInt(key: String?, defValue: Int): Int =
            (data[key] as? Number)?.toInt() ?: defValue

        override fun getLong(key: String?, defValue: Long): Long =
            (data[key] as? Number)?.toLong() ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float =
            (data[key] as? Number)?.toFloat() ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            data[key] as? Boolean ?: defValue

        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = FakeEditor(this)

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) {}

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) {}

        private class FakeEditor(private val prefs: FakeSharedPreferences) : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private val removed = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putStringSet(key: String?, values: Set<String>?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = values
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) removed += key
            }

            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) prefs.data.clear()
                removed.forEach(prefs.data::remove)
                prefs.data.putAll(pending)
            }
        }
    }
}
