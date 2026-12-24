package com.music.bitchord.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.data.model.PlaylistPrivacy
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.spotify.SpotifyImportTrack
import com.music.bitchord.data.spotify.SpotifyImporter
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val IMPORT_LANGUAGES = listOf(
    "Tamil",
    "Telugu",
    "Kannada",
    "Malayalam",
    "Hindi",
    "English",
    "Multilingual",
    "No Preference",
    "Manual / Other",
)

/**
 * Paste a Spotify playlist link, match its songs on YouTube Music, keep the result.
 *
 * The same frosted card as the addon editor, rather than a Material dialog.
 * The "who can see it" row exists only for [signedIn]: it is a YouTube Music
 * setting, and a playlist kept on this device has no audience to choose.
 * Songs that matched nothing are listed once the playlist is made, instead of
 * being dropped without a word.
 */
@OptIn(ExperimentalHazeMaterialsApi::class)
@Composable
fun SpotifyImportAlert(
    hazeState: HazeState,
    signedIn: Boolean,
    /** Called once the songs are matched; [privacy] is meaningful only when signed in. */
    onImported: (title: String, privacy: PlaylistPrivacy, songs: List<Song>) -> Unit,
    onDismiss: () -> Unit,
    onImportFile: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    var privacy by remember { mutableStateOf(PlaylistPrivacy.PRIVATE) }
    var selectedLanguage by remember { mutableStateOf("No Preference") }
    var customLanguageInput by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var unmatched by remember { mutableStateOf<List<SpotifyImportTrack>?>(null) }
    var lookupFailedTracks by remember { mutableStateOf<List<SpotifyImportTrack>>(emptyList()) }
    var importTitle by remember { mutableStateOf<String?>(null) }
    var sourceTrackCount by remember { mutableStateOf(0) }
    var resolvedSongs by remember { mutableStateOf<List<Song>>(emptyList()) }
    var submitted by remember { mutableStateOf(false) }
    var editingMissing by remember { mutableStateOf<SpotifyImportTrack?>(null) }
    var replacementQuery by remember { mutableStateOf("") }
    var replacementCandidates by remember { mutableStateOf<List<Song>>(emptyList()) }
    var replacementSearching by remember { mutableStateOf(false) }
    var replacementSearched by remember { mutableStateOf(false) }
    var replacementError by remember { mutableStateOf<String?>(null) }

    fun effectiveLanguage(): String? = if (selectedLanguage == "Manual / Other") {
        customLanguageInput.trim().ifBlank { null }
    } else selectedLanguage

    fun finishImport() {
        val title = importTitle ?: return
        if (submitted || resolvedSongs.isEmpty()) return
        submitted = true
        onImported(title, privacy, resolvedSongs)
        onDismiss()
    }

    fun closeReplacementEditor() {
        editingMissing = null
        replacementQuery = ""
        replacementCandidates = emptyList()
        replacementSearching = false
        replacementSearched = false
        replacementError = null
    }

    fun openReplacementEditor(track: SpotifyImportTrack) {
        editingMissing = track
        replacementQuery = SpotifyImporter.replacementSearchQuery(track)
        replacementCandidates = emptyList()
        replacementSearching = false
        replacementSearched = false
        replacementError = null
    }

    fun searchReplacement() {
        val track = editingMissing ?: return
        val query = replacementQuery.trim()
        if (query.isEmpty() || replacementSearching || working) return
        replacementSearching = true
        replacementCandidates = emptyList()
        replacementSearched = false
        replacementError = null
        scope.launch {
            try {
                val candidates = SpotifyImporter.searchReplacementCandidates(query)
                if (editingMissing == track && replacementQuery.trim() == query) {
                    replacementCandidates = candidates
                    replacementSearched = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (editingMissing == track && replacementQuery.trim() == query) {
                    replacementError = e.message ?: context.getString(R.string.spotify_import_failed, "")
                    replacementSearched = true
                }
            } finally {
                if (editingMissing == track) replacementSearching = false
            }
        }
    }

    fun selectReplacement(song: Song) {
        val original = editingMissing ?: return
        val videoId = song.videoId.trim()
        if (videoId.isEmpty()) return
        val knownIds = resolvedSongs.mapNotNullTo(HashSet()) { it.videoId.trim().takeIf(String::isNotEmpty) }
        if (knownIds.add(videoId)) {
            resolvedSongs = resolvedSongs + song
        }
        unmatched = unmatched.orEmpty().filterNot { it == original }
        lookupFailedTracks = lookupFailedTracks.filterNot { it == original }
        // A deliberate selection is a trusted positive mapping for the same
        // Spotify track in later imports, respecting the selected language.
        SpotifyImporter.rememberManualMatch(original, song, effectiveLanguage())
        closeReplacementEditor()
    }

    fun retryMissing() {
        val missed = unmatched.orEmpty()
        if (missed.isEmpty() || working) return
        working = true
        failed = false
        lookupFailedTracks = emptyList()
        status = context.getString(R.string.spotify_import_matching, 0, missed.size)
        scope.launch {
            try {
                val (newSongs, stillMissing) = SpotifyImporter.resolveToSongsWithDiagnostics(
                    missed,
                    effectiveLanguage(),
                    onLookupFailures = { lookupFailedTracks = it },
                ) { done, total ->
                    status = context.getString(R.string.spotify_import_matching, done, total)
                }
                val knownIds = resolvedSongs.mapNotNullTo(HashSet()) { it.videoId.takeIf(String::isNotBlank) }
                val uniqueSongs = newSongs.filter { song ->
                    song.videoId.isNotBlank() && knownIds.add(song.videoId)
                }
                resolvedSongs = resolvedSongs + uniqueSongs
                unmatched = stillMissing
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = context.getString(R.string.spotify_import_failed, e.message.orEmpty())
                failed = true
            } finally {
                working = false
            }
        }
    }

    fun start() {
        val collection = SpotifyImporter.extractCollectionRef(link)
        if (collection == null) {
            status = context.getString(R.string.spotify_import_invalid)
            failed = true
            return
        }
        working = true
        failed = false
        lookupFailedTracks = emptyList()
        status = context.getString(R.string.spotify_import_fetching)
        scope.launch {
            try {
                val (name, tracks) = SpotifyImporter.fetchCollectionTracks(collection)
                val (songs, missed) = SpotifyImporter.resolveToSongsWithDiagnostics(
                    tracks,
                    effectiveLanguage(),
                    onLookupFailures = { lookupFailedTracks = it },
                ) { done, total ->
                    status = context.getString(R.string.spotify_import_matching, done, total)
                }
                if (songs.isEmpty() && missed.isEmpty()) error(context.getString(R.string.spotify_import_none))
                importTitle = name
                sourceTrackCount = tracks.size
                resolvedSongs = songs
                unmatched = missed
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = context.getString(R.string.spotify_import_failed, e.message.orEmpty())
                failed = true
            }
            working = false
        }
    }

    AlertScaffold(hazeState = hazeState, onDismiss = {
        if (!working && !replacementSearching) onDismiss()
    }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 19.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.spotify_import_title),
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, fontWeight = FontWeight.W600),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            val missed = unmatched
            if (missed != null) {
                val unmatchedSummary = buildString {
                    append(stringResource(R.string.spotify_import_unmatched, missed.size))
                    if (lookupFailedTracks.isNotEmpty()) {
                        append("\n")
                        append(stringResource(R.string.spotify_import_lookup_failures, lookupFailedTracks.size))
                    }
                }
                Text(
                    text = if ((working || failed) && status != null) status.orEmpty()
                    else unmatchedSummary,
                    modifier = Modifier.padding(top = 4.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 17.sp),
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(R.string.spotify_import_ready_summary, resolvedSongs.size, sourceTrackCount),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 200.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    missed.forEach { track ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = track.title,
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (track.artist.isNotBlank()) {
                                    Text(
                                        text = track.artist,
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            TextButton(
                                onClick = { openReplacementEditor(track) },
                                enabled = !working && !replacementSearching,
                            ) {
                                Text(stringResource(R.string.search))
                            }
                        }
                    }
                }

                editingMissing?.let { track ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "${track.title} · ${track.artist}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        OutlinedTextField(
                            value = replacementQuery,
                            onValueChange = {
                                replacementQuery = it
                                replacementCandidates = emptyList()
                                replacementSearched = false
                                replacementError = null
                            },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text(stringResource(R.string.search)) },
                            singleLine = true,
                            enabled = !replacementSearching && !working,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { searchReplacement() }),
                        )
                        when {
                            replacementSearching -> Box(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(24.dp))
                            }
                            replacementError != null -> Text(
                                text = replacementError.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            replacementSearched && replacementCandidates.isEmpty() -> Text(
                                text = stringResource(R.string.no_results),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 190.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            replacementCandidates.forEach { candidate ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(9.dp))
                                        .clickable(enabled = !replacementSearching) { selectReplacement(candidate) }
                                        .padding(vertical = 6.dp, horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    AsyncImage(
                                        model = candidate.thumbnailUrl,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(44.dp)
                                            .clip(RoundedCornerShape(7.dp))
                                            .background(MaterialTheme.colorScheme.surfaceVariant),
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = candidate.title,
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = listOf(candidate.artist, candidate.durationText.orEmpty())
                                                .filter(String::isNotBlank)
                                                .joinToString(" · "),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                        TextButton(
                            onClick = ::closeReplacementEditor,
                            enabled = !replacementSearching,
                            modifier = Modifier.align(Alignment.End),
                        ) {
                            Text(stringResource(R.string.cancel))
                        }
                    }
                }
            } else {
                Text(
                    text = status ?: stringResource(
                        if (signedIn) R.string.spotify_import_description
                        else R.string.spotify_import_description_local,
                    ),
                    modifier = Modifier.padding(top = 4.dp, bottom = 14.dp),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 17.sp),
                    color = when {
                        status == null -> MaterialTheme.colorScheme.onSurface
                        failed -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.primary
                    },
                    textAlign = TextAlign.Center,
                )
                PillTextField(
                    value = link,
                    onValueChange = {
                        link = it
                        if (failed) {
                            status = null
                            failed = false
                        }
                    },
                    placeholder = stringResource(R.string.spotify_import_hint),
                    enabled = !working,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (link.isNotBlank() && !working) start() }),
                )
                Text(
                    text = stringResource(R.string.spotify_import_language_preference),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 14.dp, bottom = 6.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    IMPORT_LANGUAGES.forEach { lang ->
                        val selected = lang == selectedLanguage
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(percent = 50))
                                .background(
                                    if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.surfaceVariant,
                                )
                                .clickable(enabled = !working) {
                                    selectedLanguage = lang
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = lang,
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.sp),
                                color = if (selected) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (selectedLanguage == "Manual / Other") {
                    Spacer(Modifier.height(8.dp))
                    PillTextField(
                        value = customLanguageInput,
                        onValueChange = { customLanguageInput = it },
                        placeholder = stringResource(R.string.spotify_import_language_hint),
                        enabled = !working,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Done),
                    )
                }
                if (signedIn) {
                    Text(
                        text = stringResource(R.string.who_can_see_it),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 14.dp, bottom = 6.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PlaylistPrivacy.entries.forEach { option ->
                            val selected = option == privacy
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(percent = 50))
                                    .background(
                                        if (selected) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.surfaceVariant,
                                    )
                                    .clickable(enabled = !working) { privacy = option }
                                    .padding(vertical = 7.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = option.label,
                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                    color = if (selected) MaterialTheme.colorScheme.onPrimary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
        AlertRule()
        if (unmatched != null && editingMissing != null) {
            AlertAction(
                label = stringResource(R.string.search),
                emphasised = true,
                onClick = ::searchReplacement,
                enabled = !working && !replacementSearching && replacementQuery.isNotBlank(),
            )
            AlertRule()
            AlertAction(
                label = stringResource(R.string.cancel),
                emphasised = false,
                onClick = ::closeReplacementEditor,
                enabled = !replacementSearching,
            )
        } else if (unmatched != null) {
            AlertAction(
                label = stringResource(R.string.spotify_import_retry_missing_tracks),
                emphasised = false,
                onClick = ::retryMissing,
                enabled = !working && unmatched.orEmpty().isNotEmpty(),
            )
            AlertRule()
            AlertAction(
                label = stringResource(R.string.spotify_import_import_matched_tracks),
                emphasised = true,
                onClick = ::finishImport,
                enabled = !working && resolvedSongs.isNotEmpty(),
            )
            AlertRule()
            AlertAction(
                label = stringResource(R.string.cancel),
                emphasised = false,
                onClick = onDismiss,
                enabled = !working,
            )
        } else {
            AlertAction(
                label = stringResource(R.string.playlist_import_choose_file),
                emphasised = false,
                onClick = onImportFile,
                enabled = !working,
            )
            AlertRule()
            AlertAction(
                label = stringResource(R.string.spotify_import_button),
                emphasised = true,
                onClick = ::start,
                enabled = link.isNotBlank() && !working,
            )
            AlertRule()
            AlertAction(
                label = stringResource(R.string.cancel),
                emphasised = false,
                onClick = onDismiss,
                enabled = !working,
            )
        }
    }
}
