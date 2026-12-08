package com.kino.desktop.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kino.desktop.data.repository.LibraryRepository
import com.kino.desktop.data.scanner.ScanStatus
import com.kino.desktop.domain.model.ContinueWatchingCard
import com.kino.desktop.domain.model.HomeLibraryData
import com.kino.desktop.domain.model.MovieCardModel
import com.kino.desktop.domain.model.RecentItemModel
import com.kino.desktop.domain.model.SeriesCardModel
import com.kino.desktop.ui.components.*
import com.kino.desktop.ui.player.DesktopOverlaySheet
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun HomeScreen(
    data: HomeLibraryData,
    isLoading: Boolean,
    scanStatus: ScanStatus,
    repository: LibraryRepository,
    onTriggerScan: () -> Unit,
    onPlayMedia: (fingerprint: String) -> Unit,
    onOpenSeries: (seriesId: String) -> Unit,
    onPickImageFile: () -> File?
) {
    val scope = rememberCoroutineScope()

    var selectedContinueAction by remember { mutableStateOf<ContinueWatchingCard?>(null) }
    var selectedSeriesAction by remember { mutableStateOf<SeriesCardModel?>(null) }
    var renameSeriesTarget by remember { mutableStateOf<SeriesCardModel?>(null) }
    var selectedMovieAction by remember { mutableStateOf<MovieCardModel?>(null) }
    var editMovieTarget by remember { mutableStateOf<MovieCardModel?>(null) }

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (isLoading) {
            HomeSkeletonLoader()
        } else if (data.totalMediaCount == 0 && data.heroContinue == null) {
            Column(modifier = Modifier.fillMaxSize()) {
                HomeTopBar(scanStatus = scanStatus, onRefresh = onTriggerScan)
                KinoEmptyState(
                    icon = Icons.Rounded.Movie,
                    title = "No videos found yet",
                    message = "Drop a video or folder onto this window, or adjust your library folders in Settings.",
                    actionLabel = if (scanStatus.isScanning) "Scanning…" else "Scan folders",
                    onAction = onTriggerScan,
                    modifier = Modifier.weight(1f)
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 36.dp),
                verticalArrangement = Arrangement.spacedBy(28.dp)
            ) {
                item(key = "header") {
                    HomeTopBar(scanStatus = scanStatus, onRefresh = onTriggerScan)
                }

                data.heroContinue?.let { hero ->
                    item(key = "hero_${hero.fingerprint}") {
                        ContinueHeroCard(
                            card = hero,
                            onResume = { onPlayMedia(hero.fingerprint) },
                            onContextAction = { selectedContinueAction = hero },
                            modifier = Modifier.padding(horizontal = 28.dp)
                        )
                    }
                }

                if (data.continueRow.isNotEmpty()) {
                    item(key = "continue_row") {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            SectionTitle("Continue watching")
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 28.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                items(data.continueRow, key = { "cw_${it.fingerprint}" }) { card ->
                                    ContinueRowCard(
                                        card = card,
                                        onClick = { onPlayMedia(card.fingerprint) },
                                        onContextAction = { selectedContinueAction = card }
                                    )
                                }
                            }
                        }
                    }
                }

                if (data.recentlyAdded.isNotEmpty()) {
                    item(key = "recently_added") {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            SectionTitle("Recently added")
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 28.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                items(data.recentlyAdded, key = { "rec_${it.fingerprint}" }) { item ->
                                    RecentCard(
                                        item = item,
                                        onClick = {
                                            if (item.isSeries && item.seriesId != null) onOpenSeries(item.seriesId)
                                            else onPlayMedia(item.fingerprint)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                if (data.series.isNotEmpty()) {
                    item(key = "series_shelf") {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            SectionTitle("Series")
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 28.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                items(data.series, key = { "ser_${it.seriesId}" }) { series ->
                                    SeriesPosterCard(
                                        series = series,
                                        onClick = { onOpenSeries(series.seriesId) },
                                        onContextAction = { selectedSeriesAction = series }
                                    )
                                }
                            }
                        }
                    }
                }

                if (data.movies.isNotEmpty()) {
                    item(key = "movies_shelf") {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            SectionTitle("Movies")
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 28.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                items(data.movies, key = { "mov_${it.fingerprint}" }) { movie ->
                                    MovieShelfCard(
                                        movie = movie,
                                        onClick = { onPlayMedia(movie.fingerprint) },
                                        onContextAction = { selectedMovieAction = movie }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    selectedContinueAction?.let { card ->
        DesktopOverlaySheet(onDismiss = { selectedContinueAction = null }, maxWidthDp = 420) {
            Column(modifier = Modifier.padding(vertical = 14.dp)) {
                Text(card.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
                ListItem(
                    headlineContent = { Text("Mark watched") },
                    leadingContent = { Icon(Icons.Rounded.CheckCircle, contentDescription = null) },
                    modifier = Modifier.clickable {
                        scope.launch { repository.markWatched(card.fingerprint, true) }
                        selectedContinueAction = null
                    }
                )
                ListItem(
                    headlineContent = { Text("Remove from Continue Watching") },
                    leadingContent = { Icon(Icons.Rounded.VisibilityOff, contentDescription = null) },
                    modifier = Modifier.clickable {
                        scope.launch { repository.removeFromContinueWatching(card.fingerprint, card.seriesId) }
                        selectedContinueAction = null
                    }
                )
            }
        }
    }

    selectedSeriesAction?.let { series ->
        DesktopOverlaySheet(onDismiss = { selectedSeriesAction = null }, maxWidthDp = 420) {
            Column(modifier = Modifier.padding(vertical = 14.dp)) {
                Text(series.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
                ListItem(
                    headlineContent = { Text("Pick custom cover image…") },
                    leadingContent = { Icon(Icons.Rounded.Image, contentDescription = null) },
                    modifier = Modifier.clickable {
                        selectedSeriesAction = null
                        val file = onPickImageFile()
                        if (file != null) scope.launch { repository.setSeriesCustomPoster(series.seriesId, file) }
                    }
                )
                ListItem(
                    headlineContent = { Text("Rename series") },
                    leadingContent = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                    modifier = Modifier.clickable {
                        renameSeriesTarget = series
                        selectedSeriesAction = null
                    }
                )
            }
        }
    }

    renameSeriesTarget?.let { target ->
        var text by remember(target.seriesId) { mutableStateOf(target.title) }
        AlertDialog(
            onDismissRequest = { renameSeriesTarget = null },
            title = { Text("Rename series") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true, label = { Text("Series title") }) },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch { repository.renameEntireSeries(target.seriesId, text) }
                    renameSeriesTarget = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renameSeriesTarget = null }) { Text("Cancel") } }
        )
    }

    selectedMovieAction?.let { movie ->
        DesktopOverlaySheet(onDismiss = { selectedMovieAction = null }, maxWidthDp = 420) {
            Column(modifier = Modifier.padding(vertical = 14.dp)) {
                Text(movie.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
                ListItem(
                    headlineContent = { Text("Edit details") },
                    leadingContent = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                    modifier = Modifier.clickable {
                        editMovieTarget = movie
                        selectedMovieAction = null
                    }
                )
                ListItem(
                    headlineContent = { Text(if (movie.isWatched) "Mark unwatched" else "Mark watched") },
                    leadingContent = { Icon(Icons.Rounded.CheckCircle, contentDescription = null) },
                    modifier = Modifier.clickable {
                        scope.launch { repository.markWatched(movie.fingerprint, !movie.isWatched) }
                        selectedMovieAction = null
                    }
                )
                ListItem(
                    headlineContent = { Text("Reset progress") },
                    leadingContent = { Icon(Icons.Rounded.Replay, contentDescription = null) },
                    modifier = Modifier.clickable {
                        scope.launch { repository.resetProgress(movie.fingerprint) }
                        selectedMovieAction = null
                    }
                )
            }
        }
    }

    editMovieTarget?.let { movie ->
        EditMediaMetadataDialog(
            initialTitle = movie.title,
            initialSeason = null,
            initialEpisode = null,
            initialEpisodeTitle = null,
            initialIsMovie = true,
            fileName = movie.fileName,
            onDismiss = { editMovieTarget = null },
            onSave = { title, season, ep, epTitle, isMovie ->
                scope.launch { repository.saveMediaOverride(movie.fingerprint, title, season, ep, epTitle, isMovie) }
                editMovieTarget = null
            }
        )
    }
}

@Composable
private fun HomeTopBar(scanStatus: ScanStatus, onRefresh: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 28.dp, end = 28.dp, top = 20.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text("Kino", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onBackground)
        if (scanStatus.isScanning) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceVariant) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.primary)
                    Text(
                        text = if (scanStatus.scannedCount > 0) "Scanning ${scanStatus.scannedCount}" else "Scanning",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            IconButton(onClick = onRefresh) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Scan library", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ContinueHeroCard(
    card: ContinueWatchingCard,
    onResume: () -> Unit,
    onContextAction: () -> Unit,
    modifier: Modifier = Modifier
) {
    PressScaleCard(
        onClick = onResume,
        onContextAction = onContextAction,
        shape = RoundedCornerShape(22.dp),
        hoverScale = 1.015f,
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(22.dp))
    ) {
        Box(modifier = Modifier.fillMaxWidth().height(340.dp)) {
            KinoMediaImage(
                path = card.backdropPath,
                contentDescription = card.title,
                showPlaceholderIcon = false,
                maxDimensionPx = 1440,
                modifier = Modifier.matchParentSize()
            )
            Box(
                modifier = Modifier.matchParentSize().background(
                    Brush.verticalGradient(
                        0.0f to Color(0xFF0A0A0D).copy(alpha = 0.12f),
                        0.34f to Color(0xFF0A0A0D).copy(alpha = 0.34f),
                        0.66f to Color(0xFF0A0A0D).copy(alpha = 0.82f),
                        1.0f to Color(0xFF0A0A0D).copy(alpha = 0.97f)
                    )
                )
            )
            Box(
                modifier = Modifier.matchParentSize().background(
                    Brush.horizontalGradient(
                        0.0f to Color(0xFF0A0A0D).copy(alpha = 0.72f),
                        0.55f to Color(0xFF0A0A0D).copy(alpha = 0.22f),
                        1.0f to Color.Transparent
                    )
                )
            )
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .widthIn(max = 620.dp)
                    .fillMaxWidth()
                    .padding(28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(card.title, style = MaterialTheme.typography.displaySmall, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(card.subtitleLine, style = MaterialTheme.typography.bodyLarge, color = Color.White.copy(alpha = 0.92f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (!card.isUpNext && card.progressFraction > 0f) {
                    Spacer(Modifier.height(2.dp))
                    AnimatedProgressBar(progress = card.progressFraction, height = 4.dp)
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = onResume,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        contentPadding = PaddingValues(horizontal = 28.dp, vertical = 13.dp),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (card.isUpNext) "Play next" else "Resume", style = MaterialTheme.typography.labelLarge)
                    }
                    OutlinedButton(
                        onClick = onContextAction,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.MoreHoriz, contentDescription = "Options", tint = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
private fun ContinueRowCard(card: ContinueWatchingCard, onClick: () -> Unit, onContextAction: () -> Unit) {
    PressScaleCard(
        onClick = onClick,
        onContextAction = onContextAction,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.width(268.dp).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
    ) {
        Column(modifier = Modifier.background(MaterialTheme.colorScheme.surface)) {
            Box(modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                KinoMediaImage(path = card.backdropPath, contentDescription = card.title, modifier = Modifier.fillMaxSize())
                Box(modifier = Modifier.fillMaxSize().background(Brush.verticalGradient(0.5f to Color.Transparent, 1.0f to Color.Black.copy(alpha = 0.72f))))
                Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.62f), modifier = Modifier.align(Alignment.Center).size(42.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = "Play", tint = Color.White, modifier = Modifier.size(24.dp))
                    }
                }
                if (!card.isUpNext && card.progressFraction > 0f) {
                    AnimatedProgressBar(
                        progress = card.progressFraction,
                        height = 3.dp,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                }
            }
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(card.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(card.subtitleLine, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun RecentCard(item: RecentItemModel, onClick: () -> Unit) {
    PressScaleCard(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.width(228.dp).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
    ) {
        Column(modifier = Modifier.background(MaterialTheme.colorScheme.surface)) {
            Box(modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9.5f)) {
                KinoMediaImage(path = item.thumbnailPath, contentDescription = item.title, modifier = Modifier.fillMaxSize())
                if (item.isNew) NewBadge(modifier = Modifier.align(Alignment.TopEnd).padding(8.dp))
                if (item.progressFraction > 0.01f) {
                    AnimatedProgressBar(progress = item.progressFraction, height = 3.dp, modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 8.dp, vertical = 6.dp))
                }
            }
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(item.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
fun SeriesPosterCard(
    series: SeriesCardModel,
    onClick: () -> Unit,
    onContextAction: () -> Unit,
    modifier: Modifier = Modifier
) {
    PressScaleCard(
        onClick = onClick,
        onContextAction = onContextAction,
        shape = RoundedCornerShape(18.dp),
        modifier = modifier.width(172.dp).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
    ) {
        Column(modifier = Modifier.background(MaterialTheme.colorScheme.surface)) {
            Box(modifier = Modifier.fillMaxWidth().aspectRatio(3f / 4f)) {
                KinoMediaImage(path = series.posterPath, contentDescription = series.title, modifier = Modifier.fillMaxSize())
                Box(modifier = Modifier.fillMaxSize().background(Brush.verticalGradient(0.6f to Color.Transparent, 1.0f to Color.Black.copy(alpha = 0.78f))))
                if (series.hasNewEpisodes) NewBadge(modifier = Modifier.align(Alignment.TopEnd).padding(8.dp))
                if (series.watchedEpisodes > 0 && series.totalEpisodes > 0) {
                    AnimatedProgressBar(
                        progress = series.watchedEpisodes.toFloat() / series.totalEpisodes.toFloat(),
                        height = 3.dp,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                }
            }
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(series.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("${series.totalEpisodes} ${if (series.totalEpisodes == 1) "episode" else "episodes"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

@Composable
fun MovieShelfCard(
    movie: MovieCardModel,
    onClick: () -> Unit,
    onContextAction: () -> Unit,
    modifier: Modifier = Modifier
) {
    PressScaleCard(
        onClick = onClick,
        onContextAction = onContextAction,
        shape = RoundedCornerShape(18.dp),
        modifier = modifier.width(172.dp).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
    ) {
        Column(modifier = Modifier.background(MaterialTheme.colorScheme.surface)) {
            Box(modifier = Modifier.fillMaxWidth().aspectRatio(3f / 4f)) {
                KinoMediaImage(path = movie.thumbnailPath, contentDescription = movie.title, modifier = Modifier.fillMaxSize())
                Box(modifier = Modifier.fillMaxSize().background(Brush.verticalGradient(0.6f to Color.Transparent, 1.0f to Color.Black.copy(alpha = 0.78f))))
                if (movie.isNew) NewBadge(modifier = Modifier.align(Alignment.TopEnd).padding(8.dp))
                if (movie.isWatched) {
                    Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.7f), modifier = Modifier.align(Alignment.TopStart).padding(8.dp)) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = "Watched", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(2.dp).size(18.dp))
                    }
                }
                if (movie.progressFraction > 0.01f && !movie.isWatched) {
                    AnimatedProgressBar(progress = movie.progressFraction, height = 3.dp, modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 10.dp, vertical = 8.dp))
                }
            }
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(movie.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val meta = listOfNotNull(
                    movie.year?.toString(),
                    LibraryRepository.formatDurationShort(movie.durationMs).takeIf { it.isNotEmpty() }
                ).joinToString(" · ").ifBlank { "Movie" }
                Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.padding(horizontal = 28.dp)
    )
}
