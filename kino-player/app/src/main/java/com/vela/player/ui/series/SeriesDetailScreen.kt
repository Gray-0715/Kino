package com.vela.player.ui.series

import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vela.player.data.repository.LibraryRepository
import com.vela.player.domain.model.EpisodeUiModel
import com.vela.player.ui.components.AnimatedProgressBar
import com.vela.player.ui.components.EditMediaMetadataSheet
import com.vela.player.ui.components.NewBadge
import com.vela.player.ui.components.PressScaleCard
import com.vela.player.ui.components.VelaMediaImage
import com.vela.player.ui.components.VelaPrimaryButton
import com.vela.player.ui.components.sharedSeriesTransition
import com.vela.player.ui.theme.LocalReducedMotion
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SeriesDetailScreen(
    onBack: () -> Unit,
    onPlayEpisode: (fingerprint: String, startFromBeginning: Boolean) -> Unit,
    viewModel: SeriesDetailViewModel = hiltViewModel()
) {
    val detail by viewModel.detail.collectAsStateWithLifecycle()
    val chosenSeason by viewModel.selectedSeason.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val reducedMotion = LocalReducedMotion.current

    var showMenu by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var episodeActionSheet by remember { mutableStateOf<EpisodeUiModel?>(null) }
    var editEpisodeTarget by remember { mutableStateOf<EpisodeUiModel?>(null) }
    var markEarlierPrompt by remember { mutableStateOf<EpisodeUiModel?>(null) }

    val posterPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) viewModel.setCustomPoster(uri)
    }

    val currentDetail = detail
    val activeSeason = remember(currentDetail, chosenSeason) {
        chosenSeason?.takeIf { currentDetail?.seasons?.contains(it) == true }
            ?: currentDetail?.primaryActionEpisode?.season
            ?: currentDetail?.seasons?.firstOrNull()
            ?: 1
    }

    // Parallax and collapsing top bar alpha driven smoothly at 120 Hz
    val headerCollapseFraction by remember {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0) 1f
            else (listState.firstVisibleItemScrollOffset / 520f).coerceIn(0f, 1f)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        if (currentDetail != null) {
            val seasonEpisodes = currentDetail.episodesBySeason[activeSeason].orEmpty()

            val navBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = navBottomPadding + 32.dp)
            ) {
                // Parallax Hero Header
                item(key = "hero_header") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 340.dp)
                            .clip(RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp))
                    ) {
                        VelaMediaImage(
                            path = currentDetail.backdropPath ?: currentDetail.posterPath,
                            contentDescription = currentDetail.title,
                            showPlaceholderIcon = false,
                            modifier = Modifier
                                .matchParentSize()
                                .sharedSeriesTransition(currentDetail.seriesId)
                                .graphicsLayer {
                                    translationY = if (reducedMotion || listState.firstVisibleItemIndex > 0) {
                                        0f
                                    } else {
                                        listState.firstVisibleItemScrollOffset * 0.42f
                                    }
                                }
                        )

                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .background(
                                    Brush.verticalGradient(
                                        0.0f to Color.Black.copy(alpha = 0.22f),
                                        0.18f to Color.Transparent,
                                        0.56f to Color(0xFF0A0A0D).copy(alpha = 0.26f),
                                        0.80f to Color(0xFF0A0A0D).copy(alpha = 0.78f),
                                        1.0f to MaterialTheme.colorScheme.background
                                    )
                                )
                        )

                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .fillMaxWidth()
                                .padding(start = 20.dp, end = 20.dp, top = 88.dp, bottom = 18.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = currentDetail.title,
                                style = MaterialTheme.typography.displaySmall,
                                color = Color.White,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            val metaParts = buildList {
                                currentDetail.year?.let { add(it.toString()) }
                                add("${currentDetail.seasons.size} ${if (currentDetail.seasons.size == 1) "Season" else "Seasons"}")
                                add("${currentDetail.watchedCount}/${currentDetail.totalCount} watched")
                            }
                            Text(
                                text = metaParts.joinToString(" · "),
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White.copy(alpha = 0.86f)
                            )
                            currentDetail.overview?.takeIf { it.isNotBlank() }?.let { overview ->
                                Text(
                                    text = overview,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.White.copy(alpha = 0.80f),
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            currentDetail.primaryActionEpisode?.let { target ->
                                Spacer(Modifier.height(4.dp))
                                VelaPrimaryButton(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onPlayEpisode(target.media.fingerprint, false)
                                    },
                                    shape = RoundedCornerShape(14.dp),
                                    contentPadding = PaddingValues(vertical = 13.dp, horizontal = 20.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                                    Spacer(Modifier.width(8.dp))
                                    val verb = if (currentDetail.primaryActionIsResume) "Resume" else "Play"
                                    Text("$verb ${LibraryRepository.formatSeasonEp(target.season, target.episode, target.episodeEnd)}", style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                }

                // Season selector pills
                if (currentDetail.seasons.size > 1) {
                    item(key = "season_chips") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(items = currentDetail.seasons, key = { "season_$it" }) { seasonNum ->
                                val selected = seasonNum == activeSeason
                                FilterChip(
                                    selected = selected,
                                    onClick = { viewModel.selectSeason(seasonNum) },
                                    label = {
                                        Text(if (seasonNum == 0) "Specials" else "Season $seasonNum")
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary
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
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)
                        )
                    }
                }

                // Ordered Episodes List
                items(
                    items = seasonEpisodes,
                    key = { it.media.fingerprint }
                ) { ep ->
                    EpisodeRowCard(
                        episode = ep,
                        onClick = {
                            if (ep.isNextToWatch || ep.isWatched || ep.positionMs > 0L) {
                                onPlayEpisode(ep.media.fingerprint, false)
                            } else {
                                scope.launch {
                                    if (viewModel.shouldPromptMarkEarlierWatched(ep.season, ep.episode)) {
                                        markEarlierPrompt = ep
                                    } else {
                                        onPlayEpisode(ep.media.fingerprint, false)
                                    }
                                }
                            }
                        },
                        onLongClick = { episodeActionSheet = ep },
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
                    )
                }
            }
        }

        // Collapsing Pinned Top Bar (draw-phase background + adaptive icon tint for Light/Dark)
        val topBarBgColor = MaterialTheme.colorScheme.background
        val topBarIconTint = lerp(Color.White, MaterialTheme.colorScheme.onBackground, headerCollapseFraction)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    drawRect(topBarBgColor.copy(alpha = headerCollapseFraction * 0.94f))
                }
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = topBarIconTint
                    )
                }
                if (headerCollapseFraction > 0.5f && currentDetail != null) {
                    Text(
                        text = currentDetail.title,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 4.dp)
                    )
                }
            }

            Box {
                IconButton(onClick = { showMenu = true }) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "Series options",
                        tint = topBarIconTint
                    )
                }
                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false }
                ) {
                    DropdownMenuItem(
                        text = {
                            Text(if (currentDetail?.hasCustomPoster == true) "Change custom cover" else "Set custom cover")
                        },
                        leadingIcon = { Icon(Icons.Rounded.Image, contentDescription = null) },
                        onClick = {
                            showMenu = false
                            posterPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }
                    )
                    if (currentDetail?.hasCustomPoster == true) {
                        DropdownMenuItem(
                            text = { Text("Remove custom cover") },
                            leadingIcon = { Icon(Icons.Rounded.Close, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                viewModel.clearCustomPoster()
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Rename series") },
                        leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                        onClick = {
                            showMenu = false
                            showRenameDialog = true
                        }
                    )
                }
            }
        }
    }

    // Long-press Episode sheet
    episodeActionSheet?.let { ep ->
        ModalBottomSheet(
            onDismissRequest = { episodeActionSheet = null },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ) {
            Column(modifier = Modifier.padding(bottom = 28.dp)) {
                Text(
                    text = "${ep.displayCode} · ${ep.displayTitle}",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                ListItem(
                    headlineContent = { Text("Play from start") },
                    leadingContent = { Icon(Icons.Rounded.PlayArrow, contentDescription = null) },
                    modifier = Modifier.clickable {
                        episodeActionSheet = null
                        onPlayEpisode(ep.media.fingerprint, true)
                    }
                )
                ListItem(
                    headlineContent = { Text(if (ep.isWatched) "Mark unwatched" else "Mark watched") },
                    leadingContent = {
                        Icon(
                            if (ep.isWatched) Icons.Rounded.RadioButtonUnchecked else Icons.Rounded.CheckCircle,
                            contentDescription = null
                        )
                    },
                    modifier = Modifier.clickable {
                        viewModel.markWatched(ep.media.fingerprint, !ep.isWatched)
                        episodeActionSheet = null
                    }
                )
                ListItem(
                    headlineContent = { Text("Reset progress") },
                    leadingContent = { Icon(Icons.Rounded.Replay, contentDescription = null) },
                    modifier = Modifier.clickable {
                        viewModel.resetProgress(ep.media.fingerprint)
                        episodeActionSheet = null
                    }
                )
                ListItem(
                    headlineContent = { Text("Edit episode / move series") },
                    leadingContent = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                    modifier = Modifier.clickable {
                        editEpisodeTarget = ep
                        episodeActionSheet = null
                    }
                )
            }
        }
    }

    // Offer to mark earlier episodes watched when jumping straight to episode N
    markEarlierPrompt?.let { ep ->
        AlertDialog(
            onDismissRequest = { markEarlierPrompt = null },
            title = { Text("Mark earlier episodes watched?") },
            text = {
                Text("You're jumping ahead to ${ep.displayCode}. Would you like to mark earlier episodes as watched?")
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.markEarlierEpisodesWatched(ep.season, ep.episode)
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

    // Rename series dialog
    if (showRenameDialog && currentDetail != null) {
        var text by remember(currentDetail.title) { mutableStateOf(currentDetail.title) }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("Rename series") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.renameSeries(text)
                    showRenameDialog = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) { Text("Cancel") }
            }
        )
    }

    // Edit episode override sheet
    editEpisodeTarget?.let { ep ->
        EditMediaMetadataSheet(
            initialTitle = ep.media.seriesTitle,
            initialSeason = ep.season,
            initialEpisode = ep.episode,
            initialEpisodeTitle = ep.media.episodeTitle,
            initialIsMovie = false,
            fileName = ep.media.fileName,
            onDismiss = { editEpisodeTarget = null },
            onSave = { title, season, episode, epTitle, isMovie ->
                viewModel.saveEpisodeOverride(ep.media.fingerprint, title, season, episode, epTitle, isMovie)
                editEpisodeTarget = null
            }
        )
    }
}

@Composable
private fun EpisodeRowCard(
    episode: EpisodeUiModel,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val borderColor = if (episode.isNextToWatch) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.80f)
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }

    PressScaleCard(
        onClick = onClick,
        onLongClick = onLongClick,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    if (episode.isNextToWatch) MaterialTheme.colorScheme.primary.copy(alpha = 0.09f)
                    else MaterialTheme.colorScheme.surface
                )
                .border(1.dp, borderColor, RoundedCornerShape(16.dp))
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(136.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(11.dp))
            ) {
                VelaMediaImage(
                    path = episode.media.thumbnailPath,
                    contentDescription = episode.displayTitle,
                    modifier = Modifier.fillMaxSize()
                )
                if (episode.isNew) {
                    NewBadge(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp)
                    )
                }
                if (episode.isWatched) {
                    Surface(
                        shape = CircleShape,
                        color = Color.Black.copy(alpha = 0.7f),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = "Watched",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .padding(2.dp)
                                .size(18.dp)
                        )
                    }
                }
                if (episode.progressFraction > 0.01f && !episode.isWatched) {
                    AnimatedProgressBar(
                        progress = episode.progressFraction,
                        height = 3.dp,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 6.dp, vertical = 5.dp)
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = LibraryRepository.formatSeasonEp(episode.season, episode.episode, episode.episodeEnd),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (episode.isNextToWatch) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (episode.isNextToWatch) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.primary
                        ) {
                            Text(
                                text = if (episode.positionMs > 0L && !episode.isWatched) "Resume" else "Up next",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                Text(
                    text = episode.displayTitle,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (episode.remainingText.isNotEmpty()) {
                    Text(
                        text = episode.remainingText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
