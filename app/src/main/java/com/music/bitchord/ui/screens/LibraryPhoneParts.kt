package com.music.bitchord.ui.screens

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import coil3.compose.AsyncImage
import java.time.LocalDate
import org.jetbrains.compose.resources.stringResource as composeStringResource
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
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
    } else {
        val headline = cards.firstOrNull() ?: return
        val totalMinutes = headline.value.replace(",", "").toLongOrNull() ?: 0L
        val listeningText = if (totalMinutes >= 60L) {
            composeStringResource(Res.string.library_replay_hours, (totalMinutes / 60L).toInt())
        } else {
            composeStringResource(Res.string.library_replay_minutes, totalMinutes.toInt())
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = PAGE_GUTTER, vertical = 7.dp)
                .clip(RoundedCornerShape(15.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.68f))
                .clickable { onOpenReplay(headline.page) }
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AsyncImage(
                model = headline.artworkUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(10.dp)),
            )
            Column(
                modifier = Modifier.weight(1f).padding(start = 11.dp, end = 8.dp),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = "${stringResource(R.string.replay)} ${LocalDate.now().year}",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
                Text(
                    text = listeningText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            Text(
                text = "Lihat ›",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
