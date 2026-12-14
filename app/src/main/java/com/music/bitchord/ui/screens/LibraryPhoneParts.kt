package com.music.bitchord.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.music.bitchord.data.model.ROW_ART_PX
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.stats.ListeningStats
import com.music.bitchord.data.stats.RankedSong
import com.music.bitchord.data.stats.RecentListeningHistory
import com.music.bitchord.ui.components.SearchPlayingBars
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.spotify_logo
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.download.Downloads
import com.music.bitchord.download.SavedCollection
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.components.ReplayCardRowSkeleton
import com.music.bitchord.ui.replay.ReplayCardRow
import com.music.bitchord.ui.replay.ReplayHeroCard
import com.music.bitchord.ui.replay.ReplayStoryPage

// The phone's halves of the shared Library page: its list of folders, what
// sits on its "On device" shelf, and the way in to Replay at its head.

/**
 * Which rows the Library list shows, in order, as the page ids they open.
 *
 * Signed in, the account's saved songs lead: YouTube Music keeps the songs
 * added with Save to library in a feed of their own, apart from Liked Music.
 * Downloads and Local Music remain available without an account.
 */
internal fun libraryLinkIds(
    signedIn: Boolean,
    showCacheFolder: Boolean,
    webdavConfigured: Boolean,
    smbConfigured: Boolean,
    spotifyConnected: Boolean,
): List<String> = listOfNotNull(
    YtMusicRepository.LIBRARY_SONGS.takeIf { signedIn },
    "local:downloads",
    "local:all",
    CACHE_FOLDER_BROWSE_ID.takeIf { showCacheFolder },
    com.music.bitchord.data.webdav.WebDavConfig.BROWSE_ID.takeIf { webdavConfigured },
    com.music.bitchord.data.smb.SmbConfig.BROWSE_ID.takeIf { smbConfigured },
    SPOTIFY_BROWSE_ID.takeIf { spotifyConnected },
)

/**
 * The phone's folders, drawn as a list under the Replay cards; which ones,
 * and why, is [libraryLinkIds].
 */
@Composable
fun libraryLinks(signedIn: Boolean): List<LibraryLink> {
    val webdavConfigured by AppSettings.webdavUrl.collectAsStateWithLifecycle()
    val smbHost by AppSettings.smbHost.collectAsStateWithLifecycle()
    val smbShare by AppSettings.smbShare.collectAsStateWithLifecycle()
    val showCacheFolder by AppSettings.showCacheFolder.collectAsStateWithLifecycle()
    val spotifyConnected by AppSettings.spotifySpdcToken.collectAsStateWithLifecycle()
    fun link(title: String, subtitle: String, browseId: String, icon: ImageVector = deviceFolderIcon(browseId) ?: Icons.Filled.Cloud) = LibraryLink(
        item = ShelfItem(
            title = title,
            subtitle = subtitle,
            thumbnailUrl = null,
            videoId = null,
            browseId = browseId,
        ),
        icon = icon,
    )
    val ids = libraryLinkIds(
        signedIn = signedIn,
        showCacheFolder = showCacheFolder,
        webdavConfigured = webdavConfigured.isNotBlank(),
        smbConfigured = smbHost.isNotBlank() && smbShare.isNotBlank(),
        spotifyConnected = spotifyConnected.isNotBlank(),
    )
    return ids.map { id ->
        when (id) {
            YtMusicRepository.LIBRARY_SONGS ->
                link(stringResource(R.string.songs), stringResource(R.string.shelf_from_your_library), id)
            "local:downloads" ->
                link(stringResource(R.string.downloads), stringResource(R.string.downloaded_songs), id)
            "local:all" ->
                link(stringResource(R.string.local_music), stringResource(R.string.audio_files_on_device), id)
            CACHE_FOLDER_BROWSE_ID ->
                link(stringResource(R.string.cached_songs), stringResource(R.string.cached_songs_subtitle), id)
            com.music.bitchord.data.webdav.WebDavConfig.BROWSE_ID ->
                link(stringResource(R.string.webdav), stringResource(R.string.webdav_subtitle), id)
            com.music.bitchord.data.smb.SmbConfig.BROWSE_ID ->
                link(stringResource(R.string.smb), stringResource(R.string.smb_subtitle), id)
            else ->
                link(stringResource(R.string.spotify), stringResource(R.string.spotify_library_subtitle), id)
                    .copy(logo = Res.drawable.spotify_logo)
        }
    }
}

/**
 * The phone's "On device" shelf: the playlists and albums downloaded whole —
 * the same promise the folders above it make, here, now, without a network.
 * Nothing is truncated: the shelf is a row that scrolls, so "all of them"
 * costs nothing.
 */
@Composable
fun libraryDeviceItems(downloadedReleases: List<SavedCollection>): List<ShelfItem> {
    val downloadedPlaylist = stringResource(R.string.downloaded_playlist)
    return downloadedReleases.map { release ->
        ShelfItem(
            title = release.title,
            // The credit the release was downloaded with, because this is also
            // what the page it opens bills itself by — see `headerLines`, which
            // reads the kind and the owner back out of it. Saying "Downloaded
            // playlist" here instead would make that header read "Downloaded
            // playlist" over "PLAYLIST • 12 SONGS", and the shelf this card is on
            // already says where it lives.
            subtitle = release.subtitle.ifBlank { if (release.playlist) downloadedPlaylist else "" },
            thumbnailUrl = release.thumbnailUrl,
            videoId = null,
            browseId = Downloads.pageIdFor(release.id),
        )
    }
}

/**
 * The glyph a device folder is drawn with — its row on the Library page, and
 * the placeholder cover its own page opens on. Null for anything that isn't
 * one of the folders.
 */
fun deviceFolderIcon(browseId: String): ImageVector? = when (browseId) {
    YtMusicRepository.LIBRARY_SONGS -> Icons.Rounded.MusicNote
    "local:downloads" -> Icons.Filled.Download
    "local:all" -> Icons.Filled.Folder
    CACHE_FOLDER_BROWSE_ID -> Icons.Filled.Storage
    com.music.bitchord.data.webdav.WebDavConfig.BROWSE_ID -> Icons.Filled.Cloud
    com.music.bitchord.data.smb.SmbConfig.BROWSE_ID -> Icons.Filled.Lan
    else -> null
}

/** The Library row that opens the connected Spotify account; handled by the app, not a browse page. */
const val SPOTIFY_BROWSE_ID = "app:spotify"

/** The Cached songs folder's page id — one of the `local:` device folders. */
const val CACHE_FOLDER_BROWSE_ID = "local:cache"

/**
 * The phone's way in to Replay: its row of headline cards, placeholders for
 * them while the history is read, and nothing at all while there is not yet
 * enough listening to deal them — Settings still opens Replay either way.
 */
@Composable
fun LibraryReplayEntry(
    cards: List<ReplayHeroCard>,
    loading: Boolean,
    holder: String,
    memberSince: String?,
    onOpenReplay: (ReplayStoryPage) -> Unit,
) {
    if (loading) {
        ReplayCardRowSkeleton()
    } else if (cards.isNotEmpty()) {
        ReplayCardRow(
            cards = cards,
            holder = holder,
            memberSince = memberSince,
            onCardClick = onOpenReplay,
            modifier = Modifier.padding(vertical = 6.dp),
            contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
        )
    }
}


/** A preview row retains its listening date so repeated songs can be deduplicated by recency. */
internal data class LibraryRecentPreviewItem(
    val date: LocalDate,
    val ranked: RankedSong,
)

/**
 * Uses the same on-device listening aggregates as RecentlyPlayedScreen.
 * ListeningStats already returns days and tracks in descending recency order.
 */
internal fun libraryRecentPreview(
    history: RecentListeningHistory,
    limit: Int = 5,
): List<LibraryRecentPreviewItem> {
    if (limit <= 0) return emptyList()
    return history.days.asSequence()
        .flatMap { day -> day.songs.asSequence().map { LibraryRecentPreviewItem(day.date, it) } }
        .sortedWith(
            compareByDescending<LibraryRecentPreviewItem> { it.ranked.lastPlayedAt }
                .thenByDescending { it.date },
        )
        .distinctBy { recentPreviewIdentity(it.ranked.song) }
        .take(limit)
        .toList()
}

private fun recentPreviewIdentity(song: Song): String {
    fun normalize(value: String) = value.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
    val title = normalize(song.title)
    val artist = normalize(song.artist)
    return if (title.isNotBlank()) "$title|$artist" else song.videoId.trim()
}

/**
 * A compact Library preview. The source is entirely local: no account or
 * network request is needed, and the full timeline stays on Recently Played.
 */
@Composable
fun LibraryRecentEntry(
    currentSong: Song?,
    isPlaying: Boolean,
    onSongClick: (List<Song>, Int) -> Unit,
    onSongLongPress: (Song) -> Unit,
    onOpenAll: () -> Unit,
) {
    val revision by ListeningStats.revision.collectAsStateWithLifecycle()
    var recent by remember { mutableStateOf<List<LibraryRecentPreviewItem>>(emptyList()) }

    LaunchedEffect(revision) {
        // recentHistory() performs its file reads and flush on Dispatchers.IO.
        // Keep the last visible preview until the replacement snapshot is ready.
        runCatching { ListeningStats.recentHistory(maxDays = 7) }
            .onSuccess { recent = libraryRecentPreview(it) }
    }

    if (recent.isEmpty()) return

    val songs = remember(recent) { recent.map { it.ranked.song } }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 20.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.recently_played_title),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onBackground,
            )
            androidx.compose.material3.TextButton(onClick = onOpenAll) {
                Text(
                    text = stringResource(R.string.show_all),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        Row(
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = PAGE_GUTTER),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            recent.forEachIndexed { index, item ->
                val song = item.ranked.song
                val today = LocalDate.now()
                val dayLabel = when (item.date) {
                    today -> stringResource(R.string.library_recent_today)
                    today.minusDays(1) -> stringResource(R.string.library_recent_yesterday)
                    else -> DateTimeFormatter.ofPattern("d MMM", Locale.getDefault()).format(item.date)
                }
                Card(
                    modifier = Modifier.width(166.dp),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    ),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSongClick(songs, index) }
                            .padding(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(138.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.surface),
                            contentAlignment = Alignment.Center,
                        ) {
                            AsyncImage(
                                model = song.thumbnailUrl.artworkAt(ROW_ART_PX),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.matchParentSize(),
                            )
                            if (currentSong?.videoId == song.videoId && isPlaying) {
                                Box(
                                    Modifier
                                        .matchParentSize()
                                        .background(Color.Black.copy(alpha = 0.38f)),
                                )
                                SearchPlayingBars(Modifier.align(Alignment.Center))
                            }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(4.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(Color.Black.copy(alpha = 0.38f)),
                            ) {
                                IconButton(
                                    onClick = { onSongLongPress(song) },
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.MoreHoriz,
                                        contentDescription = stringResource(R.string.more),
                                        tint = Color.White,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(9.dp))
                        Text(
                            text = song.title,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            minLines = 2,
                        )
                        Text(
                            text = listOfNotNull(
                                song.artist.takeIf(String::isNotBlank),
                                dayLabel,
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
