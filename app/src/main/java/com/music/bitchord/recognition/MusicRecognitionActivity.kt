package com.music.bitchord.recognition

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.ui.theme.BitChordTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import com.music.bitchord.MainActivity

internal object MusicRecognitionSearchRequest {
    const val EXTRA_QUERY = "com.music.bitchord.extra.MUSIC_RECOGNITION_QUERY"

    private val requests = Channel<String>(Channel.BUFFERED)
    val queries = requests.receiveAsFlow()

    fun consume(intent: Intent?) {
        val query = intent?.getStringExtra(EXTRA_QUERY)?.trim()?.takeIf(String::isNotEmpty)
        if (query != null) requests.trySend(query)
        intent?.removeExtra(EXTRA_QUERY)
    }
}

class MusicRecognitionActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val dark = androidx.compose.foundation.isSystemInDarkTheme()
            BitChordTheme(darkTheme = dark) {
                MusicRecognitionScreen(onBack = ::finish)
            }
        }
    }
}

private sealed interface RecognitionUiState {
    data object Ready : RecognitionUiState
    data object Listening : RecognitionUiState
    data object Matching : RecognitionUiState
    data object NoMatch : RecognitionUiState
    data object PermissionDenied : RecognitionUiState
    data class Match(val track: RecognizedTrack) : RecognitionUiState
    data class Failed(val message: String) : RecognitionUiState
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MusicRecognitionScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val listeningText = stringResource(R.string.music_recognition_listening)
    val matchingText = stringResource(R.string.music_recognition_matching)
    val errorText = stringResource(R.string.music_recognition_error)
    val permissionText = stringResource(R.string.music_recognition_permission_denied)
    val rateLimitText = stringResource(R.string.music_recognition_rate_limited)
    var state by remember { mutableStateOf<RecognitionUiState>(RecognitionUiState.Ready) }
    var recognitionJob by remember { mutableStateOf<Job?>(null) }

    val performRecognition: () -> Unit = {
        recognitionJob?.cancel()
        recognitionJob = scope.launch {
            state = RecognitionUiState.Listening
            try {
                val captured = MusicRecognitionClient.record(context)
                state = RecognitionUiState.Matching
                val track = MusicRecognitionClient.match(captured)
                if (track == null) {
                    state = RecognitionUiState.NoMatch
                } else {
                    state = RecognitionUiState.Match(track)
                    val query = recognitionSearchQuery(track.title, track.artist)
                    if (query.isNotBlank()) {
                        context.startActivity(
                            Intent(context, MainActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                putExtra(MusicRecognitionSearchRequest.EXTRA_QUERY, query)
                            },
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                state = RecognitionUiState.Ready
                throw cancelled
            } catch (failure: Throwable) {
                val message = when {
                    failure.message?.contains("429") == true -> rateLimitText
                    failure is SecurityException -> permissionText
                    else -> failure.message?.takeIf(String::isNotBlank) ?: errorText
                }
                state = RecognitionUiState.Failed(message)
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) performRecognition() else state = RecognitionUiState.PermissionDenied
    }

    val startRecognition: () -> Unit = {
        val granted = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.RECORD_AUDIO,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (granted) performRecognition()
        else permissionLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                recognitionJob?.cancel()
                recognitionJob = null
                if (state is RecognitionUiState.Listening || state is RecognitionUiState.Matching) {
                    state = RecognitionUiState.Ready
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            recognitionJob?.cancel()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.music_recognition_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
                    }
                },
            )
        },
    ) { insets ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(insets)
                .padding(horizontal = 24.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(104.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                if (state is RecognitionUiState.Listening || state is RecognitionUiState.Matching) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(46.dp),
                        strokeWidth = 3.dp,
                    )
                } else {
                    Icon(
                        Icons.Rounded.Mic,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(42.dp),
                    )
                }
            }

            val match = state as? RecognitionUiState.Match
            Text(
                text = when (val current = state) {
                    RecognitionUiState.Listening -> listeningText
                    RecognitionUiState.Matching -> matchingText
                    RecognitionUiState.NoMatch -> stringResource(R.string.music_recognition_no_match)
                    RecognitionUiState.PermissionDenied -> permissionText
                    is RecognitionUiState.Failed -> current.message
                    is RecognitionUiState.Match -> current.track.title
                    RecognitionUiState.Ready -> stringResource(R.string.music_recognition_description)
                },
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onBackground,
            )

            if (match != null) {
                RecognizedTrackCard(
                    track = match.track,
                    context = context,
                    onRetry = startRecognition,
                )
            } else {
                Button(
                    onClick = startRecognition,
                    enabled = state !is RecognitionUiState.Listening &&
                        state !is RecognitionUiState.Matching,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.Mic, contentDescription = null)
                    Spacer(Modifier.size(8.dp))
                    Text(
                        if (state is RecognitionUiState.NoMatch ||
                            state is RecognitionUiState.PermissionDenied ||
                            state is RecognitionUiState.Failed
                        ) stringResource(R.string.music_recognition_try_again)
                        else stringResource(R.string.music_recognition_start),
                    )
                }
            }

            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.music_recognition_privacy),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun RecognizedTrackCard(
    track: RecognizedTrack,
    context: Context,
    onRetry: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (track.coverArtUrl != null) {
                AsyncImage(
                    model = track.coverArtUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(132.dp)
                        .clip(RoundedCornerShape(18.dp)),
                )
            }
            Text(
                text = track.title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
            Text(
                text = track.artist,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            track.album?.takeIf(String::isNotBlank)?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val shazamUrl = track.shazamUrl
            if (shazamUrl != null) {
                OutlinedButton(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(shazamUrl)))
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.music_recognition_open_shazam))
                }
            }
            Button(onClick = onRetry, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.Mic, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.music_recognition_try_again))
            }
        }
    }
}
