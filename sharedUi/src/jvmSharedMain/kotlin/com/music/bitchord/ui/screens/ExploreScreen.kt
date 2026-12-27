package com.music.bitchord.ui.screens

import com.music.bitchord.sharedui.resources.*
import org.jetbrains.compose.resources.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.MoodGenre
import com.music.bitchord.data.model.MoodGenreSection
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.UiState
import com.music.bitchord.ui.components.MessageState
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.components.MusikKuShapes
import com.music.bitchord.ui.components.PullToRefresh
import com.music.bitchord.ui.components.ShimmerBox
import com.music.bitchord.ui.components.feedSkeleton

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExploreScreen(
    state: UiState<List<MoodGenreSection>>,
    listState: LazyListState,
    onCategoryClick: (MoodGenre) -> Unit,
    onRetry: () -> Unit,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    pullState: PullToRefreshState,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    /** The big "Explore" heading; the desktop's pages carry none. */
    showTitle: Boolean = true,
) {
    PullToRefresh(
        refreshing = refreshing,
        onRefresh = onRefresh,
        state = pullState,
        modifier = modifier,
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val columns = moodColumns(maxWidth)
            LazyColumn(
                state = listState,
                contentPadding = contentPadding,
                modifier = Modifier.fillMaxSize(),
            ) {
                if (showTitle) {
                    item {
                        Text(
                            text = stringResource(Res.string.explore),
                            style = MaterialTheme.typography.headlineMedium.copy(
                                fontWeight = FontWeight.Bold,
                            ),
                            color = MaterialTheme.colorScheme.onBackground,
                            // 14dp under the title, the same gap Library leaves
                            // above its first card (8dp title + 6dp Replay row).
                            modifier = Modifier.padding(
                                start = PAGE_GUTTER,
                                end = PAGE_GUTTER,
                                top = 8.dp,
                                bottom = 14.dp,
                            ),
                        )
                    }
                }
                when (state) {
                    UiState.Loading -> item { ExploreSkeletonRows(columns) }
                    is UiState.Error -> item {
                        MessageState(state.message, actionLabel = stringResource(Res.string.retry), onAction = onRetry)
                    }
                    is UiState.Success -> {
                        // Moods and genres read as one grid; the server's
                        // grouping only decides the order.
                        val rows = state.data.flatMap(MoodGenreSection::items)
                            .distinctBy { it.browseId to it.params }
                            .chunked(columns)
                        items(rows, key = { row -> row.first().let { "${it.browseId}|${it.params}" } }) { row ->
                            MoodGenreRow(row = row, columns = columns, onCategoryClick = onCategoryClick)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MoodGenreRow(
    row: List<MoodGenre>,
    columns: Int,
    onCategoryClick: (MoodGenre) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(MOOD_SPACING),
        modifier = Modifier
            .padding(horizontal = PAGE_GUTTER)
            .padding(bottom = MOOD_SPACING),
    ) {
        row.forEach { item ->
            MoodGenreCard(
                item = item,
                onClick = { onCategoryClick(item) },
                modifier = Modifier.weight(1f),
            )
        }
        // Short rows keep their cards the size of a full row's.
        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
    }
}

@Composable
private fun MoodGenreCard(
    item: MoodGenre,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    MoodGenreSleeve(
        item = item,
        modifier = modifier
            .aspectRatio(MOOD_CARD_ASPECT)
            .clip(MusikKuShapes.row)
            .clickable(onClick = onClick),
    )
}

/**
 * A solid stripe down the left and the category's cover filling the rest,
 * redrawn as a duotone of the stripe's colour so every card reads as one
 * tinted sleeve rather than a photo pasted onto a swatch.
 *
 * Only the artwork: the caller sizes, clips and makes it clickable, which is
 * how the TV app wraps the same sleeve in its own focus treatment.
 */
@Composable
fun MoodGenreSleeve(
    item: MoodGenre,
    modifier: Modifier = Modifier,
    titleStyle: TextStyle = MaterialTheme.typography.titleMedium,
) {
    val tone = remember(item.stripeColor, item.title) { moodTone(item) }
    Box(modifier = modifier.background(tone.stripe)) {
        Box(
            Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .fillMaxWidth(1f - MOOD_STRIPE_FRACTION)
                .background(tone.placeholder),
        ) {
            item.thumbnailUrl?.let { artwork ->
                AsyncImage(
                    model = artwork,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    colorFilter = tone.duotone,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        // Pale stripes (Energize's cream, Feel good's mint) would swallow
        // white type; a soft shade under the title keeps it legible.
        Box(
            Modifier
                .matchParentSize()
                .background(Brush.verticalGradient(0f to Color.Black.copy(alpha = .24f), .62f to Color.Transparent)),
        )
        Text(
            text = localizeMoodGenreTitle(item.title),
            style = titleStyle.copy(
                shadow = Shadow(Color.Black.copy(alpha = .35f), offset = Offset(0f, 1f), blurRadius = 6f),
            ),
            fontWeight = FontWeight.Bold,
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        )
    }
}

/**
 * Explore's mood/genre names arrive as English labels from the catalog API.
 * Translate the known catalog taxonomy while leaving unknown editorial names
 * untouched (for example, artist names, album titles and curated playlist titles).
 */
@Composable
private fun localizeMoodGenreTitle(title: String): String {
    val label = title.trim()
    return when {
        label.equals("Chill", ignoreCase = true) -> stringResource(Res.string.explore_category_chill)
        label.equals("Commute", ignoreCase = true) -> stringResource(Res.string.explore_category_commute)
        label.equals("Energize", ignoreCase = true) -> stringResource(Res.string.explore_category_energize)
        label.equals("Feel good", ignoreCase = true) -> stringResource(Res.string.explore_category_feel_good)
        label.equals("Focus", ignoreCase = true) -> stringResource(Res.string.explore_category_focus)
        label.equals("Gaming", ignoreCase = true) -> stringResource(Res.string.explore_category_gaming)
        label.equals("Party", ignoreCase = true) -> stringResource(Res.string.explore_category_party)
        label.equals("Romance", ignoreCase = true) -> stringResource(Res.string.explore_category_romance)
        label.equals("Sad", ignoreCase = true) -> stringResource(Res.string.explore_category_sad)
        label.equals("Sleep", ignoreCase = true) -> stringResource(Res.string.explore_category_sleep)
        label.equals("Workout", ignoreCase = true) -> stringResource(Res.string.explore_category_workout)
        label.equals("Moods & moments", ignoreCase = true) -> stringResource(Res.string.explore_category_moods_moments)
        label.equals("African", ignoreCase = true) -> stringResource(Res.string.explore_category_african)
        label.equals("Arabic", ignoreCase = true) -> stringResource(Res.string.explore_category_arabic)
        label.equals("Bengali", ignoreCase = true) -> stringResource(Res.string.explore_category_bengali)
        label.equals("Bhojpuri", ignoreCase = true) -> stringResource(Res.string.explore_category_bhojpuri)
        label.equals("Carnatic classical", ignoreCase = true) -> stringResource(Res.string.explore_category_carnatic_classical)
        label.equals("Classical", ignoreCase = true) -> stringResource(Res.string.explore_category_classical)
        label.equals("Country & Americana", ignoreCase = true) -> stringResource(Res.string.explore_category_country_americana)
        label.equals("Dance & electronic", ignoreCase = true) -> stringResource(Res.string.explore_category_dance_electronic)
        label.equals("Decades", ignoreCase = true) -> stringResource(Res.string.explore_category_decades)
        label.equals("Desi hip-hop", ignoreCase = true) -> stringResource(Res.string.explore_category_desi_hip_hop)
        label.equals("Devotional", ignoreCase = true) -> stringResource(Res.string.explore_category_devotional)
        label.equals("Family", ignoreCase = true) -> stringResource(Res.string.explore_category_family)
        label.equals("Folk & acoustic", ignoreCase = true) -> stringResource(Res.string.explore_category_folk_acoustic)
        label.equals("Ghazal/sufi", ignoreCase = true) -> stringResource(Res.string.explore_category_ghazal_sufi)
        label.equals("Gujarati", ignoreCase = true) -> stringResource(Res.string.explore_category_gujarati)
        label.equals("Haryanvi", ignoreCase = true) -> stringResource(Res.string.explore_category_haryanvi)
        label.equals("Hindi", ignoreCase = true) -> stringResource(Res.string.explore_category_hindi)
        label.equals("Hindustani classical", ignoreCase = true) -> stringResource(Res.string.explore_category_hindustani_classical)
        label.equals("Hip-hop", ignoreCase = true) -> stringResource(Res.string.explore_category_hip_hop)
        label.equals("Indian indie", ignoreCase = true) -> stringResource(Res.string.explore_category_indian_indie)
        label.equals("Indian pop", ignoreCase = true) -> stringResource(Res.string.explore_category_indian_pop)
        label.equals("Indie & alternative", ignoreCase = true) -> stringResource(Res.string.explore_category_indie_alternative)
        label.equals("J-Pop", ignoreCase = true) -> stringResource(Res.string.explore_category_j_pop)
        label.equals("Jazz", ignoreCase = true) -> stringResource(Res.string.explore_category_jazz)
        label.equals("K-Pop", ignoreCase = true) -> stringResource(Res.string.explore_category_k_pop)
        label.equals("Kannada", ignoreCase = true) -> stringResource(Res.string.explore_category_kannada)
        label.equals("Latin", ignoreCase = true) -> stringResource(Res.string.explore_category_latin)
        label.equals("Malayalam", ignoreCase = true) -> stringResource(Res.string.explore_category_malayalam)
        label.equals("Marathi", ignoreCase = true) -> stringResource(Res.string.explore_category_marathi)
        label.equals("Metal", ignoreCase = true) -> stringResource(Res.string.explore_category_metal)
        label.equals("Monsoon", ignoreCase = true) -> stringResource(Res.string.explore_category_monsoon)
        label.equals("Pop", ignoreCase = true) -> stringResource(Res.string.explore_category_pop)
        label.equals("Punjabi", ignoreCase = true) -> stringResource(Res.string.explore_category_punjabi)
        label.equals("R&B & soul", ignoreCase = true) -> stringResource(Res.string.explore_category_r_b_soul)
        label.equals("Reggae & caribbean", ignoreCase = true) -> stringResource(Res.string.explore_category_reggae_caribbean)
        label.equals("Rock", ignoreCase = true) -> stringResource(Res.string.explore_category_rock)
        label.equals("Tamil", ignoreCase = true) -> stringResource(Res.string.explore_category_tamil)
        label.equals("Telugu", ignoreCase = true) -> stringResource(Res.string.explore_category_telugu)
        label.equals("Genres", ignoreCase = true) -> stringResource(Res.string.explore_category_genres)
        label.equals("Moods & genres", ignoreCase = true) -> stringResource(Res.string.explore_category_moods_genres)
        else -> title
    }
}

private class MoodTone(val stripe: Color, val placeholder: Color, val duotone: ColorFilter)

private fun moodTone(item: MoodGenre): MoodTone {
    val base = item.stripeColor?.let { Color(it.toInt()) } ?: fallbackMoodColor(item.title)
    // YouTube's palette is already pastel; a touch of black keeps it from
    // glowing against the black page.
    val stripe = lerp(base, Color.Black, .08f)
    val shadow = lerp(base, Color.Black, .68f)
    val highlight = lerp(base, Color.White, .32f)
    return MoodTone(
        stripe = stripe,
        placeholder = lerp(shadow, highlight, .45f),
        duotone = duotone(shadow, highlight),
    )
}

/**
 * Maps each pixel's luminance onto the ramp [shadow] to [highlight]. Offsets
 * are in 0..255, which Compose honours on Skia too (it rescales them).
 */
private fun duotone(shadow: Color, highlight: Color): ColorFilter {
    fun channel(from: Float, to: Float): FloatArray {
        val span = to - from
        return floatArrayOf(span * .299f, span * .587f, span * .114f, 0f, from * 255f)
    }
    return ColorFilter.colorMatrix(
        ColorMatrix(
            channel(shadow.red, highlight.red) +
                channel(shadow.green, highlight.green) +
                channel(shadow.blue, highlight.blue) +
                floatArrayOf(0f, 0f, 0f, 1f, 0f),
        ),
    )
}

/** For a button that came without YouTube's colour: muted, never neon. */
private fun fallbackMoodColor(title: String): Color = when ((title.hashCode() and Int.MAX_VALUE) % 8) {
    0 -> Color(0xFFA65D40)
    1 -> Color(0xFF356C5A)
    2 -> Color(0xFF476A9B)
    3 -> Color(0xFF748B53)
    4 -> Color(0xFFB78B45)
    5 -> Color(0xFF527C9D)
    6 -> Color(0xFF4C8A85)
    else -> Color(0xFF6F986A)
}

/** Gap between mood cards, in both directions. */
private val MOOD_SPACING = 14.dp

/** Width over height; slightly taller cards give category artwork and titles more room. */
const val MOOD_CARD_ASPECT = 1.62f

/** How much of the card the solid stripe covers before the artwork starts. */
private const val MOOD_STRIPE_FRACTION = .25f

/**
 * The narrowest a mood card is let get before the row drops a column.
 *
 * Pitched so every phone still gets its two (the widest, 448dp, has room for
 * 1.8 of these), while a tablet or a window lays out as many as fit rather
 * than two cards each half a screen wide.
 */
private val MOOD_MIN_CARD_WIDTH = 220.dp

private const val MOOD_MAX_COLUMNS = 6

private fun moodColumns(available: Dp): Int {
    val row = available - PAGE_GUTTER * 2
    return ((row + MOOD_SPACING) / (MOOD_MIN_CARD_WIDTH + MOOD_SPACING)).toInt().coerceIn(2, MOOD_MAX_COLUMNS)
}

@Composable
private fun ExploreSkeletonRows(columns: Int) {
    Column(Modifier.padding(horizontal = PAGE_GUTTER)) {
        repeat(6) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(MOOD_SPACING),
                modifier = Modifier.padding(bottom = MOOD_SPACING),
            ) {
                repeat(columns) {
                    ShimmerBox(Modifier.weight(1f).aspectRatio(MOOD_CARD_ASPECT), MusikKuShapes.row)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoodGenrePlaylistsScreen(
    title: String,
    state: UiState<List<HomeShelf>>,
    listState: LazyListState,
    onItemClick: (ShelfItem) -> Unit,
    onRetry: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        state = listState,
        contentPadding = contentPadding,
        modifier = modifier.fillMaxSize(),
    ) {
        item {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineLarge.copy(
                    fontWeight = FontWeight.Bold,
                ),
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
            )
        }
        when (state) {
            UiState.Loading -> feedSkeleton()
            is UiState.Error -> item {
                MessageState(state.message, actionLabel = stringResource(Res.string.retry), onAction = onRetry)
            }
            is UiState.Success -> items(state.data, key = { it.title }) { shelf ->
                Shelf(shelf = shelf, onItemClick = onItemClick)
            }
        }
    }
}
