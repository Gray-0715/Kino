package com.kino.desktop.ui.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kino.desktop.data.local.MediaItemEntity
import com.kino.desktop.data.repository.LibraryRepository
import com.kino.desktop.domain.model.FolderGroupModel
import com.kino.desktop.domain.model.HomeLibraryData
import com.kino.desktop.domain.model.MovieCardModel
import com.kino.desktop.domain.model.SeriesCardModel
import com.kino.desktop.ui.components.*
import com.kino.desktop.ui.home.MovieShelfCard
import com.kino.desktop.ui.home.SeriesPosterCard
import com.kino.desktop.ui.player.DesktopOverlaySheet
import kotlinx.coroutines.launch
import java.io.File

enum class LibraryTab { SERIES, MOVIES, FOLDERS }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    data: HomeLibraryData,
    folders: List<FolderGroupModel>,
    repository: LibraryRepository,
    onPlayMedia: (fingerprint: String) -> Unit,
    onOpenSeries: (seriesId: String) -> Unit,
    onPickImageFile: () -> File?,
    initialTab: LibraryTab = LibraryTab.SERIES
) {
    val scope = rememberCoroutineScope()
    var selectedTab by remember(initialTab) { mutableStateOf(initialTab) }
    var searchQuery by remember { mutableStateOf("") }
    var expandedFolderPath by remember { mutableStateOf<String?>(null) }

    var selectedSeriesAction by remember { mutableStateOf<SeriesCardModel?>(null) }
    var renameSeriesTarget by remember { mutableStateOf<SeriesCardModel?>(null) }
    var selectedMovieAction by remember { mutableStateOf<MovieCardModel?>(null) }
    var editMovieTarget by remember { mutableStateOf<MovieCardModel?>(null) }
    var editMediaTarget by remember { mutableStateOf<MediaItemEntity?>(null) }

    val q = searchQuery.trim().lowercase()
    val filteredSeries = remember(data.series, q) {
        if (q.isEmpty()) data.series else data.series.filter { it.title.lowercase().contains(q) }
    }
    val filteredMovies = remember(data.movies, q) {
        if (q.isEmpty()) data.movies else data.movies.filter { it.title.lowercase().contains(q) || it.fileName.lowercase().contains(q) }
    }
    val filteredFolders = remember(folders, q) {
        if (q.isEmpty()) folders else folders.mapNotNull { fg ->
            val matching = fg.items.filter { it.fileName.lowercase().contains(q) || it.seriesTitle.lowercase().contains(q) }
            if (matching.isEmpty() && !fg.folderName.lowercase().contains(q)) null
            else fg.copy(items = matching.ifEmpty { fg.items })
        }
    }

    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // Header + Search + Tabs (big-screen horizontal row when wide)
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Library", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onBackground)
                SingleChoiceSegmentedButtonRow(modifier = Modifier.widthIn(min = 280.dp, max = 360.dp)) {
                    val tabs = listOf(
                        LibraryTab.SERIES to "Series",
                        LibraryTab.MOVIES to "Movies",
                        LibraryTab.FOLDERS to "Folders"
                    )
                    tabs.forEachIndexed { index, (tab, label) ->
                        SegmentedButton(
                            selected = selectedTab == tab,
                            onClick = { selectedTab = tab },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = tabs.size),
                            colors = SegmentedButtonDefaults.colors(
                                activeContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                activeContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                            ),
                            icon = {},
                            label = { Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1) }
                        )
                    }
                }
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search series, movies, or files") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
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
        }

        when (selectedTab) {
            LibraryTab.SERIES -> {
                if (filteredSeries.isEmpty()) {
                    KinoEmptyState(
                        icon = Icons.Rounded.VideoLibrary,
                        title = if (q.isEmpty()) "No series yet" else "No matching series",
                        message = if (q.isEmpty()) "Episodes with season/episode patterns or grouped folders appear here automatically." else "Try a different title or check Folders."
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 172.dp),
                        contentPadding = PaddingValues(start = 28.dp, end = 28.dp, top = 4.dp, bottom = 32.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(filteredSeries, key = { it.seriesId }) { series ->
                            SeriesPosterCard(
                                series = series,
                                onClick = { onOpenSeries(series.seriesId) },
                                onContextAction = { selectedSeriesAction = series },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }

            LibraryTab.MOVIES -> {
                if (filteredMovies.isEmpty()) {
                    KinoEmptyState(
                        icon = Icons.Rounded.Movie,
                        title = if (q.isEmpty()) "No movies yet" else "No matching movies",
                        message = if (q.isEmpty()) "Standalone films without episode numbers show up here." else "Try another search term."
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 172.dp),
                        contentPadding = PaddingValues(start = 28.dp, end = 28.dp, top = 4.dp, bottom = 32.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(filteredMovies, key = { it.fingerprint }) { movie ->
                            MovieShelfCard(
                                movie = movie,
                                onClick = { onPlayMedia(movie.fingerprint) },
                                onContextAction = { selectedMovieAction = movie },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }

            LibraryTab.FOLDERS -> {
                if (filteredFolders.isEmpty()) {
                    KinoEmptyState(
                        icon = Icons.Rounded.Folder,
                        title = "No folders found",
                        message = "Add folders in Settings or drag a folder onto the window."
                    )
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(start = 28.dp, end = 28.dp, top = 4.dp, bottom = 32.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        filteredFolders.forEach { folder ->
                            val isExpanded = expandedFolderPath == folder.folderPath || q.isNotEmpty()
                            item(key = "folder:${folder.folderPath}") {
                                Surface(
                                    shape = RoundedCornerShape(18.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { expandedFolderPath = if (isExpanded) null else folder.folderPath }
                                            .padding(horizontal = 18.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                                    ) {
                                        Icon(Icons.Rounded.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(folder.folderName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(
                                                "${folder.items.size} ${if (folder.items.size == 1) "video" else "videos"} · ${folder.folderPath}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Icon(
                                            if (isExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                            if (isExpanded) {
                                items(folder.items, key = { "file:${it.fingerprint}" }) { item ->
                                    PressScaleCard(
                                        onClick = { onPlayMedia(item.fingerprint) },
                                        onContextAction = { editMediaTarget = item },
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
                                            KinoMediaImage(
                                                path = item.thumbnailPath,
                                                contentDescription = item.fileName,
                                                modifier = Modifier.width(104.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp))
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(item.fileName, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                                val tag = if (item.isSeries && item.season != null && item.episode != null) {
                                                    "${item.seriesTitle} · S${item.season}E${item.episode}"
                                                } else item.seriesTitle
                                                Text(tag, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true) },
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
                    modifier = Modifier.clickable { editMovieTarget = movie; selectedMovieAction = null }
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
            initialTitle = movie.title, initialSeason = null, initialEpisode = null, initialEpisodeTitle = null,
            initialIsMovie = true, fileName = movie.fileName,
            onDismiss = { editMovieTarget = null },
            onSave = { t, s, e, et, isM ->
                scope.launch { repository.saveMediaOverride(movie.fingerprint, t, s, e, et, isM) }
                editMovieTarget = null
            }
        )
    }

    editMediaTarget?.let { item ->
        EditMediaMetadataDialog(
            initialTitle = item.seriesTitle, initialSeason = item.season, initialEpisode = item.episode,
            initialEpisodeTitle = item.episodeTitle, initialIsMovie = !item.isSeries, fileName = item.fileName,
            onDismiss = { editMediaTarget = null },
            onSave = { t, s, e, et, isM ->
                scope.launch { repository.saveMediaOverride(item.fingerprint, t, s, e, et, isM) }
                editMediaTarget = null
            }
        )
    }
}
