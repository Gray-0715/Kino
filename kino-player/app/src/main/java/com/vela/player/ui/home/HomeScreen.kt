package com.vela.player.ui.home

import androidx.compose.foundation.layout.heightIn
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vela.player.R
import com.vela.player.domain.model.ContinueWatchingCard
import com.vela.player.domain.model.MovieCardModel
import com.vela.player.domain.model.RecentItemModel
import com.vela.player.domain.model.SeriesCardModel
import com.vela.player.ui.components.AnimatedProgressBar
import com.vela.player.ui.components.EditMediaMetadataSheet
import com.vela.player.ui.components.HomeSkeletonLoader
import com.vela.player.ui.components.NewBadge
import com.vela.player.ui.components.PressScaleCard
import com.vela.player.ui.components.VelaEmptyState
import com.vela.player.ui.components.VelaMediaImage
import com.vela.player.ui.components.sharedSeriesTransition

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onPlayMedia: (fingerprint: String) -> Unit,
    onOpenSeries: (seriesId: String) -> Unit,
    onOpenSettings: () -> Unit,
    bottomBarPadding: PaddingValues = PaddingValues(0.dp),
    viewModel: HomeViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current

    var selectedContinueAction by remember { mutableStateOf<ContinueWatchingCard?>(null) }
    var selectedSeriesAction by remember { mutableStateOf<SeriesCardModel?>(null) }
    var renameSeriesTarget by remember { mutableStateOf<SeriesCardModel?>(null) }
    var posterTargetSeriesId by remember { mutableStateOf<String?>(null) }
    var selectedMovieAction by remember { mutableStateOf<MovieCardModel?>(null) }
    var editMovieTarget by remember { mutableStateOf<MovieCardModel?>(null) }

    val posterPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        val sid = posterTargetSeriesId
        if (uri != null && sid != null) {
            viewModel.setSeriesPoster(sid, uri)
        }
        posterTargetSeriesId = null
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        if (state.isLoading) {
            HomeSkeletonLoader(modifier = Modifier.statusBarsPadding())
        } else if (state.data.totalMediaCount == 0 && state.data.heroContinue == null) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
            ) {
                HomeTopBar(
                    isScanning = state.scanStatus.isScanning,
                    scannedCount = state.scanStatus.scannedCount,
                    onRefresh = viewModel::triggerScan
                )
                VelaEmptyState(
                    icon = Icons.Rounded.Movie,
                    title = "No videos found yet",
                    message = "Drop a series or movie into Download or Movies, or adjust your library folders in Settings.",
                    actionLabel = if (state.scanStatus.isScanning) "Scanning…" else "Scan folders",
                    onAction = viewModel::triggerScan,
                    modifier = Modifier.weight(1f)
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    top = 0.dp,
                    bottom = bottomBarPadding.calculateBottomPadding() + 28.dp
                ),
                verticalArrangement = Arrangement.spacedBy(26.dp)
            ) {
                item(key = "header") {
                    HomeTopBar(
                        isScanning = state.scanStatus.isScanning,
                        scannedCount = state.scanStatus.scannedCount,
                        onRefresh = viewModel::triggerScan,
                        modifier = Modifier.statusBarsPadding()
                    )
                }

                // 1. Continue Watching Hero Card (1-tap resume, no dialogs)
                state.data.heroContinue?.let { hero ->
                    item(key = "hero_${hero.fingerprint}") {
                        ContinueHeroCard(
                            card = hero,
                            onResume = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onPlayMedia(hero.fingerprint)
                            },
                            onLongClick = { selectedContinueAction = hero },
                            modifier = Modifier.padding(horizontal = 20.dp)
                        )
                    }
                }

                // 2. Continue Watching Row (other in-progress series & movies)
                if (state.data.continueRow.isNotEmpty()) {
                    item(key = "continue_row") {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            SectionTitle("Continue watching")
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                items(
                                    items = state.data.continueRow,
                                    key = { "cw_${it.fingerprint}" }
                                ) { card ->
                                    ContinueRowCard(
                                        card = card,
                                        onClick = { onPlayMedia(card.fingerprint) },
                                        onLongClick = { selectedContinueAction = card }
                                    )
                                }
                            }
                        }
                    }
                }

                // 3. Recently Added
                if (state.data.recentlyAdded.isNotEmpty()) {
                    item(key = "recently_added") {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            SectionTitle("Recently added")
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                items(
                                    items = state.data.recentlyAdded,
                                    key = { "rec_${it.fingerprint}" }
                                ) { item ->
                                    RecentCard(
                                        item = item,
                                        onClick = {
                                            if (item.isSeries && item.seriesId != null) {
                                                onOpenSeries(item.seriesId)
                                            } else {
                                                onPlayMedia(item.fingerprint)
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                // 4. Series Shelf
                if (state.data.series.isNotEmpty()) {
                    item(key = "series_shelf") {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            SectionTitle("Series")
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                items(
                                    items = state.data.series,
                                    key = { "ser_${it.seriesId}" }
                                ) { series ->
                                    SeriesPosterCard(
                                        series = series,
                                        onClick = { onOpenSeries(series.seriesId) },
                                        onLongClick = { selectedSeriesAction = series }
                                    )
                                }
                            }
                        }
                    }
                }

                // 5. Movies Shelf
                if (state.data.movies.isNotEmpty()) {
                    item(key = "movies_shelf") {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            SectionTitle("Movies")
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                items(
                                    items = state.data.movies,
                                    key = { "mov_${it.fingerprint}" }
                                ) { movie ->
                                    MovieShelfCard(
                                        movie = movie,
                                        onClick = { onPlayMedia(movie.fingerprint) },
                                        onLongClick = { selectedMovieAction = movie }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Long-press sheet: Continue Watching item
    selectedContinueAction?.let { card ->
        ModalBottomSheet(
            onDismissRequest = { selectedContinueAction = null },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ) {
            Column(modifier = Modifier.padding(bottom = 28.dp)) {
                Text(
                    text = card.title,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
                )
                ListItem(
                    headlineContent = { Text("Mark watched") },
                    leadingContent = { Icon(Icons.Rounded.CheckCircle, contentDescription = null) },
                    modifier = Modifier.clickable {
                        viewModel.markWatched(card.fingerprint, true)
                        selectedContinueAction = null
                    }
                )
                ListItem(
                    headlineContent = { Text("Remove from Continue Watching") },
                    leadingContent = { Icon(Icons.Rounded.VisibilityOff, contentDescription = null) },
                    modifier = Modifier.clickable {
                        viewModel.removeFromContinueWatching(card.fingerprint, card.seriesId)
                        selectedContinueAction = null
                    }
                )
            }
        }
    }

    // Long-press sheet: Series poster card
    selectedSeriesAction?.let { series ->
        ModalBottomSheet(
            onDismissRequest = { selectedSeriesAction = null },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ) {
            Column(modifier = Modifier.padding(bottom = 28.dp)) {
                Text(
                    text = series.title,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
                )
                ListItem(
                    headlineContent = { Text("Pick poster from gallery") },
                    leadingContent = { Icon(Icons.Rounded.Image, contentDescription = null) },
                    modifier = Modifier.clickable {
                        posterTargetSeriesId = series.seriesId
                        selectedSeriesAction = null
                        posterPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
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

    // Rename series dialog
    renameSeriesTarget?.let { target ->
        var text by remember(target.seriesId) { mutableStateOf(target.title) }
        AlertDialog(
            onDismissRequest = { renameSeriesTarget = null },
            title = { Text("Rename series") },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    label = { Text("Series title") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.renameSeries(target.seriesId, text)
                    renameSeriesTarget = null
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { renameSeriesTarget = null }) { Text("Cancel") }
            }
        )
    }

    // Long-press sheet: Movie card
    selectedMovieAction?.let { movie ->
        ModalBottomSheet(
            onDismissRequest = { selectedMovieAction = null },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ) {
            Column(modifier = Modifier.padding(bottom = 28.dp)) {
                Text(
                    text = movie.title,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
                )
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
                        viewModel.markWatched(movie.fingerprint, !movie.isWatched)
                        selectedMovieAction = null
                    }
                )
                ListItem(
                    headlineContent = { Text("Reset progress") },
                    leadingContent = { Icon(Icons.Rounded.Replay, contentDescription = null) },
                    modifier = Modifier.clickable {
                        viewModel.resetProgress(movie.fingerprint)
                        selectedMovieAction = null
                    }
                )
            }
        }
    }

    editMovieTarget?.let { movie ->
        EditMediaMetadataSheet(
            initialTitle = movie.title,
            initialSeason = null,
            initialEpisode = null,
            initialEpisodeTitle = null,
            initialIsMovie = true,
            fileName = movie.fileName,
            onDismiss = { editMovieTarget = null },
            onSave = { title, season, ep, epTitle, isMovie ->
                viewModel.saveMovieOverride(movie.fingerprint, title, season, ep, epTitle, isMovie)
                editMovieTarget = null
            }
        )
    }
}

@Composable
private fun HomeTopBar(
    isScanning: Boolean,
    scannedCount: Int,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (isScanning) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = if (scannedCount > 0) "Scanning $scannedCount" else "Scanning",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier.semantics { contentDescription = "Scan library" }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Scan library",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun ContinueHeroCard(
    card: ContinueWatchingCard,
    onResume: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    PressScaleCard(
        onClick = onResume,
        onLongClick = onLongClick,
        shape = RoundedCornerShape(22.dp),
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(22.dp))
    ) {
        Box(modifier = Modifier.fillMaxWidth().heightIn(min = 244.dp)) {
            VelaMediaImage(
                path = card.backdropPath,
                contentDescription = card.title,
                showPlaceholderIcon = false,
                modifier = Modifier.matchParentSize()
            )
            // Soft cinematic bottom-weighted scrim so titles remain crisp over bright frames
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color(0xFF0A0A0D).copy(alpha = 0.14f),
                            0.36f to Color(0xFF0A0A0D).copy(alpha = 0.34f),
                            0.66f to Color(0xFF0A0A0D).copy(alpha = 0.82f),
                            1.0f to Color(0xFF0A0A0D).copy(alpha = 0.97f)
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
                    text = card.title,
                    style = MaterialTheme.typography.headlineMedium,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = card.subtitleLine,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.92f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (!card.isUpNext && card.progressFraction > 0f) {
                    Spacer(Modifier.height(4.dp))
                    AnimatedProgressBar(
                        progress = card.progressFraction,
                        height = 4.dp
                    )
                }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = onResume,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    contentPadding = PaddingValues(horizontal = 22.dp, vertical = 12.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (card.isUpNext) "Play next" else "Resume",
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }
    }
}

@Composable
private fun ContinueRowCard(
    card: ContinueWatchingCard,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    PressScaleCard(
        onClick = onClick,
        onLongClick = onLongClick,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .width(232.dp)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
    ) {
        Column(modifier = Modifier.background(MaterialTheme.colorScheme.surface)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
            ) {
                VelaMediaImage(
                    path = card.backdropPath,
                    contentDescription = card.title,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0.5f to Color.Transparent,
                                1.0f to Color.Black.copy(alpha = 0.72f)
                            )
                        )
                )
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.62f),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(40.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "Play",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
                if (!card.isUpNext && card.progressFraction > 0f) {
                    AnimatedProgressBar(
                        progress = card.progressFraction,
                        height = 3.dp,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                }
            }
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = card.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = card.subtitleLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun RecentCard(
    item: RecentItemModel,
    onClick: () -> Unit
) {
    PressScaleCard(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .width(196.dp)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
    ) {
        Column(modifier = Modifier.background(MaterialTheme.colorScheme.surface)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9.5f)
            ) {
                VelaMediaImage(
                    path = item.thumbnailPath,
                    contentDescription = item.title,
                    modifier = Modifier.fillMaxSize()
                )
                if (item.isNew) {
                    NewBadge(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                    )
                }
                if (item.progressFraction > 0.01f) {
                    AnimatedProgressBar(
                        progress = item.progressFraction,
                        height = 3.dp,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                    )
                }
            }
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = item.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun SeriesPosterCard(
    series: SeriesCardModel,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    PressScaleCard(
        onClick = onClick,
        onLongClick = onLongClick,
        shape = RoundedCornerShape(18.dp),
        modifier = modifier
            .width(152.dp)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
    ) {
        Column(modifier = Modifier.background(MaterialTheme.colorScheme.surface)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(3f / 4f)
            ) {
                VelaMediaImage(
                    path = series.posterPath,
                    contentDescription = series.title,
                    modifier = Modifier
                        .fillMaxSize()
                        .sharedSeriesTransition(series.seriesId)
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0.6f to Color.Transparent,
                                1.0f to Color.Black.copy(alpha = 0.78f)
                            )
                        )
                )
                if (series.hasNewEpisodes) {
                    NewBadge(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                    )
                }
                if (series.watchedEpisodes > 0 && series.totalEpisodes > 0) {
                    AnimatedProgressBar(
                        progress = series.watchedEpisodes.toFloat() / series.totalEpisodes.toFloat(),
                        height = 3.dp,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                }
            }
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = series.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${series.totalEpisodes} ${if (series.totalEpisodes == 1) "episode" else "episodes"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
fun MovieShelfCard(
    movie: MovieCardModel,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    PressScaleCard(
        onClick = onClick,
        onLongClick = onLongClick,
        shape = RoundedCornerShape(18.dp),
        modifier = modifier
            .width(152.dp)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
    ) {
        Column(modifier = Modifier.background(MaterialTheme.colorScheme.surface)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(3f / 4f)
            ) {
                VelaMediaImage(
                    path = movie.thumbnailPath,
                    contentDescription = movie.title,
                    modifier = Modifier.fillMaxSize()
                )
                if (movie.isNew) {
                    NewBadge(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                    )
                } else if (movie.isWatched) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "Watched",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .size(20.dp)
                    )
                }
                if (movie.progressFraction > 0.01f && !movie.isWatched) {
                    AnimatedProgressBar(
                        progress = movie.progressFraction,
                        height = 3.dp,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                }
            }
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = movie.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = movie.year?.toString() ?: "Movie",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.padding(horizontal = 20.dp)
    )
}
