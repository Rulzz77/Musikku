package com.music.bitchord.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.ROW_ART_PX
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.stats.ArtistFacts
import com.music.bitchord.data.stats.ListeningStats
import com.music.bitchord.data.stats.ReplayPeriod
import com.music.bitchord.data.stats.SmartPlaylistItem
import com.music.bitchord.data.stats.SmartPlaylistMatchMode
import com.music.bitchord.data.stats.SmartPlaylistRule
import com.music.bitchord.data.stats.SmartPlaylistSort
import com.music.bitchord.data.stats.SmartPlaylists
import com.music.bitchord.data.stats.buildSmartPlaylistItems
import com.music.bitchord.data.stats.nextSmartPlaylistRefreshAt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

/**
 * The Library already has a dedicated, richer Baru Diputar preview above.
 * Keep the built-in rule available to the stats engine, but don't show the
 * same destination again in the Smart Playlists carousel.
 */
internal fun visibleLibrarySmartPlaylistItems(items: List<SmartPlaylistItem>): List<SmartPlaylistItem> =
    items.filterNot { it.id == "recently_played" }

/**
 * Compact, Library-native entry to dynamic playlists. The cards are generated
 * from the existing listening aggregates; only custom rules are persisted.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SmartPlaylistsSection(
    onPlay: (String, List<Song>) -> Unit,
    onSongClick: (Song) -> Unit,
    modifier: Modifier = Modifier,
) {
    val rules by SmartPlaylists.rules.collectAsStateWithLifecycle()
    val storageReadOnly by SmartPlaylists.isReadOnly.collectAsStateWithLifecycle()
    val revision by ListeningStats.revision.collectAsStateWithLifecycle()
    val artistRevision by ArtistFacts.revision.collectAsStateWithLifecycle()
    var summary by remember { mutableStateOf<com.music.bitchord.data.stats.ReplaySummary?>(null) }
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    var playlistItems by remember { mutableStateOf<List<SmartPlaylistItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var editorOpen by remember { mutableStateOf(false) }
    var editingRule by remember { mutableStateOf<SmartPlaylistRule?>(null) }
    var selectedPlaylist by remember { mutableStateOf<SmartPlaylistItem?>(null) }
    val detailSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val detailScope = rememberCoroutineScope()

    LaunchedEffect(revision) {
        // Coalesce rapid playback-stat writes; the list does not need to
        // rebuild every time a short listening sample is flushed.
        delay(350)
        loading = summary == null
        summary = ListeningStats.summary(ReplayPeriod.ALL_TIME)
        loading = false
    }

    LaunchedEffect(summary, rules) {
        // Refresh only at an actual time-based membership boundary, rather
        // than polling every minute while nothing can change.
        while (true) {
            val before = System.currentTimeMillis()
            val next = nextSmartPlaylistRefreshAt(summary?.songs.orEmpty(), rules, before) ?: break
            delay((next - before).coerceAtLeast(1L))
            nowMs = System.currentTimeMillis()
        }
    }

    LaunchedEffect(summary, rules, artistRevision, nowMs) {
        playlistItems = withContext(Dispatchers.Default) {
            visibleLibrarySmartPlaylistItems(
                buildSmartPlaylistItems(
                    tracks = summary?.songs.orEmpty(),
                    rules = rules,
                    nowMs = nowMs,
                ),
            )
        }
    }

    Column(modifier = modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            val createPlaylist: () -> Unit = {
                editingRule = null
                editorOpen = true
            }
            val sectionHeading: @Composable () -> Unit = {
                Column {
                    Text(
                        text = stringResource(R.string.smart_playlists_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(R.string.smart_playlist_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (maxWidth < 400.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    sectionHeading()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        FilledTonalButton(
                            onClick = createPlaylist,
                            enabled = !storageReadOnly,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.smart_playlist_create))
                        }
                    }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { sectionHeading() }
                    FilledTonalButton(
                        onClick = createPlaylist,
                        enabled = !storageReadOnly,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.smart_playlist_create))
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        if (storageReadOnly) {
            Text(
                text = stringResource(R.string.smart_playlist_storage_read_only),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )
        }
        when {
            loading && summary == null -> {
                Text(
                    text = stringResource(R.string.smart_playlist_loading),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                )
            }
            playlistItems.isEmpty() -> {
                Text(
                    text = stringResource(R.string.smart_playlist_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                )
            }
            else -> {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(playlistItems, key = SmartPlaylistItem::id) { item ->
                        val title = when (item.id) {
                            "most_played" -> stringResource(R.string.smart_playlist_most_played)
                            "recently_played" -> stringResource(R.string.smart_playlist_recently_played)
                            "most_listened" -> stringResource(R.string.smart_playlist_most_listened)
                            "forgotten_tracks" -> stringResource(R.string.smart_playlist_forgotten)
                            else -> item.title
                        }
                        SmartPlaylistCard(
                            item = item,
                            title = title,
                            onOpen = { selectedPlaylist = item },
                            onEdit = {
                                editingRule = item.rule
                                editorOpen = true
                            },
                            editable = !storageReadOnly,
                        )
                    }
                }
            }
        }
    }


    selectedPlaylist?.let { item ->
        val title = when (item.id) {
            "most_played" -> stringResource(R.string.smart_playlist_most_played)
            "recently_played" -> stringResource(R.string.smart_playlist_recently_played)
            "most_listened" -> stringResource(R.string.smart_playlist_most_listened)
            "forgotten_tracks" -> stringResource(R.string.smart_playlist_forgotten)
            else -> item.title
        }
        ModalBottomSheet(
            onDismissRequest = { selectedPlaylist = null },
            sheetState = detailSheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 18.dp),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.smart_playlist_track_count, item.tracks.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (item.tracks.isNotEmpty()) {
                    FilledTonalButton(
                        onClick = {
                            val songs = item.tracks.map { it.song }
                            detailScope.launch {
                                detailSheetState.hide()
                                selectedPlaylist = null
                                onPlay(title, songs)
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.smart_playlist_play_all))
                    }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 560.dp),
                        contentPadding = PaddingValues(bottom = 18.dp),
                    ) {
                        itemsIndexed(
                            items = item.tracks,
                            key = { _, ranked -> ranked.song.videoId },
                        ) { index, ranked ->
                            SmartPlaylistTrackRow(
                                song = ranked.song,
                                rank = index + 1,
                                plays = ranked.plays,
                                onClick = {
                                    detailScope.launch {
                                        detailSheetState.hide()
                                        selectedPlaylist = null
                                        onSongClick(ranked.song)
                                    }
                                },
                            )
                        }
                    }
                } else {
                    Text(
                        text = stringResource(R.string.smart_playlist_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 22.dp, vertical = 20.dp),
                    )
                }
            }
        }
    }

    if (editorOpen) {
        val current = editingRule
        var name by remember(editorOpen, current?.id) { mutableStateOf(current?.name.orEmpty()) }
        var artist by remember(editorOpen, current?.id) { mutableStateOf(current?.artistContains.orEmpty()) }
        var genre by remember(editorOpen, current?.id) { mutableStateOf(current?.genreContains.orEmpty()) }
        var yearFrom by remember(editorOpen, current?.id) { mutableStateOf(current?.releaseYearFrom?.toString().orEmpty()) }
        var yearTo by remember(editorOpen, current?.id) { mutableStateOf(current?.releaseYearTo?.toString().orEmpty()) }
        var minimumDuration by remember(editorOpen, current?.id) { mutableStateOf(current?.minimumDurationMinutes?.toString().orEmpty()) }
        var maximumDuration by remember(editorOpen, current?.id) { mutableStateOf(current?.maximumDurationMinutes?.toString().orEmpty()) }
        var lastPlayedDays by remember(editorOpen, current?.id) { mutableStateOf(current?.lastPlayedWithinDays?.toString().orEmpty()) }
        var matchMode by remember(editorOpen, current?.id) { mutableStateOf(current?.matchMode ?: SmartPlaylistMatchMode.ALL) }
        var minimumPlays by remember(editorOpen, current?.id) {
            mutableStateOf(current?.minimumPlays?.coerceIn(1, 20) ?: 1)
        }
        var sort by remember(editorOpen, current?.id) {
            mutableStateOf(current?.sort ?: SmartPlaylistSort.MOST_PLAYED)
        }
        var validationError by remember(editorOpen, current?.id) { mutableStateOf<Int?>(null) }

        AlertDialog(
            onDismissRequest = { editorOpen = false },
            title = {
                Text(
                    stringResource(
                        if (current == null) R.string.smart_playlist_create
                        else R.string.smart_playlist_edit,
                    ),
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 520.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Text(
                        text = stringResource(R.string.smart_playlist_editor_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = name,
                        onValueChange = {
                            name = it.take(40)
                            validationError = null
                        },
                        label = { Text(stringResource(R.string.smart_playlist_name)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = artist,
                        onValueChange = { artist = it.take(80) },
                        label = { Text(stringResource(R.string.smart_playlist_artist_filter)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(value = genre, onValueChange = { genre = it.take(80) },
                        label = { Text(stringResource(R.string.smart_playlist_genre_filter)) }, singleLine = true,
                        modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(value = yearFrom, onValueChange = { yearFrom = it.filter(Char::isDigit).take(4) },
                            label = { Text(stringResource(R.string.smart_playlist_year_from)) }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = yearTo, onValueChange = { yearTo = it.filter(Char::isDigit).take(4) },
                            label = { Text(stringResource(R.string.smart_playlist_year_to)) }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(value = minimumDuration, onValueChange = { minimumDuration = it.filter(Char::isDigit).take(4) },
                            label = { Text(stringResource(R.string.smart_playlist_min_duration)) }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = maximumDuration, onValueChange = { maximumDuration = it.filter(Char::isDigit).take(4) },
                            label = { Text(stringResource(R.string.smart_playlist_max_duration)) }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                    OutlinedTextField(value = lastPlayedDays, onValueChange = { lastPlayedDays = it.filter(Char::isDigit).take(4) },
                        label = { Text(stringResource(R.string.smart_playlist_last_played_days)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Text(stringResource(R.string.smart_playlist_match_mode), style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        TextButton(onClick = { matchMode = SmartPlaylistMatchMode.ALL }) {
                            Text((if (matchMode == SmartPlaylistMatchMode.ALL) "✓ " else "") + stringResource(R.string.smart_playlist_match_all),
                                color = if (matchMode == SmartPlaylistMatchMode.ALL) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                        }
                        TextButton(onClick = { matchMode = SmartPlaylistMatchMode.ANY }) {
                            Text((if (matchMode == SmartPlaylistMatchMode.ANY) "✓ " else "") + stringResource(R.string.smart_playlist_match_any),
                                color = if (matchMode == SmartPlaylistMatchMode.ANY) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                        }
                    }
                    Text(
                        text = stringResource(R.string.smart_playlist_minimum_plays_value, minimumPlays),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Slider(
                        value = minimumPlays.toFloat(),
                        onValueChange = { minimumPlays = it.toInt().coerceIn(1, 20) },
                        valueRange = 1f..20f,
                        steps = 18,
                    )
                    Text(
                        text = stringResource(R.string.smart_playlist_sort),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        SmartPlaylistSort.entries.forEach { option ->
                            val selected = sort == option
                            TextButton(
                                onClick = { sort = option },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = (if (selected) "✓ " else "") + when (option) {
                                        SmartPlaylistSort.MOST_PLAYED -> stringResource(R.string.smart_playlist_sort_played)
                                        SmartPlaylistSort.RECENTLY_PLAYED -> stringResource(R.string.smart_playlist_sort_recent)
                                        SmartPlaylistSort.MOST_LISTENED -> stringResource(R.string.smart_playlist_sort_listened)
                                    },
                                    color = if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                    validationError?.let { errorId ->
                        Text(text = stringResource(errorId), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank() && !storageReadOnly,
                    onClick = {
                        val yearFromValue = yearFrom.toIntOrNull()
                        val yearToValue = yearTo.toIntOrNull()
                        val minimumDurationValue = minimumDuration.toIntOrNull()
                        val maximumDurationValue = maximumDuration.toIntOrNull()
                        val lastPlayedDaysValue = lastPlayedDays.toIntOrNull()
                        val valid =
                            (yearFrom.isBlank() || yearFromValue?.let { it in 1888..2100 } == true) &&
                            (yearTo.isBlank() || yearToValue?.let { it in 1888..2100 } == true) &&
                            (yearFromValue == null || yearToValue == null || yearFromValue <= yearToValue) &&
                            (minimumDuration.isBlank() || minimumDurationValue?.let { it in 1..1440 } == true) &&
                            (maximumDuration.isBlank() || maximumDurationValue?.let { it in 1..1440 } == true) &&
                            (minimumDurationValue == null || maximumDurationValue == null || minimumDurationValue <= maximumDurationValue) &&
                            (lastPlayedDays.isBlank() || lastPlayedDaysValue?.let { it in 1..3650 } == true)
                        if (!valid) { validationError = R.string.smart_playlist_invalid_filter; return@TextButton }
                        val saved = SmartPlaylists.save(SmartPlaylistRule(
                            id = current?.id.orEmpty(), name = name, artistContains = artist,
                            minimumPlays = minimumPlays, sort = sort, genreContains = genre,
                            releaseYearFrom = yearFromValue, releaseYearTo = yearToValue,
                            minimumDurationMinutes = minimumDurationValue, maximumDurationMinutes = maximumDurationValue,
                            lastPlayedWithinDays = lastPlayedDaysValue, matchMode = matchMode,
                        ))
                        if (saved != null) {
                            editingRule = saved
                            editorOpen = false
                        } else { validationError = R.string.smart_playlist_max_reached }
                    },
                ) {
                    Text(stringResource(R.string.save))
                }
            },
            dismissButton = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (current != null) {
                        TextButton(
                            enabled = !storageReadOnly,
                            onClick = {
                                SmartPlaylists.delete(current.id)
                                editorOpen = false
                            },
                        ) {
                            Text(stringResource(R.string.delete))
                        }
                    }
                    TextButton(onClick = { editorOpen = false }) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            },
        )
    }
}

@Composable
private fun SmartPlaylistCard(
    item: SmartPlaylistItem,
    title: String,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    editable: Boolean,
) {
    val artShape = RoundedCornerShape(20.dp)
    Card(
        modifier = Modifier
            .width(206.dp)
            .clip(artShape)
            .clickable(onClick = onOpen),
        shape = artShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(116.dp)
                    .background(MaterialTheme.colorScheme.surface),
            ) {
                val covers = item.tracks.take(4)
                if (covers.isNotEmpty()) {
                    Column(Modifier.fillMaxSize()) {
                        repeat(2) { rowIndex ->
                            Row(Modifier.weight(1f).fillMaxWidth()) {
                                repeat(2) { columnIndex ->
                                    val song = covers.getOrNull(rowIndex * 2 + columnIndex)?.song
                                    if (song != null) {
                                        AsyncImage(
                                            model = song.thumbnailUrl.artworkAt(ROW_ART_PX),
                                            contentDescription = null,
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxHeight()
                                                .padding(1.dp),
                                            contentScale = ContentScale.Crop,
                                        )
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxHeight()
                                                .padding(1.dp)
                                                .background(MaterialTheme.colorScheme.surfaceVariant),
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = playlistGlyph(item.id),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(34.dp),
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.34f)),
                            ),
                        ),
                )
                Icon(
                    imageVector = playlistGlyph(item.id),
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(10.dp)
                        .size(22.dp),
                )
                Text(
                    text = stringResource(R.string.smart_playlist_track_count, item.tracks.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(10.dp),
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 13.dp, end = 9.dp, top = 11.dp, bottom = 8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(19.dp),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.smart_playlist_open),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    item.rule?.let {
                        TextButton(
                            onClick = onEdit,
                            enabled = editable,
                            contentPadding = PaddingValues(0.dp),
                        ) {
                            Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(3.dp))
                            Text(stringResource(R.string.smart_playlist_edit_action))
                        }
                    }
                }
            }
        }
    }
}

/**
 * A track in a generated collection is an action target, not a play command.
 * Tapping it opens the same song action menu used by search and other lists.
 */
@Composable
private fun SmartPlaylistTrackRow(
    song: Song,
    rank: Int,
    plays: Int,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = rank.toString(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(26.dp),
        )
        AsyncImage(
            model = song.thumbnailUrl.artworkAt(ROW_ART_PX),
            contentDescription = null,
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(8.dp)),
            contentScale = ContentScale.Crop,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = song.title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = song.artist,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = stringResource(R.string.smart_playlist_play_count, plays),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp),
        )
        Icon(
            imageVector = Icons.Rounded.MoreHoriz,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 6.dp).size(20.dp),
        )
    }
}

@Composable
private fun playlistGlyph(id: String) = when (id) {
    "most_played" -> Icons.Filled.PlayArrow
    "recently_played" -> Icons.Rounded.History
    "most_listened" -> Icons.Rounded.GraphicEq
    else -> Icons.Filled.AutoAwesome
}
