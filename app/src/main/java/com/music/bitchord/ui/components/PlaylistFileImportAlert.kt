package com.music.bitchord.ui.components

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.R
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.spotify.ForeignPlaylistBackupImporter
import com.music.bitchord.data.spotify.PlaylistFileParser
import com.music.bitchord.data.spotify.SpotifyImporter
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

private const val MAX_PLAYLIST_FILE_BYTES = 5 * 1024 * 1024

private data class ReadyImportedPlaylist(
    val title: String,
    val songs: List<Song>,
)

/**
 * Imports a portable playlist export or a supported music-app SQLite backup
 * into device-owned MusikKu playlists.
 *
 * No provider credentials are requested. Track matching uses MusikKu's
 * existing conservative YouTube Music matcher, and the result stays local.
 */
@OptIn(ExperimentalHazeMaterialsApi::class)
@Composable
fun PlaylistFileImportAlert(
    hazeState: HazeState,
    onImported: (playlists: List<Pair<String, List<Song>>>) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var fileName by remember { mutableStateOf<String?>(null) }
    var sourceLabel by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var sourceTrackCount by remember { mutableStateOf(0) }
    var matchedTrackCount by remember { mutableStateOf(0) }
    var unmatchedTrackCount by remember { mutableStateOf(0) }
    var readyPlaylists by remember { mutableStateOf<List<ReadyImportedPlaylist>>(emptyList()) }

    fun loadFile(uri: Uri) {
        if (working) return
        working = true
        failed = false
        status = context.getString(R.string.playlist_import_reading)
        fileName = null
        sourceLabel = null
        sourceTrackCount = 0
        matchedTrackCount = 0
        unmatchedTrackCount = 0
        readyPlaylists = emptyList()

        scope.launch {
            try {
                val input = withContext(Dispatchers.IO) {
                    val name = displayName(context, uri)
                    val extension = name.substringAfterLast('.', "").lowercase()
                    val exported = if (extension in setOf("db", "sqlite", "zip")) {
                        val backup = ForeignPlaylistBackupImporter.parse(context, uri, name)
                        backup.sourceName to backup.playlists.map { it.title to it.tracks }
                    } else {
                        val playlist = PlaylistFileParser.parse(name, readTextLimited(context, uri))
                        "Playlist file" to listOf(playlist.title to playlist.tracks)
                    }
                    ImportedSource(name, exported.first, exported.second)
                }
                fileName = input.fileName
                sourceLabel = input.sourceName
                sourceTrackCount = input.playlists.sumOf { it.second.size }
                status = context.getString(
                    R.string.playlist_import_matching,
                    0,
                    sourceTrackCount,
                )

                val ready = mutableListOf<ReadyImportedPlaylist>()
                var matchedCount = 0
                var unmatchedCount = 0
                input.playlists.forEachIndexed { index, sourcePlaylist ->
                    status = context.getString(
                        R.string.playlist_import_matching,
                        index + 1,
                        input.playlists.size,
                    )
                    val (songs, missing) = SpotifyImporter.resolveToSongsWithDiagnostics(
                        tracks = sourcePlaylist.second,
                        onProgress = { complete, total ->
                            status = context.getString(
                                R.string.playlist_import_matching_tracks,
                                index + 1,
                                input.playlists.size,
                                complete,
                                total,
                            )
                        },
                    )
                    val uniqueSongs = songs.distinctBy { it.videoId }.filter { it.videoId.isNotBlank() }
                    matchedCount += uniqueSongs.size
                    unmatchedCount += missing.size
                    if (uniqueSongs.isNotEmpty()) {
                        ready += ReadyImportedPlaylist(sourcePlaylist.first, uniqueSongs)
                    }
                }
                readyPlaylists = ready
                matchedTrackCount = matchedCount
                unmatchedTrackCount = unmatchedCount
                failed = ready.isEmpty()
                status = when {
                    ready.isEmpty() -> context.getString(R.string.playlist_import_no_matches)
                    input.playlists.size > 1 -> context.getString(
                        R.string.playlist_import_backup_ready,
                        ready.size,
                        matchedCount,
                    )
                    else -> context.getString(
                        R.string.playlist_import_ready,
                        matchedCount,
                        sourceTrackCount,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                status = error.message
                    ?.takeIf(String::isNotBlank)
                    ?: context.getString(R.string.playlist_import_failed)
                failed = true
            } finally {
                working = false
            }
        }
    }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
        onResult = { uri -> uri?.let(::loadFile) },
    )

    AlertScaffold(
        hazeState = hazeState,
        onDismiss = { if (!working) onDismiss() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 19.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.playlist_import_title),
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 17.sp,
                    fontWeight = FontWeight.W600,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.playlist_import_description),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 18.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            sourceLabel?.let { source ->
                Text(
                    text = stringResource(R.string.playlist_import_source, source),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                )
            }
            fileName?.let { name ->
                Text(
                    text = name,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
            if (working) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(end = 10.dp).height(22.dp),
                    )
                    Text(
                        text = status.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else if (status != null) {
                Text(
                    text = status.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                    color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                )
            }
            if (!working && sourceTrackCount > 0) {
                Text(
                    text = stringResource(
                        R.string.playlist_import_matched_summary,
                        matchedTrackCount,
                        sourceTrackCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                if (unmatchedTrackCount > 0) {
                    Text(
                        text = stringResource(R.string.playlist_import_unmatched, unmatchedTrackCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                readyPlaylists.forEach { playlist ->
                    Text(
                        text = "${playlist.title} · ${playlist.songs.size}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            TextButton(
                onClick = { filePicker.launch(arrayOf("*/*")) },
                enabled = !working,
            ) {
                Text(stringResource(R.string.playlist_import_choose_file))
            }
        }
        AlertRule()
        if (readyPlaylists.isNotEmpty()) {
            AlertAction(
                label = stringResource(R.string.playlist_import_create),
                emphasised = true,
                onClick = {
                    onImported(readyPlaylists.map { it.title to it.songs })
                    onDismiss()
                },
                enabled = !working,
            )
            AlertRule()
        }
        AlertAction(
            label = stringResource(R.string.cancel),
            emphasised = false,
            onClick = onDismiss,
            enabled = !working,
        )
    }
}

private data class ImportedSource(
    val fileName: String,
    val sourceName: String,
    val playlists: List<Pair<String, List<com.music.bitchord.data.spotify.SpotifyImportTrack>>>,
)

private fun displayName(context: Context, uri: Uri): String {
    val name = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull()
    return name?.takeIf(String::isNotBlank) ?: "playlist.txt"
}

private fun readTextLimited(context: Context, uri: Uri): String {
    val input = context.contentResolver.openInputStream(uri)
        ?: error("MusikKu could not open the selected file.")
    input.use { stream ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            total += count
            require(total <= MAX_PLAYLIST_FILE_BYTES) {
                "Playlist files must be 5 MB or smaller."
            }
            output.write(buffer, 0, count)
        }
        return output.toByteArray().toString(Charsets.UTF_8)
    }
}
