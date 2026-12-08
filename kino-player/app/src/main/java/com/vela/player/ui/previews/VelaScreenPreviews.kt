package com.vela.player.ui.previews

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.vela.player.data.preferences.SubtitleStyleSettings
import com.vela.player.data.preferences.ThemeMode
import com.vela.player.domain.model.MovieCardModel
import com.vela.player.domain.model.SeriesCardModel
import com.vela.player.ui.components.AnimatedProgressBar
import com.vela.player.ui.components.NewBadge
import com.vela.player.ui.home.MovieShelfCard
import com.vela.player.ui.home.SeriesPosterCard
import com.vela.player.ui.player.SubtitleStyleEditor
import com.vela.player.ui.theme.VelaTheme

@Preview(
    name = "Home OLED S25",
    widthDp = 412,
    heightDp = 915,
    showBackground = true,
    backgroundColor = 0xFF000000
)
@Composable
fun HomeScreenPreview() {
    VelaTheme(themeMode = ThemeMode.OLED_DARK) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = { PreviewBottomBar(selected = 0) }
        ) { pad ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(pad)
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Kino", style = MaterialTheme.typography.headlineMedium)
                    Icon(
                        Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Continue Watching Hero Card
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 10.5f)
                        .clip(RoundedCornerShape(24.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFF283447), Color(0xFF1A1F2B), Color(0xFF0A0C12))
                            )
                        )
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    0.0f to Color.Transparent,
                                    0.55f to Color.Black.copy(alpha = 0.45f),
                                    1.0f to Color.Black.copy(alpha = 0.94f)
                                )
                            )
                    )
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Game of Thrones",
                            style = MaterialTheme.typography.headlineMedium,
                            color = Color.White
                        )
                        Text(
                            text = "S1 · E4 · 23 min left",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.80f)
                        )
                        Spacer(Modifier.height(2.dp))
                        AnimatedProgressBar(progress = 0.62f, height = 4.dp)
                        Spacer(Modifier.height(6.dp))
                        Button(
                            onClick = {},
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Resume")
                        }
                    }
                }

                // Series Shelf
                Text("Series", style = MaterialTheme.typography.titleLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    SeriesPosterCard(
                        series = SeriesCardModel(
                            seriesId = "got",
                            title = "Game of Thrones",
                            posterPath = null,
                            backdropPath = null,
                            year = 2011,
                            seasonCount = 1,
                            totalEpisodes = 10,
                            watchedEpisodes = 3,
                            hasNewEpisodes = true,
                            latestAddedAtMs = 0L,
                            nextEpisodeLabel = "S1 · E4"
                        ),
                        onClick = {},
                        onLongClick = {}
                    )
                    SeriesPosterCard(
                        series = SeriesCardModel(
                            seriesId = "anime",
                            title = "Mystery Anime",
                            posterPath = null,
                            backdropPath = null,
                            year = 2024,
                            seasonCount = 1,
                            totalEpisodes = 12,
                            watchedEpisodes = 0,
                            hasNewEpisodes = true,
                            latestAddedAtMs = 0L,
                            nextEpisodeLabel = "S1 · E1"
                        ),
                        onClick = {},
                        onLongClick = {}
                    )
                }

                // Movies Shelf
                Text("Movies", style = MaterialTheme.typography.titleLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    MovieShelfCard(
                        movie = MovieCardModel(
                            fingerprint = "inter",
                            title = "Interstellar",
                            year = 2014,
                            thumbnailPath = null,
                            durationMs = 10_140_000L,
                            positionMs = 4_000_000L,
                            progressFraction = 0.40f,
                            isWatched = false,
                            isNew = false,
                            addedAtMs = 0L,
                            fileName = "Interstellar.2014.2160p.HEVC.10bit.DTS.mkv",
                            parentFolderPath = "/Movies"
                        ),
                        onClick = {},
                        onLongClick = {}
                    )
                }
            }
        }
    }
}

@Preview(
    name = "Series Detail S25",
    widthDp = 412,
    heightDp = 915,
    showBackground = true,
    backgroundColor = 0xFF000000
)
@Composable
fun SeriesDetailPreview() {
    VelaTheme(themeMode = ThemeMode.OLED_DARK) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(310.dp)
                    .clip(RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF2B3748), Color(0xFF10131C))))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null, tint = Color.White)
                    Icon(Icons.Rounded.MoreVert, contentDescription = null, tint = Color.White)
                }
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Game of Thrones", style = MaterialTheme.typography.displaySmall, color = Color.White)
                    Text("2011 · 1 Season · 3/10 watched", style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.78f))
                    Button(
                        onClick = {},
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Resume S1E4")
                    }
                }
            }

            Row(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FilterChip(selected = true, onClick = {}, label = { Text("Season 1") })
                FilterChip(selected = false, onClick = {}, label = { Text("Specials") })
            }

            Column(
                modifier = Modifier.padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                PreviewEpisodeRow("S1E1", "Winter Is Coming", "Watched", 1f, watched = true, isNext = false, isNew = false)
                PreviewEpisodeRow("S1E2", "The Kingsroad", "Watched", 1f, watched = true, isNext = false, isNew = false)
                PreviewEpisodeRow("S1E3", "Lord Snow", "Watched", 1f, watched = true, isNext = false, isNew = false)
                PreviewEpisodeRow("S1E4", "Cripples, Bastards, and Broken Things", "23 min left", 0.62f, watched = false, isNext = true, isNew = false)
                PreviewEpisodeRow("S1E5", "The Wolf and the Lion", "55 min", 0f, watched = false, isNext = false, isNew = true)
            }
        }
    }
}

@Preview(
    name = "Player Landscape HUD S25",
    widthDp = 915,
    heightDp = 412,
    showBackground = true,
    backgroundColor = 0xFF000000
)
@Composable
fun PlayerHudLandscapePreview() {
    VelaTheme(themeMode = ThemeMode.OLED_DARK) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.linearGradient(listOf(Color(0xFF1A2636), Color(0xFF2D251C), Color(0xFF0B0D12)))
                )
        ) {
            // Top bar
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null, tint = Color.White)
                Spacer(Modifier.width(12.dp))
                Text(
                    text = "Game of Thrones · S1E4 · Cripples, Bastards, and Broken Things",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = null, tint = Color.White)
                    Icon(Icons.Rounded.Schedule, contentDescription = null, tint = Color.White)
                    Icon(Icons.Rounded.PictureInPictureAlt, contentDescription = null, tint = Color.White)
                    Icon(Icons.Rounded.MoreVert, contentDescription = null, tint = Color.White)
                }
            }

            // Center Play/Pause + Prev/Next
            Row(
                modifier = Modifier.align(Alignment.Center),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(40.dp)
            ) {
                Icon(Icons.Rounded.SkipPrevious, contentDescription = null, tint = Color.White, modifier = Modifier.size(34.dp))
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(68.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(38.dp))
                    }
                }
                Icon(Icons.Rounded.SkipNext, contentDescription = null, tint = Color.White, modifier = Modifier.size(34.dp))
            }

            // Skip Intro glass pill
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = Color.Black.copy(alpha = 0.72f),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 28.dp, bottom = 112.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("Skip Opening", style = MaterialTheme.typography.labelLarge, color = Color.White)
                    Icon(Icons.Rounded.SkipNext, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                }
            }

            // Bottom seek & controls
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("12:34", style = MaterialTheme.typography.labelMedium, color = Color.White)
                    Slider(
                        value = 0.36f,
                        onValueChange = {},
                        colors = SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.primary,
                            activeTrackColor = MaterialTheme.colorScheme.primary,
                            inactiveTrackColor = Color.White.copy(alpha = 0.25f)
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    Text("−23:18", style = MaterialTheme.typography.labelMedium, color = Color.White)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    listOf(
                        Icons.Rounded.Speed to "1×",
                        Icons.Rounded.Audiotrack to "Audio",
                        Icons.Rounded.ClosedCaption to "Subtitles",
                        Icons.Rounded.AspectRatio to "Fit",
                        Icons.Rounded.Lock to "Lock"
                    ).forEachIndexed { idx, (icon, label) ->
                        val active = idx == 2
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.08f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(icon, contentDescription = null, tint = if (active) MaterialTheme.colorScheme.primary else Color.White, modifier = Modifier.size(18.dp))
                                Text(label, style = MaterialTheme.typography.labelMedium, color = if (active) MaterialTheme.colorScheme.primary else Color.White)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Preview(
    name = "Subtitle Style Editor S25",
    widthDp = 412,
    heightDp = 760,
    showBackground = true,
    backgroundColor = 0xFF0E1015
)
@Composable
fun SubtitleStylePreview() {
    VelaTheme(themeMode = ThemeMode.OLED_DARK) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            SubtitleStyleEditor(
                style = SubtitleStyleSettings(),
                onUpdateStyle = {}
            )
        }
    }
}

@Preview(
    name = "Library S25",
    widthDp = 412,
    heightDp = 915,
    showBackground = true,
    backgroundColor = 0xFF000000
)
@Composable
fun LibraryScreenPreview() {
    VelaTheme(themeMode = ThemeMode.OLED_DARK) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = { PreviewBottomBar(selected = 1) }
        ) { pad ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(pad)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text("Library", style = MaterialTheme.typography.headlineMedium)
                OutlinedTextField(
                    value = "",
                    onValueChange = {},
                    placeholder = { Text("Search series, movies, or files") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    listOf("Series", "Movies", "Folders").forEachIndexed { idx, label ->
                        SegmentedButton(
                            selected = idx == 0,
                            onClick = {},
                            shape = SegmentedButtonDefaults.itemShape(idx, 3),
                            label = { Text(label) }
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    SeriesPosterCard(
                        series = SeriesCardModel("1", "Game of Thrones", null, null, 2011, 1, 10, 3, true, 0L, "S1 · E4"),
                        onClick = {},
                        onLongClick = {},
                        modifier = Modifier.weight(1f)
                    )
                    SeriesPosterCard(
                        series = SeriesCardModel("2", "Mystery Anime", null, null, 2024, 1, 3, 0, true, 0L, "S1 · E1"),
                        onClick = {},
                        onLongClick = {},
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun PreviewEpisodeRow(
    code: String,
    title: String,
    meta: String,
    progress: Float,
    watched: Boolean,
    isNext: Boolean,
    isNew: Boolean
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(
                if (isNext) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                else MaterialTheme.colorScheme.surface
            )
            .border(
                width = 1.dp,
                color = if (isNext) MaterialTheme.colorScheme.primary.copy(alpha = 0.72f)
                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                shape = RoundedCornerShape(16.dp)
            )
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .width(128.dp)
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF1A202D))
        ) {
            if (isNew) NewBadge(modifier = Modifier.align(Alignment.TopStart).padding(6.dp))
            if (watched) {
                Icon(
                    Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(18.dp)
                )
            }
            if (progress > 0f && !watched) {
                AnimatedProgressBar(
                    progress = progress,
                    height = 3.dp,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(6.dp)
                )
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    code,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isNext) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (isNext) Text("Up next", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PreviewBottomBar(selected: Int) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
        listOf(
            Triple(0, "Home", Icons.Rounded.Home),
            Triple(1, "Library", Icons.Rounded.VideoLibrary),
            Triple(2, "Settings", Icons.Rounded.Settings)
        ).forEach { (idx, label, icon) ->
            NavigationBarItem(
                selected = idx == selected,
                onClick = {},
                icon = { Icon(icon, contentDescription = label) },
                label = { Text(label) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.primary,
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer
                )
            )
        }
    }
}
