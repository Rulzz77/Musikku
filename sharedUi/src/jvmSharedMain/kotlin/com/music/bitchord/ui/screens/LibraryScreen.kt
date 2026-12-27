package com.music.bitchord.ui.screens

import com.music.bitchord.sharedui.resources.*
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import com.music.bitchord.data.model.ROW_ART_PX
import com.music.bitchord.data.model.artworkAt
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import com.music.bitchord.ui.components.ShelfRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.LibraryPage
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.UiState
import com.music.bitchord.data.settings.LibrarySort
import com.music.bitchord.ui.AppUi
import com.music.bitchord.ui.icons.BitChordIcons
import com.music.bitchord.ui.components.LIBRARY_GRID_SPACING
import com.music.bitchord.ui.components.MusikKuShapes
import com.music.bitchord.ui.components.MessageState
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.components.PullToRefresh
import com.music.bitchord.ui.components.SHELF_CARD_WIDTH
import com.music.bitchord.ui.components.libraryGrid
import com.music.bitchord.ui.components.librarySkeleton
import com.music.bitchord.ui.components.longPressMenuClickable
import com.music.bitchord.ui.components.contextClick

/**
 * The signed-in library: the saved collections, as shelves of cards.
 *
 * Deliberately only the collections. This page used to end with two runs of
 * track rows — "Liked Music" and "Songs" — which are two overlapping answers
 * to the same question and read as one list that couldn't make up its mind: a
 * track that stopped being liked didn't leave the page, it moved down it, into
 * a section most people had taken for more of the same. Liked Music is a
 * playlist, and it is reached the way every other playlist here is, by opening
 * its card.
 *
 * The liked list is still fetched — it is what the rest of the app reads a
 * track's rating off (see MainViewModel's `likeStatuses`); it just isn't a
 * second place to browse it.
 */
private enum class LibraryFilter {
    ALL, PLAYLISTS, ALBUMS, ARTISTS, DEVICE,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    signedIn: Boolean,
    state: UiState<LibraryPage>,
    listState: LazyListState,
    onShelfItemClick: (ShelfItem) -> Unit,
    onShelfItemLongPress: (ShelfItem) -> Unit,
    onImportSpotifyPlaylist: (() -> Unit)? = null,
    onImportFilePlaylist: (() -> Unit)? = null,
    onShowAll: (HomeShelf) -> Unit,
    replay: @Composable () -> Unit,
    onRetry: () -> Unit,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    pullState: PullToRefreshState,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues,
    links: List<LibraryLink>,
    deviceItems: List<ShelfItem>,
    showTitle: Boolean = true,
    playlistFolderContent: @Composable () -> Unit = {},
) {
    val pinnedPlaylists by AppUi.host.pinnedPlaylists.collectAsStateWithLifecycle()
    var selectedFilterName by rememberSaveable { mutableStateOf(LibraryFilter.ALL.name) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val selectedFilter = LibraryFilter.entries.firstOrNull { it.name == selectedFilterName } ?: LibraryFilter.ALL
    val normalizedQuery = searchQuery.trim()
    val onDevice = stringResource(Res.string.on_device)
    val sourceLinks = remember(links, normalizedQuery) {
        links.filter { it.isConnectedSource() && it.item.matchesLibraryQuery(normalizedQuery) }
    }
    val quickLinks = remember(links, normalizedQuery) {
        links.filterNot { it.isConnectedSource() }.filter { it.item.matchesLibraryQuery(normalizedQuery) }
    }
    val filteredDeviceItems = remember(deviceItems, normalizedQuery) {
        deviceItems.filter { it.matchesLibraryQuery(normalizedQuery) }
    }
    val showDevice = selectedFilter == LibraryFilter.ALL || selectedFilter == LibraryFilter.DEVICE
    val showPlaylists = selectedFilter == LibraryFilter.ALL || selectedFilter == LibraryFilter.PLAYLISTS
    val showAccountCollections = signedIn && selectedFilter != LibraryFilter.DEVICE
    val accountShelves = remember(state, selectedFilter, normalizedQuery) {
        (state as? UiState.Success)?.data?.shelves
            ?.filter { it.matches(selectedFilter) }
            ?.map { shelf ->
                if (normalizedQuery.isBlank() || shelf.title.contains(normalizedQuery, ignoreCase = true)) {
                    shelf
                } else {
                    shelf.copy(items = shelf.items.filter { it.matchesLibraryQuery(normalizedQuery) })
                }
            }
            ?.filter { shelf ->
                normalizedQuery.isBlank() ||
                    shelf.title.contains(normalizedQuery, ignoreCase = true) ||
                    shelf.items.isNotEmpty()
            }
            .orEmpty()
    }
    val visibleAccountShelves = remember(accountShelves, pinnedPlaylists) {
        accountShelves.map { shelf ->
            if (shelf.title.equals(PLAYLISTS, ignoreCase = true)) {
                shelf.copy(items = shelf.items.filterNot { it.browseId in pinnedPlaylists })
            } else {
                shelf
            }
        }
    }
    val playlistItems = remember(state, normalizedQuery) {
        val shelf = (state as? UiState.Success)?.data?.shelves
            ?.firstOrNull { it.title.equals(PLAYLISTS, ignoreCase = true) }
        when {
            shelf == null -> null
            normalizedQuery.isBlank() || shelf.title.contains(normalizedQuery, ignoreCase = true) -> shelf.items
            else -> shelf.items.filter { it.matchesLibraryQuery(normalizedQuery) }
        }
    }
    val pinnedItems = remember(playlistItems, pinnedPlaylists) {
        playlistItems.orEmpty().filter { it.browseId in pinnedPlaylists }
    }
    val hasVisibleSearchResults =
        (showDevice && (quickLinks.isNotEmpty() || sourceLinks.isNotEmpty() || filteredDeviceItems.isNotEmpty())) ||
            (showPlaylists && pinnedItems.isNotEmpty()) ||
            (showAccountCollections && visibleAccountShelves.isNotEmpty())

    PullToRefresh(
        refreshing = refreshing,
        onRefresh = onRefresh,
        state = pullState,
        modifier = modifier,
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding,
        ) {
            if (showTitle) {
                item(key = "library:heading") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = PAGE_GUTTER, end = PAGE_GUTTER, top = 16.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(Res.string.library_collection_title),
                            style = MaterialTheme.typography.headlineMedium.copy(
                                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                            ),
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // Search comes first; the filters then narrow the same collection list.
            item(key = "library-search") {
                LibrarySearchField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                )
            }

            item(key = "library-filters") {
                LibraryFilterChips(
                    selected = selectedFilter,
                    onSelected = { selectedFilterName = it.name },
                )
            }

            // Device folders and connected services share one Quick Access
            // section rather than appearing as unrelated blocks in the feed.
            if (showDevice && (quickLinks.isNotEmpty() || sourceLinks.isNotEmpty())) {
                item(key = "quick-access") {
                    Column {
                        if (quickLinks.isNotEmpty()) {
                            Column {
                                Text(
                                    text = stringResource(Res.string.library_quick_access),
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                                    ),
                                    color = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.padding(
                                        start = PAGE_GUTTER,
                                        end = PAGE_GUTTER,
                                        top = 10.dp,
                                        bottom = 2.dp,
                                    ),
                                )
                                LibraryLinkList(links = quickLinks, onClick = onShelfItemClick)
                            }
                        }
                        if (sourceLinks.isNotEmpty()) {
                            Column(Modifier.padding(bottom = 8.dp)) {
                                Text(
                                    text = stringResource(Res.string.library_sources_title),
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(
                                        start = PAGE_GUTTER,
                                        end = PAGE_GUTTER,
                                        top = 6.dp,
                                        bottom = 8.dp,
                                    ),
                                )
                                LibrarySourceChips(sourceLinks, onShelfItemClick)
                            }
                        }
                    }
                }
            }

            if (showPlaylists && normalizedQuery.isBlank()) {
                item(key = "playlist-folders") { playlistFolderContent() }
                if (pinnedItems.isNotEmpty()) {
                    item(key = "pinned-playlists:heading") { PinnedPlaylistHeading() }
                    items(
                        items = pinnedItems,
                        key = { item -> "pinned-playlist:${item.browseId ?: item.title}" },
                    ) { item ->
                        PinnedPlaylistRow(
                            item = item,
                            onClick = onShelfItemClick,
                            onLongPress = onShelfItemLongPress,
                        )
                    }
                    item(key = "pinned-playlists:bottom-space") {
                        Spacer(Modifier.height(16.dp))
                    }
                }
            }

            if (showDevice && filteredDeviceItems.isNotEmpty()) {
                item(key = "shelf:$onDevice") {
                    val onDeviceShelf = HomeShelf(title = onDevice, items = filteredDeviceItems)
                    LibraryGridShelf(
                        shelf = onDeviceShelf,
                        onItemClick = onShelfItemClick,
                        onItemLongPress = onShelfItemLongPress,
                        onShowAll = { onShowAll(onDeviceShelf) },
                    )
                }
            }

            if (showAccountCollections) {
                when (state) {
                    is UiState.Loading -> librarySkeleton()
                    is UiState.Error -> item {
                        MessageState(state.message, actionLabel = stringResource(Res.string.retry), onAction = onRetry)
                    }
                    is UiState.Success -> {
                        val shelves = visibleAccountShelves
                        if (selectedFilter == LibraryFilter.ALL || selectedFilter == LibraryFilter.PLAYLISTS) {
                            if (shelves.none { it.title.equals(PLAYLISTS, ignoreCase = true) }) {
                                item(key = "shelf:$PLAYLISTS") {
                                    val emptyPlaylists = HomeShelf(PLAYLISTS, emptyList())
                                    PlaylistShelf(
                                        shelf = emptyPlaylists,
                                        onItemClick = onShelfItemClick,
                                        onItemLongPress = onShelfItemLongPress,
                                        onImportSpotifyPlaylist = onImportSpotifyPlaylist,
                                        onImportFilePlaylist = onImportFilePlaylist,
                                        onShowAll = { onShowAll(emptyPlaylists) },
                                    )
                                }
                            }
                        }
                        shelves.forEach { shelf ->
                            item(key = "shelf:${shelf.title}") {
                                if (shelf.title.equals(PLAYLISTS, ignoreCase = true)) {
                                    // Pinned cards were filtered once above and are shown lazily.
                                    PlaylistShelf(
                                        shelf = shelf,
                                        onItemClick = onShelfItemClick,
                                        onItemLongPress = onShelfItemLongPress,
                                        onImportSpotifyPlaylist = onImportSpotifyPlaylist,
                                        onImportFilePlaylist = onImportFilePlaylist,
                                        onShowAll = { onShowAll(shelf) },
                                    )
                                } else {
                                    LibraryGridShelf(
                                        shelf = shelf,
                                        onItemClick = onShelfItemClick,
                                        onItemLongPress = onShelfItemLongPress,
                                        onShowAll = { onShowAll(shelf) },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (!signedIn && showPlaylists && normalizedQuery.isBlank()) {
                item(key = "shelf:$PLAYLISTS") {
                    val emptyPlaylists = HomeShelf(PLAYLISTS, emptyList())
                    PlaylistShelf(
                        shelf = emptyPlaylists,
                        onItemClick = onShelfItemClick,
                        onItemLongPress = onShelfItemLongPress,
                        onImportSpotifyPlaylist = onImportSpotifyPlaylist,
                        onImportFilePlaylist = onImportFilePlaylist,
                        onShowAll = { onShowAll(emptyPlaylists) },
                    )
                }
            }

            if (normalizedQuery.isNotBlank() && !hasVisibleSearchResults) {
                item(key = "library-search-empty") {
                    Text(
                        text = stringResource(Res.string.library_search_no_results),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = PAGE_GUTTER, vertical = 28.dp),
                    )
                }
            }

            // Replay is still available in the All view, but follows the
            // collection shelves so it no longer competes with the Library's
            // primary browsing controls at the top.
            if (selectedFilter == LibraryFilter.ALL && normalizedQuery.isBlank()) {
                item(key = "replay") { replay() }
            }
        }
    }
}

private fun LibraryLink.isConnectedSource(): Boolean =
    item.title.equals("Spotify", ignoreCase = true) ||
        item.title.equals("WebDAV", ignoreCase = true) ||
        item.title.equals("SMB", ignoreCase = true)

private fun ShelfItem.matchesLibraryQuery(query: String): Boolean =
    query.isBlank() ||
        title.contains(query, ignoreCase = true) ||
        subtitle.contains(query, ignoreCase = true)

private fun HomeShelf.matches(filter: LibraryFilter): Boolean {
    val normalized = title.trim()
    return when (filter) {
        LibraryFilter.ALL -> true
        LibraryFilter.PLAYLISTS -> normalized.equals(PLAYLISTS, ignoreCase = true)
        LibraryFilter.ALBUMS -> normalized.equals("Albums", ignoreCase = true) ||
            normalized.equals("Album", ignoreCase = true)
        LibraryFilter.ARTISTS -> normalized.equals("Artists", ignoreCase = true) ||
            normalized.equals("Artist", ignoreCase = true)
        LibraryFilter.DEVICE -> false
    }
}

@Composable
private fun LibrarySearchField(
    value: String,
    onValueChange: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = PAGE_GUTTER)
            .padding(bottom = 12.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.54f))
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                shape = RoundedCornerShape(16.dp),
            )
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = BitChordIcons.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                color = MaterialTheme.colorScheme.onSurface,
            ),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            modifier = Modifier.weight(1f),
            decorationBox = { innerTextField ->
                Box {
                    if (value.isBlank()) {
                        Text(
                            text = stringResource(Res.string.library_search_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    innerTextField()
                }
            },
        )
        if (value.isNotEmpty()) {
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .clickable { onValueChange("") },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(Res.string.clear_search),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(17.dp),
                )
            }
        }
    }
}

@Composable
private fun LibraryFilterChips(
    selected: LibraryFilter,
    onSelected: (LibraryFilter) -> Unit,
) {
    val options = LibraryFilter.entries
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(start = PAGE_GUTTER, end = PAGE_GUTTER, top = 10.dp, bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { filter ->
            val label = when (filter) {
                LibraryFilter.ALL -> stringResource(Res.string.library_filter_all)
                LibraryFilter.PLAYLISTS -> stringResource(Res.string.playlists)
                LibraryFilter.ALBUMS -> stringResource(Res.string.albums)
                LibraryFilter.ARTISTS -> stringResource(Res.string.artists)
                LibraryFilter.DEVICE -> stringResource(Res.string.library_filter_device)
            }
            LibraryFilterChip(
                label = label,
                selected = filter == selected,
                onClick = { onSelected(filter) },
            )
        }
    }
}

@Composable
private fun LibraryFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val bg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.82f)
    val fg = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
            color = fg,
            maxLines = 1,
        )
    }
}

@Composable
private fun LibrarySourceChips(
    links: List<LibraryLink>,
    onClick: (ShelfItem) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = PAGE_GUTTER),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        links.forEach { link ->
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f))
                    .clickable { onClick(link.item) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    text = link.item.title,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun PinnedPlaylistHeading() {
    Text(
        text = stringResource(Res.string.library_pinned_title),
        style = MaterialTheme.typography.titleMedium.copy(
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
        ),
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.padding(start = PAGE_GUTTER, end = PAGE_GUTTER, bottom = 8.dp),
    )
}

@Composable
private fun PinnedPlaylistRow(
    item: ShelfItem,
    onClick: (ShelfItem) -> Unit,
    onLongPress: (ShelfItem) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .longPressMenuClickable(onClick = { onClick(item) }, onLongClick = { onLongPress(item) })
            .contextClick { onLongPress(item) }
            .padding(horizontal = PAGE_GUTTER, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = item.thumbnailUrl.artworkAt(ROW_ART_PX),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        )
        Column(
            modifier = Modifier.weight(1f).padding(start = 10.dp, end = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = item.subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = BitChordIcons.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** A shortcut row for a Library-owned page or connected music service. */
data class LibraryLink(val item: ShelfItem, val icon: ImageVector, val logo: DrawableResource? = null)

/**
 * The folders as a plain list — icon, name, chevron, hairlines between — the
 * way a music app's library has always opened, rather than as cards that all
 * look alike because none of them has artwork.
 */
@Composable
private fun LibraryLinkList(links: List<LibraryLink>, onClick: (ShelfItem) -> Unit) {
    Column(
        modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        links.chunked(2).forEach { rowLinks ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                rowLinks.forEach { link ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 64.dp)
                            .clip(MusikKuShapes.panel)
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.52f))
                            .clickable { onClick(link.item) }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(MusikKuShapes.iconTile)
                                .background(
                                    if (link.logo != null) {
                                        MaterialTheme.colorScheme.surface
                                    } else {
                                        MaterialTheme.colorScheme.primaryContainer
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (link.logo != null) {
                                Icon(
                                    painter = painterResource(link.logo),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(LINK_ICON_SIZE),
                                )
                            } else {
                                Icon(
                                    imageVector = link.icon,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(LINK_ICON_SIZE),
                                )
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = link.item.title,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (link.item.subtitle.isNotBlank()) {
                                Text(
                                    text = link.item.subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Icon(
                            imageVector = BitChordIcons.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                if (rowLinks.size == 1) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}
private val LINK_ICON_SIZE = 24.dp

/**
 * The one shelf on this page that can be written to: it leads with the tile
 * that creates a playlist, and holding a card gets rename and delete on top of
 * the queue actions every other shelf's menu offers.
 */
@Composable
private fun PlaylistShelf(
    shelf: HomeShelf,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: (ShelfItem) -> Unit,
    onImportSpotifyPlaylist: (() -> Unit)? = null,
    onImportFilePlaylist: (() -> Unit)? = null,
    onShowAll: () -> Unit,
    pinnedPlaylists: List<String> = emptyList(),
) {
    Column(Modifier.padding(bottom = 22.dp)) {
        SectionHeader(
            title = shelf.title,
            subtitle = shelf.subtitle,
            onShowAll = onShowAll.takeIf { shelf.items.size > LIBRARY_ROW_MAX_ITEMS },
        )
        if (onImportSpotifyPlaylist != null || onImportFilePlaylist != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = PAGE_GUTTER)
                    .padding(bottom = if (shelf.items.isEmpty()) 0.dp else 12.dp),
                horizontalArrangement = Arrangement.spacedBy(LIBRARY_GRID_SPACING),
            ) {
                onImportSpotifyPlaylist?.let { onImport ->
                    PlaylistImportCard(
                        modifier = Modifier.weight(1f),
                        title = stringResource(Res.string.import_spotify),
                        subtitle = stringResource(Res.string.import_spotify_subtitle),
                        spotify = true,
                        onClick = onImport,
                    )
                }
                onImportFilePlaylist?.let { onImport ->
                    PlaylistImportCard(
                        modifier = Modifier.weight(1f),
                        title = stringResource(Res.string.import_playlist_file),
                        subtitle = stringResource(Res.string.import_playlist_file_subtitle),
                        spotify = false,
                        onClick = onImport,
                    )
                }
            }
        }
        if (shelf.items.isNotEmpty()) {
            ShelfRow(
                contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                horizontalArrangement = Arrangement.spacedBy(LIBRARY_GRID_SPACING),
            ) {
                items(shelf.items.take(LIBRARY_ROW_MAX_ITEMS)) { item ->
                    ShelfCard(
                        item = item,
                        onClick = { onItemClick(item) },
                        onLongPress = { onItemLongPress(item) },
                        isPinned = item.browseId != null && item.browseId in pinnedPlaylists,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlaylistImportCard(
    modifier: Modifier,
    title: String,
    subtitle: String,
    spotify: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = modifier
            .heightIn(min = 116.dp)
            .clip(MusikKuShapes.panel)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.58f))
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(MusikKuShapes.iconTile)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            if (spotify) {
                Icon(
                    painter = painterResource(Res.drawable.spotify_logo),
                    contentDescription = null,
                    tint = Color.Unspecified,
                    modifier = Modifier.size(25.dp),
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.FileUpload,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
            ),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A Library shelf's preview row never swipes past this many cards. */
private const val LIBRARY_ROW_MAX_ITEMS = 5

/**
 * A Library shelf: a sideways-scrolling row of [SHELF_CARD_WIDTH] cards, the
 * same as every other shelf, but stopped at [LIBRARY_ROW_MAX_ITEMS] rather
 * than left to run the shelf's whole length — with a "Show all" beside the
 * title whenever there's more than that, opening the rest as a
 * vertically-scrolling grid instead. See [LibraryGridPage].
 *
 * A service-specific leading card, when present, occupies the first slot and
 * counts against the same cap.
 */
@Composable
internal fun LibraryGridShelf(
    shelf: HomeShelf,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: (ShelfItem) -> Unit,
    onShowAll: () -> Unit,
    leadingCard: (@Composable () -> Unit)? = null,
    pinnedPlaylists: List<String> = emptyList(),
) {
    val leadingCount = if (leadingCard != null) 1 else 0
    val visibleItems = shelf.items.take((LIBRARY_ROW_MAX_ITEMS - leadingCount).coerceAtLeast(0))
    Column(Modifier.padding(bottom = 22.dp)) {
        SectionHeader(
            title = shelf.title,
            subtitle = shelf.subtitle,
            onShowAll = onShowAll.takeIf { shelf.items.size + leadingCount > LIBRARY_ROW_MAX_ITEMS },
        )
        ShelfRow(
            contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
            horizontalArrangement = Arrangement.spacedBy(LIBRARY_GRID_SPACING),
        ) {
            leadingCard?.let { card -> item(key = "leading") { card() } }
            items(visibleItems) { item ->
                ShelfCard(
                    item = item,
                    onClick = { onItemClick(item) },
                    onLongPress = { onItemLongPress(item) },
                    isPinned = item.browseId != null && item.browseId in pinnedPlaylists,
                )
            }
        }
    }
}

/**
 * Everything a Library shelf's "Show all" opens onto — the same cards, at the
 * same [libraryGrid] width, run down the screen instead of stopping at one row.
 */
@Composable
fun LibraryGridPage(
    shelf: HomeShelf,
    gridState: LazyGridState,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: (ShelfItem) -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    // Re-read live rather than trusting [shelf] to already be sorted: this page
    // is opened from a snapshot (see `AppRoute.LibraryShowAll`), and a
    // pin toggled from this page's own long-press menu must move the card
    // immediately rather than waiting for the row underneath to be revisited.
    val pinnedPlaylists by AppUi.host.pinnedPlaylists.collectAsStateWithLifecycle()
    val librarySort by AppUi.host.librarySort.collectAsStateWithLifecycle()
    // Pinning wins over the default order, but an explicit sort is a stronger,
    // more deliberate signal than a pin and is left to reorder the whole grid,
    // pinned cards included.
    val sortedShelf = remember(shelf, pinnedPlaylists, librarySort) {
        shelf.pinnedFirst(pinnedPlaylists).sortedForLibrary(librarySort)
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val grid = libraryGrid(maxWidth - PAGE_GUTTER * 2)
        LazyVerticalGrid(
            columns = GridCells.Fixed(grid.columns),
            state = gridState,
            contentPadding = contentPadding,
            horizontalArrangement = Arrangement.spacedBy(LIBRARY_GRID_SPACING),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier.padding(horizontal = PAGE_GUTTER),
        ) {
            items(sortedShelf.items, key = { it.browseId ?: it.title }) { item ->
                ShelfCard(
                    item = item,
                    onClick = { onItemClick(item) },
                    onLongPress = { onItemLongPress(item) },
                    modifier = Modifier.fillMaxWidth(),
                    isPinned = item.browseId != null && item.browseId in pinnedPlaylists,
                )
            }
        }
    }
}

/**
 * Moves whichever of this shelf's cards are in [pinned] to the front, in the
 * order they were pinned, leaving everything else in its existing order behind
 * them.
 *
 * A no-op on any shelf that isn't Playlists: [pinned] only ever holds playlist
 * browse ids, so an album or artist shelf never has a card that matches.
 */
private fun HomeShelf.pinnedFirst(pinned: List<String>): HomeShelf {
    if (pinned.isEmpty()) return this
    val byId = items.filter { it.browseId != null }.associateBy { it.browseId }
    val pinnedItems = pinned.mapNotNull { byId[it] }
    if (pinnedItems.isEmpty()) return this
    val pinnedSet = pinnedItems.toSet()
    return copy(items = pinnedItems + items.filter { it !in pinnedSet })
}

/**
 * A card's title is all a Library shelf carries, so [LibrarySort.DEFAULT] is
 * the only option that isn't alphabetical — everything else sorts on it.
 */
private fun HomeShelf.sortedForLibrary(sort: LibrarySort): HomeShelf = when (sort) {
    LibrarySort.DEFAULT -> this
    LibrarySort.TITLE_ASC -> copy(items = items.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title }))
    LibrarySort.TITLE_DESC -> copy(
        items = items.sortedWith(compareByDescending(String.CASE_INSENSITIVE_ORDER) { it.title }),
    )
}

/** The library feed whose cards are the account's own — see [PlaylistShelf]. */
private const val PLAYLISTS = YtMusicRepository.PLAYLISTS_SHELF
