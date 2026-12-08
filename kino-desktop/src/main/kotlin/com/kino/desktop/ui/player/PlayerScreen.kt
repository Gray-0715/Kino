package com.kino.desktop.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kino.desktop.playback.AspectMode
import com.kino.desktop.playback.MpvPlayerController
import com.kino.desktop.playback.SkikoGlHandles
import com.kino.desktop.playback.SubtitleOffsetHelper
import com.kino.desktop.ui.components.KinoMediaImage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import kotlin.math.abs

private enum class ActiveSheet { NONE, SUBTITLES, AUDIO, SPEED, MORE }

@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
fun PlayerScreen(
    controller: MpvPlayerController,
    skikoHandles: SkikoGlHandles?,
    isFullscreen: Boolean,
    isMiniPlayer: Boolean,
    onToggleFullscreen: () -> Unit,
    onToggleMiniPlayer: () -> Unit,
    onPickSubtitleFile: () -> File?,
    onBack: () -> Unit
) {
    val state by controller.uiState.collectAsState()
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }

    var frameTick by remember { mutableIntStateOf(0) }
    var controlsVisible by remember { mutableStateOf(true) }
    var lastActivityMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var activeSheet by remember { mutableStateOf(ActiveSheet.NONE) }
    var episodesDrawerOpen by remember { mutableStateOf(false) }

    var transientBanner by remember { mutableStateOf<String?>(null) }
    var bannerJob by remember { mutableStateOf<Job?>(null) }
    var scrubTargetMs by remember { mutableStateOf<Long?>(null) }
    var scrubDeltaMs by remember { mutableLongStateOf(0L) }
    var contextMenuOpen by remember { mutableStateOf(false) }

    fun pingActivity() {
        lastActivityMs = System.currentTimeMillis()
        controlsVisible = true
    }

    fun showTransientBanner(text: String) {
        transientBanner = text
        bannerJob?.cancel()
        bannerJob = scope.launch {
            delay(1_400L)
            transientBanner = null
        }
    }

    DisposableEffect(controller) {
        controller.attachFrameCallback {
            javax.swing.SwingUtilities.invokeLater { frameTick++ }
        }
        onDispose {}
    }

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    LaunchedEffect(state.toastMessage) {
        state.toastMessage?.let { msg ->
            showTransientBanner(msg)
            controller.clearToast()
        }
    }

    // Auto-hide controls after 3s of mouse inactivity while playing
    LaunchedEffect(controlsVisible, lastActivityMs, state.isPlaying, activeSheet, episodesDrawerOpen, scrubTargetMs, contextMenuOpen) {
        if (controlsVisible && state.isPlaying && activeSheet == ActiveSheet.NONE && !episodesDrawerOpen && scrubTargetMs == null && !contextMenuOpen) {
            delay(3_000L)
            if (System.currentTimeMillis() - lastActivityMs >= 2_900L) {
                controlsVisible = false
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focusRequester)
            .focusable()
            .onPointerEvent(PointerEventType.Move) { pingActivity() }
            .onPointerEvent(PointerEventType.Scroll) { ev ->
                val scrollY = ev.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                if (scrollY != 0f) {
                    val delta = if (scrollY < 0f) 5 else -5
                    controller.adjustVolume(delta)
                    showTransientBanner("Volume ${controller.uiState.value.volumePercent}%")
                    pingActivity()
                }
            }
            .onPreviewKeyEvent { keyEvent ->
                if (keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                pingActivity()
                when (keyEvent.key) {
                    Key.Spacebar, Key.K -> {
                        controller.togglePlayPause()
                        true
                    }
                    Key.DirectionLeft -> {
                        val step = when {
                            keyEvent.isShiftPressed -> -30_000L
                            keyEvent.isCtrlPressed -> -10_000L
                            else -> -5_000L
                        }
                        controller.seekBy(step)
                        showTransientBanner("${step / 1000} s")
                        true
                    }
                    Key.DirectionRight -> {
                        val step = when {
                            keyEvent.isShiftPressed -> 30_000L
                            keyEvent.isCtrlPressed -> 10_000L
                            else -> 5_000L
                        }
                        controller.seekBy(step)
                        showTransientBanner("+${step / 1000} s")
                        true
                    }
                    Key.DirectionUp -> {
                        controller.adjustVolume(5)
                        showTransientBanner("Volume ${controller.uiState.value.volumePercent}%")
                        true
                    }
                    Key.DirectionDown -> {
                        controller.adjustVolume(-5)
                        showTransientBanner("Volume ${controller.uiState.value.volumePercent}%")
                        true
                    }
                    Key.F -> {
                        onToggleFullscreen()
                        true
                    }
                    Key.M -> {
                        controller.toggleMute()
                        showTransientBanner(if (controller.uiState.value.isMuted) "Muted" else "Unmuted")
                        true
                    }
                    Key.S -> {
                        if (keyEvent.isShiftPressed) {
                            showTransientBanner(controller.cycleSubtitleTrack())
                        } else {
                            activeSheet = if (activeSheet == ActiveSheet.SUBTITLES) ActiveSheet.NONE else ActiveSheet.SUBTITLES
                        }
                        true
                    }
                    Key.A -> {
                        if (keyEvent.isShiftPressed) {
                            activeSheet = if (activeSheet == ActiveSheet.AUDIO) ActiveSheet.NONE else ActiveSheet.AUDIO
                        } else {
                            val next = controller.cycleAspectMode()
                            showTransientBanner("Aspect: ${next.label}")
                        }
                        true
                    }
                    Key.N -> {
                        if (state.hasNextItem) controller.playNextEpisode()
                        true
                    }
                    Key.P -> {
                        if (state.hasPreviousItem) controller.playPreviousEpisode()
                        true
                    }
                    Key.L -> {
                        controller.toggleLoop()
                        true
                    }
                    Key.R -> {
                        controller.rotateVideo()
                        true
                    }
                    Key.D -> {
                        controller.toggleNightModeAudio()
                        true
                    }
                    Key.Period -> {
                        controller.stepFrame(true)
                        true
                    }
                    Key.Comma -> {
                        controller.stepFrame(false)
                        true
                    }
                    Key.F12 -> {
                        controller.takeSnapshot()
                        true
                    }
                    Key.LeftBracket -> {
                        val next = (state.playbackSpeed - 0.25f).coerceAtLeast(0.25f)
                        controller.setPlaybackSpeed(next)
                        showTransientBanner(String.format(Locale.US, "Speed %.2g×", next))
                        true
                    }
                    Key.RightBracket -> {
                        val next = (state.playbackSpeed + 0.25f).coerceAtMost(3.0f)
                        controller.setPlaybackSpeed(next)
                        showTransientBanner(String.format(Locale.US, "Speed %.2g×", next))
                        true
                    }
                    Key.Backspace -> {
                        controller.setPlaybackSpeed(1.0f)
                        showTransientBanner("Speed 1×")
                        true
                    }
                    Key.Z -> {
                        controller.nudgeSubtitleOffset(-1)
                        showTransientBanner("Subtitle sync ${SubtitleOffsetHelper.formatOffset(controller.uiState.value.subtitleOffsetMs)}")
                        true
                    }
                    Key.X -> {
                        controller.nudgeSubtitleOffset(1)
                        showTransientBanner("Subtitle sync ${SubtitleOffsetHelper.formatOffset(controller.uiState.value.subtitleOffsetMs)}")
                        true
                    }
                    Key.E -> {
                        if (state.seriesEpisodes.isNotEmpty()) episodesDrawerOpen = !episodesDrawerOpen
                        true
                    }
                    Key.I -> {
                        onToggleMiniPlayer()
                        true
                    }
                    Key.Escape -> {
                        when {
                            episodesDrawerOpen -> episodesDrawerOpen = false
                            activeSheet != ActiveSheet.NONE -> activeSheet = ActiveSheet.NONE
                            isMiniPlayer -> onToggleMiniPlayer()
                            isFullscreen -> onToggleFullscreen()
                            else -> {
                                controller.onLeavePlayer()
                                onBack()
                            }
                        }
                        true
                    }
                    else -> false
                }
            }
    ) {
        // 1. Zero-Airspace GPU libmpv Video Surface
        val renderer = controller.videoRenderer
        val tick = frameTick
        Box(modifier = Modifier.fillMaxSize()) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .onPointerEvent(PointerEventType.Press) { ev ->
                        if (ev.buttons.isSecondaryPressed) {
                            pingActivity()
                            contextMenuOpen = true
                        }
                    }
                    .combinedClickable(
                        onClick = {
                            pingActivity()
                            if (contextMenuOpen) {
                                contextMenuOpen = false
                            } else if (episodesDrawerOpen) {
                                episodesDrawerOpen = false
                            } else {
                                controller.togglePlayPause()
                            }
                        },
                        onDoubleClick = {
                            if (isMiniPlayer) onToggleMiniPlayer() else onToggleFullscreen()
                        }
                    )
            ) {
                @Suppress("UNUSED_EXPRESSION")
                tick
                val pw = size.width.toInt().coerceAtLeast(1)
                val ph = size.height.toInt().coerceAtLeast(1)
                if (renderer != null) {
                    drawIntoCanvas { canvas ->
                        renderer.render(canvas.nativeCanvas, skikoHandles?.directContext, pw, ph)
                    }
                }
            }
            DropdownMenu(
                expanded = contextMenuOpen,
                onDismissRequest = { contextMenuOpen = false }
            ) {
                DropdownMenuItem(
                    text = { Text(if (state.isPlaying) "Pause (Space)" else "Play (Space)") },
                    leadingIcon = { Icon(if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null) },
                    onClick = { contextMenuOpen = false; controller.togglePlayPause() }
                )
                if (state.hasPreviousItem) {
                    DropdownMenuItem(
                        text = { Text("Previous (P)") },
                        leadingIcon = { Icon(Icons.Rounded.SkipPrevious, null) },
                        onClick = { contextMenuOpen = false; controller.playPreviousEpisode() }
                    )
                }
                if (state.hasNextItem) {
                    DropdownMenuItem(
                        text = { Text("Next (N)") },
                        leadingIcon = { Icon(Icons.Rounded.SkipNext, null) },
                        onClick = { contextMenuOpen = false; controller.playNextEpisode() }
                    )
                }
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text("Subtitles… (S)") },
                    leadingIcon = { Icon(Icons.Rounded.ClosedCaption, null) },
                    onClick = { contextMenuOpen = false; activeSheet = ActiveSheet.SUBTITLES }
                )
                DropdownMenuItem(
                    text = { Text("Audio track… (Shift+A)") },
                    leadingIcon = { Icon(Icons.Rounded.Audiotrack, null) },
                    onClick = { contextMenuOpen = false; activeSheet = ActiveSheet.AUDIO }
                )
                DropdownMenuItem(
                    text = { Text("Playback speed… ([ / ])") },
                    leadingIcon = { Icon(Icons.Rounded.Speed, null) },
                    onClick = { contextMenuOpen = false; activeSheet = ActiveSheet.SPEED }
                )
                DropdownMenuItem(
                    text = { Text("Aspect ratio: ${state.aspectMode.label} (A)") },
                    leadingIcon = { Icon(Icons.Rounded.AspectRatio, null) },
                    onClick = { contextMenuOpen = false; showTransientBanner("Aspect: ${controller.cycleAspectMode().label}") }
                )
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(if (state.isLooping) "Loop video: On (L)" else "Loop video: Off (L)") },
                    leadingIcon = { Icon(Icons.Rounded.Repeat, null) },
                    onClick = { contextMenuOpen = false; controller.toggleLoop() }
                )
                DropdownMenuItem(
                    text = { Text("Rotate 90° (${state.rotationDegrees}° · R)") },
                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.RotateRight, null) },
                    onClick = { contextMenuOpen = false; controller.rotateVideo() }
                )
                DropdownMenuItem(
                    text = { Text(if (state.nightModeAudio) "Night mode: On (D)" else "Night mode: Off (D)") },
                    leadingIcon = { Icon(Icons.Rounded.GraphicEq, null) },
                    onClick = { contextMenuOpen = false; controller.toggleNightModeAudio() }
                )
                DropdownMenuItem(
                    text = { Text("Take snapshot (F12)") },
                    leadingIcon = { Icon(Icons.Rounded.CameraAlt, null) },
                    onClick = { contextMenuOpen = false; controller.takeSnapshot() }
                )
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(if (isFullscreen) "Exit fullscreen (F)" else "Fullscreen (F)") },
                    leadingIcon = { Icon(if (isFullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen, null) },
                    onClick = { contextMenuOpen = false; onToggleFullscreen() }
                )
                DropdownMenuItem(
                    text = { Text("Audio & Playback options…") },
                    leadingIcon = { Icon(Icons.Rounded.Tune, null) },
                    onClick = { contextMenuOpen = false; activeSheet = ActiveSheet.MORE }
                )
            }
        }

        // 2. Buffering indicator
        if (state.isBuffering && state.playbackError == null) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.Center).size(44.dp)
            )
        }

        // 3. Transient feedback pill (Aspect, Speed, Volume, Sync)
        AnimatedVisibility(
            visible = transientBanner != null && !isMiniPlayer,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(220)),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 68.dp)
        ) {
            Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.76f)) {
                Text(
                    text = transientBanner.orEmpty(),
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp)
                )
            }
        }

        // 4. Scrub preview floating thumbnail
        scrubTargetMs?.let { targetMs ->
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color.Black.copy(alpha = 0.86f),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 136.dp)
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    state.scrubPreviewBitmap?.let { bmp ->
                        Image(
                            bitmap = bmp,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.width(210.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp))
                        )
                    }
                    Text(formatTimecode(targetMs), style = MaterialTheme.typography.titleMedium, color = Color.White)
                    val sign = if (scrubDeltaMs >= 0L) "+" else "−"
                    Text("$sign${formatTimecode(abs(scrubDeltaMs))}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
        }

        // 5. Mini-Player compact hover overlay
        if (isMiniPlayer) {
            AnimatedVisibility(
                visible = controlsVisible,
                enter = fadeIn(tween(150)),
                exit = fadeOut(tween(150)),
                modifier = Modifier.fillMaxSize()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.65f), 0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.75f)))
                ) {
                    Row(
                        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        IconButton(onClick = onToggleMiniPlayer) {
                            Icon(Icons.Rounded.OpenInFull, contentDescription = "Restore full window", tint = Color.White)
                        }
                        IconButton(onClick = {
                            onToggleMiniPlayer()
                            controller.onLeavePlayer()
                            onBack()
                        }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Close player", tint = Color.White)
                        }
                    }
                    Surface(
                        onClick = { controller.togglePlayPause() },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.align(Alignment.Center).size(52.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (state.isPlaying) "Pause" else "Play",
                                modifier = Modifier.size(30.dp)
                            )
                        }
                    }
                    Text(
                        text = state.titleHeader,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 12.dp, vertical = 10.dp)
                    )
                }
            }
        }

        // 6. Full Desktop HUD Controls Overlay
        AnimatedVisibility(
            visible = controlsVisible && !isMiniPlayer && state.playbackError == null,
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(180)),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Black.copy(alpha = 0.76f),
                            0.22f to Color.Transparent,
                            0.74f to Color.Transparent,
                            1.0f to Color.Black.copy(alpha = 0.88f)
                        )
                    )
            ) {
                // Top Bar
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = {
                        controller.onLeavePlayer()
                        onBack()
                    }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }
                    Text(
                        text = state.titleHeader,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                    )
                    if (state.seriesEpisodes.isNotEmpty()) {
                        IconButton(onClick = { episodesDrawerOpen = true }) {
                            Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = "Episodes (E)", tint = Color.White)
                        }
                    }
                    IconButton(onClick = onToggleMiniPlayer) {
                        Icon(Icons.Rounded.PictureInPictureAlt, contentDescription = "Mini Player (I)", tint = Color.White)
                    }
                    IconButton(onClick = onToggleFullscreen) {
                        Icon(
                            if (isFullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                            contentDescription = "Fullscreen (F)",
                            tint = Color.White
                        )
                    }
                    IconButton(onClick = { activeSheet = ActiveSheet.MORE }) {
                        Icon(Icons.Rounded.MoreVert, contentDescription = "More options", tint = Color.White)
                    }
                }

                // Center Transport Controls
                Row(
                    modifier = Modifier.align(Alignment.Center),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(36.dp)
                ) {
                    if (state.hasPreviousItem) {
                        IconButton(onClick = { controller.playPreviousEpisode() }, modifier = Modifier.size(54.dp)) {
                            Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous (P)", tint = Color.White, modifier = Modifier.size(36.dp))
                        }
                    }
                    Surface(
                        onClick = { controller.togglePlayPause() },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.94f),
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(72.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (state.isPlaying) "Pause (Space)" else "Play (Space)",
                                modifier = Modifier.size(40.dp)
                            )
                        }
                    }
                    if (state.hasNextItem) {
                        IconButton(onClick = { controller.playNextEpisode() }, modifier = Modifier.size(54.dp)) {
                            Icon(Icons.Rounded.SkipNext, contentDescription = "Next (N)", tint = Color.White, modifier = Modifier.size(36.dp))
                        }
                    }
                }

                // Bottom Seek Bar + Desktop Action Strip
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    var draggingSlider by remember { mutableStateOf(false) }
                    var sliderPositionMs by remember { mutableLongStateOf(0L) }
                    val displayedPos = if (draggingSlider) sliderPositionMs else state.positionMs
                    val duration = state.durationMs.coerceAtLeast(1L)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(formatTimecode(displayedPos), style = MaterialTheme.typography.labelMedium, color = Color.White)
                        var sliderWidthPx by remember { mutableIntStateOf(1) }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .onGloballyPositioned { sliderWidthPx = it.size.width.coerceAtLeast(1) }
                                .onPointerEvent(PointerEventType.Move) { ev ->
                                    if (!draggingSlider && duration > 1L) {
                                        val x = ev.changes.firstOrNull()?.position?.x ?: return@onPointerEvent
                                        val frac = (x / sliderWidthPx.toFloat()).coerceIn(0f, 1f)
                                        val hoverMs = (frac * duration).toLong()
                                        scrubTargetMs = hoverMs
                                        scrubDeltaMs = hoverMs - state.positionMs
                                        controller.requestScrubPreview(hoverMs)
                                    }
                                }
                                .onPointerEvent(PointerEventType.Exit) {
                                    if (!draggingSlider) {
                                        scrubTargetMs = null
                                        controller.clearScrubPreview()
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Slider(
                                value = displayedPos.toFloat().coerceIn(0f, duration.toFloat()),
                                onValueChange = { raw ->
                                    draggingSlider = true
                                    sliderPositionMs = raw.toLong()
                                    scrubTargetMs = sliderPositionMs
                                    scrubDeltaMs = sliderPositionMs - state.positionMs
                                    controller.requestScrubPreview(sliderPositionMs)
                                },
                                onValueChangeFinished = {
                                    draggingSlider = false
                                    scrubTargetMs = null
                                    controller.clearScrubPreview()
                                    controller.seekTo(sliderPositionMs)
                                },
                                valueRange = 0f..duration.toFloat(),
                                colors = SliderDefaults.colors(
                                    thumbColor = MaterialTheme.colorScheme.primary,
                                    activeTrackColor = MaterialTheme.colorScheme.primary,
                                    inactiveTrackColor = Color.White.copy(alpha = 0.25f)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (state.chapters.isNotEmpty() && duration > 1L) {
                                Canvas(modifier = Modifier.fillMaxWidth().height(6.dp).padding(horizontal = 10.dp)) {
                                    state.chapters.forEach { ch ->
                                        val frac = (ch.startMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
                                        drawCircle(Color.White.copy(alpha = 0.8f), radius = 3.5f, center = Offset(size.width * frac, size.height / 2f))
                                    }
                                }
                            }
                        }
                        Box(
                            modifier = Modifier
                                .heightIn(min = 36.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .combinedClickable(onClick = { controller.toggleRemainingTimeDisplay() })
                                .padding(horizontal = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (state.showRemainingTime) "−${formatTimecode((duration - displayedPos).coerceAtLeast(0L))}" else formatTimecode(state.durationMs),
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Left: Volume control
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            IconButton(onClick = { controller.toggleMute() }) {
                                Icon(
                                    if (state.isMuted || state.volumePercent == 0) Icons.AutoMirrored.Rounded.VolumeOff
                                    else Icons.AutoMirrored.Rounded.VolumeUp,
                                    contentDescription = "Mute (M)",
                                    tint = Color.White
                                )
                            }
                            Slider(
                                value = if (state.isMuted) 0f else state.volumePercent.toFloat(),
                                onValueChange = { controller.setVolumePercent(it.toInt()) },
                                valueRange = 0f..200f,
                                colors = SliderDefaults.colors(
                                    thumbColor = MaterialTheme.colorScheme.primary,
                                    activeTrackColor = MaterialTheme.colorScheme.primary,
                                    inactiveTrackColor = Color.White.copy(alpha = 0.25f)
                                ),
                                modifier = Modifier.width(120.dp)
                            )
                            Text("${if (state.isMuted) 0 else state.volumePercent}%", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.85f))
                        }

                        // Right: Action pills matching Android Kino
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            PlayerActionPill(
                                icon = Icons.Rounded.Speed,
                                label = if (state.playbackSpeed == 1f) "1×" else String.format(Locale.US, "%.2g×", state.playbackSpeed),
                                highlighted = state.playbackSpeed != 1f,
                                onClick = { activeSheet = ActiveSheet.SPEED }
                            )
                            PlayerActionPill(
                                icon = Icons.Rounded.Audiotrack,
                                label = "Audio",
                                highlighted = state.audioTracks.size > 1,
                                onClick = { activeSheet = ActiveSheet.AUDIO }
                            )
                            PlayerActionPill(
                                icon = Icons.Rounded.ClosedCaption,
                                label = "Subtitles",
                                highlighted = state.subtitlesEnabled && state.subtitleTracks.isNotEmpty(),
                                onClick = { activeSheet = ActiveSheet.SUBTITLES }
                            )
                            PlayerActionPill(
                                icon = Icons.Rounded.AspectRatio,
                                label = state.aspectMode.label,
                                highlighted = state.aspectMode != AspectMode.FIT,
                                onClick = {
                                    val next = controller.cycleAspectMode()
                                    showTransientBanner("Aspect: ${next.label}")
                                }
                            )
                        }
                    }
                }
            }
        }

        // 7. Netflix-style "Next episode in 5 s" Card
        if (!isMiniPlayer && state.nextEpisodeCountdownSec != null && state.nextEpisode != null) {
            val nextEp = state.nextEpisode!!
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Color(0xEE101218),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(28.dp)
                    .widthIn(max = 330.dp)
                    .fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        KinoMediaImage(
                            path = nextEp.thumbnailPath,
                            contentDescription = nextEp.seriesTitle,
                            modifier = Modifier.width(96.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp))
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Next episode in ${state.nextEpisodeCountdownSec} s", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            Text("S${nextEp.season ?: 1} · E${nextEp.episode ?: 1}", style = MaterialTheme.typography.titleMedium, color = Color.White)
                            nextEp.episodeTitle?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.72f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = { controller.cancelNextEpisodeCountdown() }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                            Text("Cancel")
                        }
                        Button(onClick = { controller.playNextEpisode() }, modifier = Modifier.weight(1.3f), shape = RoundedCornerShape(12.dp)) {
                            Text("Play now")
                        }
                    }
                }
            }
        }

        // 8. Friendly Playback Error Overlay
        if (state.playbackError != null) {
            Box(
                modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.90f)),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.padding(24.dp).widthIn(max = 440.dp).fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(40.dp))
                        Text("Unable to play video", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                        Text(state.playbackError.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedButton(
                                onClick = {
                                    controller.onLeavePlayer()
                                    onBack()
                                },
                                modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                                shape = RoundedCornerShape(14.dp)
                            ) { Text("Back") }
                            if (!state.isSoftwareDecoding && state.media != null) {
                                Button(
                                    onClick = { controller.retryWithSoftwareDecoding() },
                                    modifier = Modifier.weight(1.5f).heightIn(min = 46.dp),
                                    shape = RoundedCornerShape(14.dp)
                                ) { Text("Try software decoding") }
                            }
                        }
                    }
                }
            }
        }

        // 9. Right-Edge Episodes Drawer
        AnimatedVisibility(
            visible = episodesDrawerOpen && !isMiniPlayer,
            enter = slideInHorizontally { it },
            exit = slideOutHorizontally { it },
            modifier = Modifier.align(Alignment.CenterEnd)
        ) {
            EpisodesSideDrawer(
                seriesTitle = state.media?.seriesTitle.orEmpty(),
                episodes = state.seriesEpisodes,
                currentFingerprint = state.media?.fingerprint,
                onSelectEpisode = { fp -> controller.openByFingerprint(fp, startFromBeginning = false) },
                onDismiss = { episodesDrawerOpen = false }
            )
        }
    }

    when (activeSheet) {
        ActiveSheet.SUBTITLES -> SubtitlesModalSheet(
            tracks = state.subtitleTracks,
            subtitlesEnabled = state.subtitlesEnabled,
            offsetMs = state.subtitleOffsetMs,
            hasSeries = state.media?.seriesId != null,
            style = state.subtitleStyle,
            onSelectTrack = controller::selectSubtitleTrack,
            onRemoveFile = if (state.hasAddedSubtitle) controller::removeExternalSubtitle else null,
            onAddSubtitleFile = {
                val picked = onPickSubtitleFile()
                if (picked != null) controller.addExternalSubtitle(picked)
            },
            onNudgeOffset = controller::nudgeSubtitleOffset,
            onResetOffset = controller::resetSubtitleOffset,
            onApplyOffsetToSeries = controller::applySubtitleOffsetToSeries,
            onUpdateStyle = controller::updateSubtitleStyle,
            onDismiss = { activeSheet = ActiveSheet.NONE }
        )
        ActiveSheet.AUDIO -> AudioTracksSheet(
            tracks = state.audioTracks,
            onSelectTrack = controller::selectAudioTrack,
            onDismiss = { activeSheet = ActiveSheet.NONE }
        )
        ActiveSheet.SPEED -> SpeedSheet(
            currentSpeed = state.playbackSpeed,
            onSetSpeed = controller::setPlaybackSpeed,
            onDismiss = { activeSheet = ActiveSheet.NONE }
        )
        ActiveSheet.MORE -> MorePlayerOptionsSheet(
            audioDelayMs = state.audioDelayMs,
            volumeBoostPercent = state.volumeBoostPercent,
            isSoftwareDecoding = state.isSoftwareDecoding,
            isLooping = state.isLooping,
            rotationDegrees = state.rotationDegrees,
            nightModeAudio = state.nightModeAudio,
            techInfo = state.techInfo,
            onAdjustAudioDelay = controller::adjustAudioDelay,
            onResetAudioDelay = controller::resetAudioDelay,
            onSetVolumeBoost = controller::setVolumePercent,
            onToggleNightModeAudio = controller::toggleNightModeAudio,
            onToggleLoop = controller::toggleLoop,
            onRotateVideo = controller::rotateVideo,
            onTakeSnapshot = controller::takeSnapshot,
            onSwitchSoftwareDecoding = controller::retryWithSoftwareDecoding,
            onSwitchHardwareDecoding = controller::switchToHardwareDecoding,
            onDismiss = { activeSheet = ActiveSheet.NONE }
        )
        ActiveSheet.NONE -> Unit
    }
}

@Composable
private fun PlayerActionPill(
    icon: ImageVector,
    label: String,
    highlighted: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (highlighted) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.88f) else Color.White.copy(alpha = 0.08f)
    ) {
        Row(
            modifier = Modifier.heightIn(min = 40.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer else Color.White,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer else Color.White
            )
        }
    }
}
