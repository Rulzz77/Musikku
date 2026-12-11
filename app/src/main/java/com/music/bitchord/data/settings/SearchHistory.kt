package com.music.bitchord.data.settings

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import com.music.bitchord.data.model.SearchHistoryEntity
import com.music.bitchord.data.model.withCorrectedType
import com.music.bitchord.data.preserveCorruptSnapshot

/**
 * What's been searched for lately, kept on this device only.
 *
 * YouTube Music has an account-level search history, but reading it back needs
 * a separate signed-in call on every keystroke's worth of empty query — and it
 * would be wrong for a signed-out user. A local list is instant, works either
 * way, and is what Spotify and Apple Music show in the same spot.
 *
 * Stored as JSON rather than a delimited string: a query can contain any
 * character, separators included.
 */
object SearchHistory {

    /** Deep enough to be useful, shallow enough that the list stays scannable. */
    private const val MAX_ENTRIES = 20

    private lateinit var prefs: SharedPreferences
    @Volatile private var historyPersistenceBlocked = false
    @Volatile private var addonPersistenceBlocked = false
    private val json = Json
    private val serializer = ListSerializer(SearchHistoryEntity.serializer())
    private val addonSerializer = ListSerializer(String.serializer())

    private val _recent = MutableStateFlow<List<SearchHistoryEntity>>(emptyList())

    /** Most recent first. */
    val recent: StateFlow<List<SearchHistoryEntity>> = _recent.asStateFlow()

    private val _addonRecent = MutableStateFlow<List<String>>(emptyList())

    /**
     * What was typed into the Addons search, most recent first. Text only: an
     * addon search has no entity worth remembering, and re-running the words
     * is what a tap on it should do.
     */
    val addonRecent: StateFlow<List<String>> = _addonRecent.asStateFlow()

    fun recordAddonQuery(query: String) {
        val text = query.trim()
        if (text.isEmpty()) return
        saveAddon((listOf(text) + _addonRecent.value.filterNot { it.equals(text, ignoreCase = true) }).take(MAX_ENTRIES))
    }

    fun removeAddonQuery(query: String) = saveAddon(_addonRecent.value.filterNot { it == query })

    fun clearAddonQueries() = saveAddon(emptyList())

    private fun saveAddon(value: List<String>) {
        _addonRecent.value = value
        if (!addonPersistenceBlocked) {
            prefs.edit().putString(KEY_ADDON_HISTORY, json.encodeToString(addonSerializer, value)).apply()
        }
    }

    fun init(context: Context) {
        prefs = context.getSharedPreferences("bitchord_settings", Context.MODE_PRIVATE)
        historyPersistenceBlocked = false
        addonPersistenceBlocked = false
        reload()
    }

    internal fun initForTesting(testPrefs: SharedPreferences) {
        prefs = testPrefs
        historyPersistenceBlocked = false
        addonPersistenceBlocked = false
        reload()
    }

    /**
     * Re-reads the list off disk.
     *
     * This shares its preference file with [AppSettings], so an import replaces
     * what is stored here without ever calling [record] — and the flow above
     * would otherwise go on serving the list the old device had.
     */
    fun reload() {
        if (!this::prefs.isInitialized) return
        val historyRead = runCatching { prefs.getString(KEY_HISTORY, null) }
        val historyRaw = historyRead.getOrNull()
        if (historyRead.isFailure) {
            historyPersistenceBlocked = true
            _recent.value = emptyList()
        } else if (historyRaw == null) {
            historyPersistenceBlocked = false
            _recent.value = emptyList()
        } else {
            val decoded = runCatching {
                json.decodeFromString(serializer, historyRaw).map { it.withCorrectedType() }
            }
            _recent.value = decoded.getOrElse {
                historyPersistenceBlocked = !prefs.preserveCorruptSnapshot(KEY_HISTORY, historyRaw)
                emptyList()
            }
            if (decoded.isSuccess) historyPersistenceBlocked = false
        }

        val addonRead = runCatching { prefs.getString(KEY_ADDON_HISTORY, null) }
        val addonRaw = addonRead.getOrNull()
        if (addonRead.isFailure) {
            addonPersistenceBlocked = true
            _addonRecent.value = emptyList()
        } else if (addonRaw == null) {
            addonPersistenceBlocked = false
            _addonRecent.value = emptyList()
        } else {
            val decoded = runCatching { json.decodeFromString(addonSerializer, addonRaw) }
            _addonRecent.value = decoded.getOrElse {
                addonPersistenceBlocked = !prefs.preserveCorruptSnapshot(KEY_ADDON_HISTORY, addonRaw)
                emptyList()
            }
            if (decoded.isSuccess) addonPersistenceBlocked = false
        }
    }

    /**
     * Records [entity], or moves it back to the top if it's already there.
     * Matching is by id so re-tapping an existing entity updates its timestamp.
     */
    fun record(entity: SearchHistoryEntity) {
        val deduped = _recent.value.filterNot { it.id.equals(entity.id, ignoreCase = true) }
        save((listOf(entity) + deduped).take(MAX_ENTRIES))
    }

    fun remove(id: String) {
        save(_recent.value.filterNot { it.id.equals(id, ignoreCase = true) })
    }

    fun clear() = save(emptyList())

    private fun save(value: List<SearchHistoryEntity>) {
        _recent.value = value
        if (!historyPersistenceBlocked) {
            prefs.edit().putString(KEY_HISTORY, json.encodeToString(serializer, value)).apply()
        }
    }

    private const val KEY_HISTORY = "search_history"
    private const val KEY_ADDON_HISTORY = "addon_search_history"
}
