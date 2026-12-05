package com.music.bitchord.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.stats.ListeningStats
import com.music.bitchord.data.stats.RecentListeningDay
import com.music.bitchord.data.stats.RecentListeningHistory
import com.music.bitchord.ui.components.SongRow
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * A local listening timeline inspired by the familiar "Recently Played" view.
 * Music and podcast episodes share the on-device recorder but remain separate
 * filters. The account's YouTube Music history remains available by link.
 */
@Composable
fun RecentlyPlayedScreen(
    currentSong: Song?,
    isPlaying: Boolean,
    onSongClick: (List<Song>, Int) -> Unit,
    onSongLongPress: (Song) -> Unit,
    onSongSwipe: (Song) -> Unit,
    onOpenReplay: () -> Unit,
    onOpenYouTubeHistory: () -> Unit,
    onArtistClick: (String, String) -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val revision by ListeningStats.revision.collectAsState()
    var history by remember { mutableStateOf<RecentListeningHistory?>(null) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var showPodcasts by rememberSaveable { mutableStateOf(false) }
    var expandedDays by rememberSaveable { mutableStateOf(emptySet<String>()) }

    LaunchedEffect(revision) {
        if (history == null) loading = true
        runCatching { ListeningStats.recentHistory() }
            .onSuccess {
                history = it
                failed = false
            }
            .onFailure { failed = true }
        loading = false
    }

    val visibleDays = history?.days.orEmpty().mapNotNull { day ->
        val songs = day.songs.filter { it.song.isPodcastEpisode == showPodcasts }
        songs.takeIf { it.isNotEmpty() }?.let { day.copy(songs = it) }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        item(key = "recent:filters") {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilterChip(
                        selected = !showPodcasts,
                        onClick = { showPodcasts = false },
                        label = { Text(stringResource(R.string.recently_played_music)) },
                    )
                    FilterChip(
                        selected = showPodcasts,
                        onClick = { showPodcasts = true },
                        label = { Text(stringResource(R.string.recently_played_podcast)) },
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onOpenYouTubeHistory) {
                        Icon(Icons.Rounded.History, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.recently_played_youtube_history))
                    }
                }
            }
        }

        if (loading && history == null) {
            item(key = "recent:loading") {
                Text(
                    stringResource(R.string.recently_played_loading),
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 28.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else if (failed && history == null) {
            item(key = "recent:error") {
                Text(
                    stringResource(R.string.recently_played_load_failed),
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 28.dp),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        } else if (visibleDays.isEmpty()) {
            item(key = "recent:empty") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 42.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        if (showPodcasts) Icons.Rounded.Person else Icons.Rounded.BarChart,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(38.dp),
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        stringResource(
                            if (showPodcasts) R.string.recently_played_no_podcasts
                            else R.string.recently_played_no_music,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            visibleDays.forEach { day ->
                val dateKey = day.date.toString()
                item(key = "recent:date:" + dateKey) {
                    Text(
                        text = DateTimeFormatter.ofPattern("EEE, dd MMM yyyy", Locale.getDefault())
                            .format(day.date)
                            .replaceFirstChar { it.titlecase(Locale.getDefault()) },
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 22.dp, end = 22.dp, top = 14.dp, bottom = 8.dp),
                    )
                }
                item(key = "recent:group:" + dateKey) {
                    DaySummaryRow(
                        day = day,
                        expanded = dateKey in expandedDays,
                        showPodcasts = showPodcasts,
                        onClick = {
                            expandedDays = if (dateKey in expandedDays) expandedDays - dateKey else expandedDays + dateKey
                        },
                    )
                }
                if (dateKey in expandedDays) {
                    items(
                        day.songs,
                        key = { ranked -> "recent:" + dateKey + ":" + ranked.song.videoId },
                    ) { ranked ->
                        val song = ranked.song
                        SongRow(
                            song = song,
                            onClick = {
                                onSongClick(day.songs.map { it.song }, day.songs.indexOf(ranked))
                            },
                            onLongPress = { onSongLongPress(song) },
                            onSwipeToQueue = { onSongSwipe(song) },
                            isCurrent = currentSong?.videoId == song.videoId,
                            isPlaying = isPlaying && currentSong?.videoId == song.videoId,
                            searchPlayingStyle = true,
                        )
                    }
                }
            }

            if (!showPodcasts && history?.artists.orEmpty().isNotEmpty()) {
                item(key = "recent:artists") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 22.dp, bottom = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(
                            stringResource(R.string.recently_played_artists_title),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        history?.artists.orEmpty().take(5).forEach { artist ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable(enabled = artist.browseId != null) {
                                        artist.browseId?.let { onArtistClick(it, artist.name) }
                                    }
                                    .padding(vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (artist.artworkUrl != null) {
                                    AsyncImage(
                                        model = artist.artworkUrl,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.size(72.dp).clip(CircleShape),
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier.size(72.dp).clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.surfaceVariant),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(Icons.Rounded.Person, contentDescription = null)
                                    }
                                }
                                Column(Modifier.weight(1f).padding(start = 14.dp)) {
                                    Text(artist.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                                    Text(
                                        stringResource(R.string.recently_played_artist_count, artist.trackCount),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                }
                                Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
            if (!showPodcasts) {
                item(key = "recent:stats") {
                    Card(
                        onClick = onOpenReplay,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.62f)),
                        shape = RoundedCornerShape(20.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.BarChart, contentDescription = null, modifier = Modifier.size(42.dp))
                            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                                Text(stringResource(R.string.recently_played_stats_title), fontWeight = FontWeight.SemiBold)
                                Text(
                                    stringResource(R.string.recently_played_stats_subtitle),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            Icon(Icons.Rounded.ChevronRight, contentDescription = null)
                        }
                    }
                }
            }
        }
        item(key = "recent:bottom-space") { Spacer(Modifier.height(12.dp)) }
    }
}

@Composable
private fun DaySummaryRow(
    day: RecentListeningDay,
    expanded: Boolean,
    showPodcasts: Boolean,
    onClick: () -> Unit,
) {
    val artwork = day.songs.mapNotNull { it.song.thumbnailUrl }.distinct().take(3)
    Row(
        modifier = Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(104.dp)) {
            artwork.forEachIndexed { index, url ->
                AsyncImage(
                    model = url,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .offset(x = (index * 7).dp, y = (index * 3).dp)
                        .size((92 - index * 5).dp)
                        .clip(RoundedCornerShape(11.dp))
                        .border(1.dp, MaterialTheme.colorScheme.surface, RoundedCornerShape(11.dp)),
                )
            }
        }
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            Text(
                stringResource(
                    if (showPodcasts) R.string.recently_played_episode_count
                    else R.string.recently_played_song_count,
                    day.songs.size,
                ),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                stringResource(R.string.recently_played_expand_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (day.hasLegacyLastPlayedEntries) {
                Text(
                    stringResource(R.string.recently_played_legacy_date_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Icon(
            if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(26.dp),
        )
    }
}
