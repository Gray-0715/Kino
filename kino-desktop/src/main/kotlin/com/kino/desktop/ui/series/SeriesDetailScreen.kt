package com.kino.desktop.ui.series

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kino.desktop.data.repository.LibraryRepository
import com.kino.desktop.domain.model.EpisodeUiModel
import com.kino.desktop.ui.components.*
import com.kino.desktop.ui.player.DesktopOverlaySheet
import com.kino.desktop.ui.theme.LocalReducedMotion
import kotlinx.coroutines.launch
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SeriesDetailScreen(
    seriesId: String,
    repository: LibraryRepository,
    onBack: () -> Unit,
    onPlayEpisode: (fingerprint: String, startFromBeginning: Boolean) -> Unit,
    onPickImageFile: () -> File?
) {
    val detail by remember(seriesId) { repository.observeSeriesDetail(seriesId) }.collectAsState(initial = null)
    var chosenSeason by remember(seriesId) { mutableStateOf<Int?>(null) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val reducedMotion = LocalReducedMotion.current

    var showMenu by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var episodeActionSheet by remember { mutableStateOf<EpisodeUiModel?>(null) }
    var editEpisodeTarget by remember { mutableStateOf<EpisodeUiModel?>(null) }
    var markEarlierPrompt by remember { mutableStateOf<EpisodeUiModel?>(null) }

    val currentDetail = detail
    val activeSeason = remember(currentDetail, chosenSeason) {
        chosenSeason?.takeIf { currentDetail?.seasons?.contains(it) == true }
            ?: currentDetail?.primaryActionEpisode?.season
            ?: currentDetail?.seasons?.firstOrNull()
            ?: 1
    }

    val headerCollapseFraction by remember {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0) 1f
            else (listState.firstVisibleItemScrollOffset / 460f).coerceIn(0f, 1f)
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (currentDetail != null) {
            val seasonEpisodes = currentDetail.episodesBySeason[activeSeason].orEmpty()

            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 36.dp)
            ) {
                item(key = "hero_header") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(380.dp)
                            .clip(RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp))
                    ) {
                        KinoMediaImage(
                            path = currentDetail.backdropPath ?: currentDetail.posterPath,
                            contentDescription = currentDetail.title,
                            showPlaceholderIcon = false,
                            modifier = Modifier
                                .matchParentSize()
                                .graphicsLayer {
                                    translationY = if (reducedMotion || listState.firstVisibleItemIndex > 0) 0f
                                    else listState.firstVisibleItemScrollOffset * 0.42f
                                }
                        )
                        Box(
                            modifier = Modifier.matchParentSize().background(
                                Brush.verticalGradient(
                                    0.0f to Color.Black.copy(alpha = 0.62f),
                                    0.28f to Color.Black.copy(alpha = 0.24f),
                                    0.68f to Color.Black.copy(alpha = 0.80f),
                                    1.0f to MaterialTheme.colorScheme.background
                                )
                            )
                        )
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .widthIn(max = 760.dp)
                                .fillMaxWidth()
                                .padding(horizontal = 32.dp, vertical = 24.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(currentDetail.title, style = MaterialTheme.typography.displaySmall, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val metaParts = buildList {
                                currentDetail.year?.let { add(it.toString()) }
                                add("${currentDetail.seasons.size} ${if (currentDetail.seasons.size == 1) "Season" else "Seasons"}")
                                add("${currentDetail.watchedCount}/${currentDetail.totalCount} watched")
                            }
                            Text(metaParts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.82f))
                            currentDetail.overview?.takeIf { it.isNotBlank() }?.let { overview ->
                                Text(overview, style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.76f), maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                            currentDetail.primaryActionEpisode?.let { target ->
                                Spacer(Modifier.height(6.dp))
                                Button(
                                    onClick = { onPlayEpisode(target.media.fingerprint, false) },
                                    shape = RoundedCornerShape(14.dp),
                                    contentPadding = PaddingValues(vertical = 13.dp, horizontal = 28.dp),
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                                    Spacer(Modifier.width(8.dp))
                                    val verb = if (currentDetail.primaryActionIsResume) "Resume" else "Play"
                                    Text("$verb ${target.displayCode}")
                                }
                            }
                        }
                    }
                }

                if (currentDetail.seasons.size > 1) {
                    item(key = "season_chips") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 28.dp, vertical = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(currentDetail.seasons, key = { "season_$it" }) { seasonNum ->
                                FilterChip(
                                    selected = seasonNum == activeSeason,
                                    onClick = { chosenSeason = seasonNum },
                                    label = { Text(if (seasonNum == 0) "Specials" else "Season $seasonNum") },
                                    shape = RoundedCornerShape(12.dp),
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                )
                            }
                        }
                    }
                } else {
                    item(key = "season_single_header") {
                        Text(
                            text = if (activeSeason == 0) "Specials" else "Season $activeSeason",
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.padding(horizontal = 28.dp, vertical = 16.dp)
                        )
                    }
                }

                items(seasonEpisodes, key = { it.media.fingerprint }) { ep ->
                    EpisodeRowCard(
                        episode = ep,
                        onClick = {
                            if (ep.isNextToWatch || ep.isWatched || ep.positionMs > 0L) {
                                onPlayEpisode(ep.media.fingerprint, false)
                            } else {
                                scope.launch {
                                    if (repository.hasEarlierUnwatchedEpisodes(seriesId, ep.season, ep.episode)) {
                                        markEarlierPrompt = ep
                                    } else {
                                        onPlayEpisode(ep.media.fingerprint, false)
                                    }
                                }
                            }
                        },
                        onContextAction = { episodeActionSheet = ep },
                        modifier = Modifier.padding(horizontal = 28.dp, vertical = 6.dp)
                    )
                }
            }
        }

        // Collapsing top bar
        val topBarBgColor = MaterialTheme.colorScheme.background
        val topBarIconTint = lerp(Color.White, MaterialTheme.colorScheme.onBackground, headerCollapseFraction)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind { drawRect(topBarBgColor.copy(alpha = headerCollapseFraction * 0.94f)) }
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = topBarIconTint)
                }
                if (headerCollapseFraction > 0.5f && currentDetail != null) {
                    Text(
                        currentDetail.title,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
            }
            Box {
                IconButton(onClick = { showMenu = true }) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = "Series options", tint = topBarIconTint)
                }
                DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                    DropdownMenuItem(
                        text = { Text(if (currentDetail?.hasCustomPoster == true) "Change custom cover" else "Set custom cover") },
                        leadingIcon = { Icon(Icons.Rounded.Image, contentDescription = null) },
                        onClick = {
                            showMenu = false
                            val file = onPickImageFile()
                            if (file != null) scope.launch { repository.setSeriesCustomPoster(seriesId, file) }
                        }
                    )
                    if (currentDetail?.hasCustomPoster == true) {
                        DropdownMenuItem(
                            text = { Text("Remove custom cover") },
                            leadingIcon = { Icon(Icons.Rounded.Close, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                scope.launch { repository.clearSeriesCustomPoster(seriesId) }
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Rename series") },
                        leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                        onClick = { showMenu = false; showRenameDialog = true }
                    )
                }
            }
        }
    }

    episodeActionSheet?.let { ep ->
        DesktopOverlaySheet(onDismiss = { episodeActionSheet = null }, maxWidthDp = 440) {
            Column(modifier = Modifier.padding(vertical = 14.dp)) {
                Text("${ep.displayCode} · ${ep.displayTitle}", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                ListItem(
                    headlineContent = { Text("Play from start") },
                    leadingContent = { Icon(Icons.Rounded.PlayArrow, contentDescription = null) },
                    modifier = Modifier.clickable { episodeActionSheet = null; onPlayEpisode(ep.media.fingerprint, true) }
                )
                ListItem(
                    headlineContent = { Text(if (ep.isWatched) "Mark unwatched" else "Mark watched") },
                    leadingContent = { Icon(if (ep.isWatched) Icons.Rounded.RadioButtonUnchecked else Icons.Rounded.CheckCircle, contentDescription = null) },
                    modifier = Modifier.clickable {
                        scope.launch { repository.markWatched(ep.media.fingerprint, !ep.isWatched) }
                        episodeActionSheet = null
                    }
                )
                ListItem(
                    headlineContent = { Text("Reset progress") },
                    leadingContent = { Icon(Icons.Rounded.Replay, contentDescription = null) },
                    modifier = Modifier.clickable {
                        scope.launch { repository.resetProgress(ep.media.fingerprint) }
                        episodeActionSheet = null
                    }
                )
                ListItem(
                    headlineContent = { Text("Edit episode / move series") },
                    leadingContent = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                    modifier = Modifier.clickable { editEpisodeTarget = ep; episodeActionSheet = null }
                )
            }
        }
    }

    markEarlierPrompt?.let { ep ->
        AlertDialog(
            onDismissRequest = { markEarlierPrompt = null },
            title = { Text("Mark earlier episodes watched?") },
            text = { Text("You're jumping ahead to ${ep.displayCode}. Would you like to mark earlier episodes as watched?") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch { repository.markEarlierEpisodesWatched(seriesId, ep.season, ep.episode) }
                    markEarlierPrompt = null
                    onPlayEpisode(ep.media.fingerprint, false)
                }) { Text("Mark & play") }
            },
            dismissButton = {
                TextButton(onClick = {
                    markEarlierPrompt = null
                    onPlayEpisode(ep.media.fingerprint, false)
                }) { Text("Just play") }
            }
        )
    }

    if (showRenameDialog && currentDetail != null) {
        var text by remember(currentDetail.title) { mutableStateOf(currentDetail.title) }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("Rename series") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch { repository.renameEntireSeries(seriesId, text) }
                    showRenameDialog = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showRenameDialog = false }) { Text("Cancel") } }
        )
    }

    editEpisodeTarget?.let { ep ->
        EditMediaMetadataDialog(
            initialTitle = ep.media.seriesTitle, initialSeason = ep.season, initialEpisode = ep.episode,
            initialEpisodeTitle = ep.media.episodeTitle, initialIsMovie = false, fileName = ep.media.fileName,
            onDismiss = { editEpisodeTarget = null },
            onSave = { title, season, episode, epTitle, isMovie ->
                scope.launch { repository.saveMediaOverride(ep.media.fingerprint, title, season, episode, epTitle, isMovie) }
                editEpisodeTarget = null
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EpisodeRowCard(
    episode: EpisodeUiModel,
    onClick: () -> Unit,
    onContextAction: () -> Unit,
    modifier: Modifier = Modifier
) {
    val borderColor = if (episode.isNextToWatch) MaterialTheme.colorScheme.primary.copy(alpha = 0.80f)
    else MaterialTheme.colorScheme.outlineVariant

    PressScaleCard(
        onClick = onClick,
        onContextAction = onContextAction,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    if (episode.isNextToWatch) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                    else MaterialTheme.colorScheme.surface
                )
                .border(1.dp, borderColor, RoundedCornerShape(16.dp))
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(modifier = Modifier.width(184.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(11.dp))) {
                KinoMediaImage(path = episode.media.thumbnailPath, contentDescription = episode.displayTitle, modifier = Modifier.fillMaxSize())
                if (episode.isNew) NewBadge(modifier = Modifier.align(Alignment.TopStart).padding(6.dp))
                if (episode.isWatched) {
                    Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.7f), modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = "Watched", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(2.dp).size(18.dp))
                    }
                }
                if (episode.progressFraction > 0.01f && !episode.isWatched) {
                    AnimatedProgressBar(
                        progress = episode.progressFraction,
                        height = 3.dp,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 6.dp, vertical = 5.dp)
                    )
                }
            }

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    Text(
                        LibraryRepository.formatSeasonEp(episode.season, episode.episode, episode.episodeEnd),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (episode.isNextToWatch) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (episode.isNextToWatch) {
                        Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                            Text(
                                text = if (episode.positionMs > 0L && !episode.isWatched) "Resume" else "Up next",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                Text(episode.displayTitle, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (episode.remainingText.isNotEmpty()) {
                    Text(episode.remainingText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            IconButton(onClick = onContextAction) {
                Icon(Icons.Rounded.MoreVert, contentDescription = "Episode actions", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
