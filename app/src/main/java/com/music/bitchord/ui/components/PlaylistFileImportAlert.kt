package com.music.bitchord.ui.components

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import com.music.bitchord.data.spotify.PlaylistFileParser
import com.music.bitchord.data.spotify.SpotifyImportTrack
import com.music.bitchord.data.spotify.SpotifyImporter
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

private const val MAX_PLAYLIST_FILE_BYTES = 5 * 1024 * 1024

/**
 * Imports a portable playlist export into a device-owned MusikKu playlist.
 *
 * The same conservative Spotify matcher is reused for YouTube Music matching,
 * but this path never creates or edits a remote YouTube Music playlist and
 * never requires a Spotify login.
 */
@OptIn(ExperimentalHazeMaterialsApi::class)
@Composable
fun PlaylistFileImportAlert(
    hazeState: HazeState,
    onImported: (title: String, songs: List<Song>) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var fileName by remember { mutableStateOf<String?>(null) }
    var playlistTitle by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var sourceTrackCount by remember { mutableStateOf(0) }
    var matchedSongs by remember { mutableStateOf<List<Song>>(emptyList()) }
    var unmatchedTracks by remember { mutableStateOf<List<SpotifyImportTrack>>(emptyList()) }

    fun loadFile(uri: Uri) {
        if (working) return
        working = true
        failed = false
        status = context.getString(R.string.playlist_import_reading)
        fileName = null
        playlistTitle = null
        sourceTrackCount = 0
        matchedSongs = emptyList()
        unmatchedTracks = emptyList()

        scope.launch {
            try {
                val parsed = withContext(Dispatchers.IO) {
                    val name = displayName(context, uri)
                    val text = readTextLimited(context, uri)
                    name to PlaylistFileParser.parse(name, text)
                }
                fileName = parsed.first
                playlistTitle = parsed.second.title
                sourceTrackCount = parsed.second.tracks.size
                status = context.getString(
                    R.string.playlist_import_matching,
                    0,
                    parsed.second.tracks.size,
                )

                val (songs, missing) = SpotifyImporter.resolveToSongsWithDiagnostics(
                    tracks = parsed.second.tracks,
                    onLookupFailures = { failures ->
                        unmatchedTracks = failures
                    },
                    onProgress = { complete, total ->
                        status = context.getString(R.string.playlist_import_matching, complete, total)
                    },
                )
                matchedSongs = songs.distinctBy { it.videoId }.filter { it.videoId.isNotBlank() }
                unmatchedTracks = missing
                status = if (matchedSongs.isEmpty()) {
                    context.getString(R.string.playlist_import_no_matches)
                } else {
                    context.getString(
                        R.string.playlist_import_ready,
                        matchedSongs.size,
                        parsed.second.tracks.size,
                    )
                }
                failed = matchedSongs.isEmpty()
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
            if (fileName != null) {
                Text(
                    text = fileName.orEmpty(),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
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
                    CircularProgressIndicator(modifier = Modifier.padding(end = 10.dp).height(22.dp))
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
            if (sourceTrackCount > 0 && !working) {
                Text(
                    text = stringResource(
                        R.string.playlist_import_unmatched,
                        unmatchedTracks.size,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            TextButton(
                onClick = { filePicker.launch(arrayOf("*/*")) },
                enabled = !working,
            ) {
                Text(stringResource(R.string.playlist_import_choose_file))
            }
        }
        AlertRule()
        if (matchedSongs.isNotEmpty()) {
            AlertAction(
                label = stringResource(R.string.playlist_import_create),
                emphasised = true,
                onClick = {
                    val title = playlistTitle?.takeIf(String::isNotBlank) ?: "Imported playlist"
                    onImported(title, matchedSongs)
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
