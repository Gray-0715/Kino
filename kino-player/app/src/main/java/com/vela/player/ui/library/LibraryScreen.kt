package com.vela.player.ui.library

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vela.player.data.local.entity.MediaItemEntity
import com.vela.player.domain.model.MovieCardModel
import com.vela.player.domain.model.SeriesCardModel
import com.vela.player.ui.components.EditMediaMetadataSheet
import com.vela.player.ui.components.PressScaleCard
import com.vela.player.ui.components.VelaEmptyState
import com.vela.player.ui.components.VelaMediaImage
import com.vela.player.ui.home.MovieShelfCard
import com.vela.player.ui.home.SeriesPosterCard

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    onPlayMedia: (fingerprint: String) -> Unit,
    onOpenSeries: (seriesId: String) -> Unit,
    bottomBarPadding: PaddingValues = PaddingValues(0.dp),
    viewModel: LibraryViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    var selectedSeriesAction by remember { mutableStateOf<SeriesCardModel?>(null) }
    var renameSeriesTarget by remember { mutableStateOf<SeriesCardModel?>(null) }
    var posterTargetSeriesId by remember { mutableStateOf<String?>(null) }
    var selectedMovieAction by remember { mutableStateOf<MovieCardModel?>(null) }
    var editMediaTarget by remember { mutableStateOf<MediaItemEntity?>(null) }
    var editMovieTarget by remember { mutableStateOf<MovieCardModel?>(null) }
    var expandedFolderPath by remember { mutableStateOf<String?>(null) }

    val posterPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        val sid = posterTargetSeriesId
        if (uri != null && sid != null) viewModel.setSeriesPoster(sid, uri)
        posterTargetSeriesId = null
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
    ) {
        // Header + Search
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Library",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground
            )

            OutlinedTextField(
                value = state.searchQuery,
                onValueChange = viewModel::updateSearch,
                placeholder = { Text("Search series, movies, or files") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (state.searchQuery.isNotEmpty()) {
                        IconButton(onClick = { viewModel.updateSearch("") }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surface,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
                ),
                modifier = Modifier.fillMaxWidth()
            )

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                val tabs = listOf(
                    LibraryTab.SERIES to "Series",
                    LibraryTab.MOVIES to "Movies",
                    LibraryTab.FOLDERS to "Folders"
                )
                tabs.forEachIndexed { index, (tab, label) ->
                    SegmentedButton(
                        selected = state.selectedTab == tab,
                        onClick = { viewModel.selectTab(tab) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = tabs.size),
                        colors = SegmentedButtonDefaults.colors(
                            activeContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            activeContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ),
                        icon = {},
                        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 8.dp),
                        label = { Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1) }
                    )
                }
            }
        }

        val listBottomPadding = bottomBarPadding.calculateBottomPadding() + 24.dp

        when (state.selectedTab) {
            LibraryTab.SERIES -> {
                if (state.series.isEmpty()) {
                    VelaEmptyState(
                        icon = Icons.Rounded.VideoLibrary,
                        title = if (state.searchQuery.isBlank()) "No series yet" else "No matching series",
                        message = if (state.searchQuery.isBlank()) {
                            "Episodes with season/episode patterns or grouped folders appear here automatically."
                        } else {
                            "Try a different title or check Folders."
                        }
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 148.dp),
                        contentPadding = PaddingValues(
                            start = 20.dp,
                            end = 20.dp,
                            top = 8.dp,
                            bottom = listBottomPadding
                        ),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(items = state.series, key = { it.seriesId }) { series ->
                            SeriesPosterCard(
                                series = series,
                                onClick = { onOpenSeries(series.seriesId) },
                                onLongClick = { selectedSeriesAction = series },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }

            LibraryTab.MOVIES -> {
                if (state.movies.isEmpty()) {
                    VelaEmptyState(
                        icon = Icons.Rounded.Movie,
                        title = if (state.searchQuery.isBlank()) "No movies yet" else "No matching movies",
                        message = if (state.searchQuery.isBlank()) {
                            "Standalone films without episode numbers show up here."
                        } else {
                            "Try another search term."
                        }
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 148.dp),
                        contentPadding = PaddingValues(
                            start = 20.dp,
                            end = 20.dp,
                            top = 8.dp,
                            bottom = listBottomPadding
                        ),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(items = state.movies, key = { it.fingerprint }) { movie ->
                            MovieShelfCard(
                                movie = movie,
                                onClick = { onPlayMedia(movie.fingerprint) },
                                onLongClick = { selectedMovieAction = movie },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }

            LibraryTab.FOLDERS -> {
                if (state.folders.isEmpty()) {
                    VelaEmptyState(
                        icon = Icons.Rounded.Folder,
                        title = "No folders found",
                        message = "Add folders in Settings to scan your device storage."
                    )
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(
                            start = 20.dp,
                            end = 20.dp,
                            top = 8.dp,
                            bottom = listBottomPadding
                        ),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        state.folders.forEach { folder ->
                            val isExpanded = expandedFolderPath == folder.folderPath || state.searchQuery.isNotBlank()
                            item(key = "folder:" + folder.folderPath, contentType = "folder") {
                                Surface(
                                    shape = RoundedCornerShape(18.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    expandedFolderPath = if (isExpanded) null else folder.folderPath
                                                }
                                                .padding(horizontal = 16.dp, vertical = 14.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Folder,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = folder.folderName,
                                                    style = MaterialTheme.typography.titleMedium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = "${folder.items.size} ${if (folder.items.size == 1) "video" else "videos"}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            if (isExpanded) {
                                items(folder.items, key = { "file:" + it.fingerprint }, contentType = { "video" }) { item ->
                                    PressScaleCard(
                                        onClick = { onPlayMedia(item.fingerprint) },
                                        onLongClick = { editMediaTarget = item },
                                        shape = RoundedCornerShape(12.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(MaterialTheme.colorScheme.surface)
                                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                                                .padding(10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            VelaMediaImage(
                                                path = item.thumbnailPath,
                                                contentDescription = item.fileName,
                                                modifier = Modifier
                                                    .width(88.dp)
                                                    .aspectRatio(16f / 9f)
                                                    .clip(RoundedCornerShape(8.dp))
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = item.fileName,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                val tag = if (item.isSeries && item.season != null && item.episode != null) {
                                                    "${item.seriesTitle} · S${item.season}E${item.episode}"
                                                } else {
                                                    item.seriesTitle
                                                }
                                                Text(
                                                    text = tag,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Long-press sheets
    selectedSeriesAction?.let { series ->
        ModalBottomSheet(
            onDismissRequest = { selectedSeriesAction = null },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ) {
            Column(modifier = Modifier.padding(bottom = 28.dp)) {
                Text(
                    series.title,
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

    renameSeriesTarget?.let { target ->
        var text by remember(target.seriesId) { mutableStateOf(target.title) }
        AlertDialog(
            onDismissRequest = { renameSeriesTarget = null },
            title = { Text("Rename series") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true) },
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

    selectedMovieAction?.let { movie ->
        ModalBottomSheet(
            onDismissRequest = { selectedMovieAction = null },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ) {
            Column(modifier = Modifier.padding(bottom = 28.dp)) {
                Text(
                    movie.title,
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
                viewModel.saveMediaOverride(movie.fingerprint, title, season, ep, epTitle, isMovie)
                editMovieTarget = null
            }
        )
    }

    editMediaTarget?.let { item ->
        EditMediaMetadataSheet(
            initialTitle = item.seriesTitle,
            initialSeason = item.season,
            initialEpisode = item.episode,
            initialEpisodeTitle = item.episodeTitle,
            initialIsMovie = !item.isSeries,
            fileName = item.fileName,
            onDismiss = { editMediaTarget = null },
            onSave = { title, season, ep, epTitle, isMovie ->
                viewModel.saveMediaOverride(item.fingerprint, title, season, ep, epTitle, isMovie)
                editMediaTarget = null
            }
        )
    }
}
