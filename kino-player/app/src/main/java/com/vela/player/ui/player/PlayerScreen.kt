package com.vela.player.ui.player

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.heightIn
import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Typeface
import android.media.AudioManager
import android.net.Uri
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.ScreenLockRotation
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import com.vela.player.data.preferences.SubtitleStyleSettings
import com.vela.player.ui.components.VelaMediaImage
import io.github.peerless2012.ass.media.widget.AssSubtitleView
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class ActiveSheet { NONE, SUBTITLES, AUDIO, SPEED, MORE }
private enum class DragMode { NONE, BRIGHTNESS, VOLUME, SCRUB, RIGHT_EDGE }

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalFoundationApi::class)
@Composable
fun PlayerScreen(
    fingerprint: String?,
    externalUri: Uri?,
    startFromBeginning: Boolean,
    isInPipMode: Boolean,
    onEnterPip: () -> Unit,
    onBack: () -> Unit,
    viewModel: PlayerViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = context as? Activity
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val audioManager = remember(context) { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    var controlsVisible by remember { mutableStateOf(true) }
    var activeSheet by remember { mutableStateOf(ActiveSheet.NONE) }
    var episodesDrawerOpen by remember { mutableStateOf(false) }
    var lockHintVisible by remember { mutableStateOf(false) }

    // Gesture HUD state
    var doubleTapSide by remember { mutableIntStateOf(0) } // -1 left, +1 right, 0 hidden
    var doubleTapAccumSec by remember { mutableIntStateOf(0) }
    var doubleTapClearJob by remember { mutableStateOf<Job?>(null) }

    var brightnessHud by remember { mutableStateOf<Float?>(null) }
    var volumeHud by remember { mutableStateOf<Float?>(null) }
    var scrubTargetMs by remember { mutableStateOf<Long?>(null) }
    var scrubDeltaMs by remember { mutableLongStateOf(0L) }
    var isHolding2x by remember { mutableStateOf(false) }
    var transientBanner by remember { mutableStateOf<String?>(null) }
    var bannerJob by remember { mutableStateOf<Job?>(null) }

    fun showTransientBanner(text: String) {
        transientBanner = text
        bannerJob?.cancel()
        bannerJob = scope.launch {
            delay(1_400L)
            transientBanner = null
        }
    }

    // Load video on entry
    LaunchedEffect(fingerprint, externalUri, startFromBeginning) {
        viewModel.openEntry(fingerprint, externalUri, startFromBeginning)
    }

    // Show toast messages from ViewModel
    LaunchedEffect(state.toastMessage) {
        state.toastMessage?.let { msg ->
            showTransientBanner(msg)
            viewModel.clearToast()
        }
    }

    // Subtitle picker launcher
    val subtitlePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) viewModel.addExternalSubtitle(uri)
    }

    // Auto-hide controls after 3 seconds while playing
    LaunchedEffect(controlsVisible, state.isPlaying, activeSheet, episodesDrawerOpen, scrubTargetMs, isInPipMode) {
        if (isInPipMode) {
            controlsVisible = false
            return@LaunchedEffect
        }
        if (controlsVisible && state.isPlaying && activeSheet == ActiveSheet.NONE && !episodesDrawerOpen && scrubTargetMs == null) {
            delay(3_000L)
            controlsVisible = false
        }
    }

    // Keep screen on strictly while playing
    DisposableEffect(activity, state.isPlaying) {
        if (state.isPlaying) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else if (viewModel.isActiveOwner()) {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            if (viewModel.isActiveOwner()) {
                activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    // Landscape default + immersive system bars + orientation lock
    DisposableEffect(activity, state.isOrientationLocked) {
        val window = activity?.window
        if (window != null) {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        if (!state.isOrientationLocked) {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        }
        onDispose {}
    }

    // Restore portrait/system bars when leaving player completely (skip if replaced by another PlayerScreen)
    DisposableEffect(activity) {
        onDispose {
            if (viewModel.isActiveOwner()) {
                val window = activity?.window
                if (window != null) {
                    val controller = WindowCompat.getInsetsController(window, window.decorView)
                    controller.show(WindowInsetsCompat.Type.systemBars())
                }
                activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }

    // Save progress immediately on pause/stop/background
    DisposableEffect(lifecycleOwner, isInPipMode) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) viewModel.onActivityStarted()
            if (event == Lifecycle.Event.ON_STOP && activity?.isChangingConfigurations != true) {
                viewModel.onActivityBackgrounded(inPip = isInPipMode)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    BackHandler {
        when {
            episodesDrawerOpen -> episodesDrawerOpen = false
            activeSheet != ActiveSheet.NONE -> activeSheet = ActiveSheet.NONE
            state.isLocked -> {
                lockHintVisible = true
                showTransientBanner("Long-press unlock to exit lock")
            }
            else -> {
                viewModel.onLeavePlayer()
                onBack()
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // 1. Video Surface + Styled SubtitleView + Optional libass AssSubtitleView
        if (state.media != null) key(state.playerRevision) {
            val player = viewModel.playerManager.exoPlayer
            val assHandler = viewModel.playerManager.assHandler
            val useAss = viewModel.playerManager.isUsingAssOverlay
            val aspect = state.aspectMode
            val captions = state.subtitleStyle

            AndroidView(
                factory = { ctx ->
                    val container = FrameLayout(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    }
                    val playerView = PlayerView(ctx).apply {
                        useController = false
                        keepScreenOn = false
                        setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                        this.player = player
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    }
                    container.addView(playerView)
                    if (useAss && assHandler != null) {
                        val assView = AssSubtitleView(ctx, assHandler).apply {
                            layoutParams = FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                        }
                        container.addView(assView)
                    }
                    container.tag = playerView
                    container
                },
                update = { container ->
                    val playerView = container.tag as? PlayerView ?: return@AndroidView
                    if (playerView.player !== player) {
                        playerView.player = player
                    }
                    applyAspectMode(playerView, aspect)
                    applySubtitleStyleToView(playerView, captions)
                },
                onRelease = { container ->
                    (container.tag as? PlayerView)?.player = null
                },
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = state.zoomScale
                        scaleY = state.zoomScale
                    }
            )
        }

        // 2. Gesture Layer (disabled in PiP)
        if (!isInPipMode) {
            var lastTapTimeMs by remember { mutableLongStateOf(0L) }
            var lastTapX by remember { mutableFloatStateOf(0f) }
            var singleTapJob by remember { mutableStateOf<Job?>(null) }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(state.isLocked, state.gestures, state.seriesEpisodes.isNotEmpty()) {
                        awaitEachGesture {
                            val firstDown = awaitFirstDown(requireUnconsumed = false)
                            val downPos = firstDown.position
                            val downTime = System.currentTimeMillis()
                            val viewWidth = size.width.toFloat().coerceAtLeast(1f)
                            val viewHeight = size.height.toFloat().coerceAtLeast(1f)

                            if (state.isLocked) {
                                // Only track quick tap to reveal unlock pill
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    if (ev.changes.all { !it.pressed }) {
                                        lockHintVisible = !lockHintVisible
                                        break
                                    }
                                }
                                return@awaitEachGesture
                            }

                            var dragMode = DragMode.NONE
                            var moved = false
                            var pinchTriggered = false
                            var hold2xTriggered = false
                            var accumX = 0f
                            var accumY = 0f
                            val startPosMs = viewModel.uiState.value.positionMs
                            val startBrightness = (activity?.window?.attributes?.screenBrightness ?: 0.5f)
                                .let { if (it < 0f) 0.5f else it }
                            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                            var virtualVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol

                            val holdJob = if (state.gestures.holdFor2xSpeed) {
                                scope.launch {
                                    delay(420L)
                                    if (!moved && !pinchTriggered) {
                                        hold2xTriggered = true
                                        isHolding2x = true
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        viewModel.setTemporaryHoldSpeed(true)
                                    }
                                }
                            } else null

                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val pressedCount = event.changes.count { it.pressed }
                                    if (pressedCount == 0) break

                                    // Multi-touch Pinch-to-Zoom
                                    if (pressedCount >= 2 && state.gestures.pinchToZoom) {
                                        holdJob?.cancel()
                                        val zoomDelta = event.calculateZoom()
                                        if (abs(zoomDelta - 1f) > 0.005f) {
                                            pinchTriggered = true
                                            moved = true
                                            val nextScale = (viewModel.uiState.value.zoomScale * zoomDelta).coerceIn(0.75f, 3.0f)
                                            viewModel.setZoomScale(nextScale)
                                            showTransientBanner(String.format(Locale.US, "Zoom %.0f%%", nextScale * 100f))
                                        }
                                        event.changes.forEach { it.consume() }
                                        continue
                                    }

                                    if (pinchTriggered || hold2xTriggered) {
                                        event.changes.forEach { it.consume() }
                                        continue
                                    }

                                    val change = event.changes.first()
                                    val delta = change.positionChange()
                                    accumX += delta.x
                                    accumY += delta.y

                                    val slop = 26f
                                    if (dragMode == DragMode.NONE && (abs(accumX) > slop || abs(accumY) > slop)) {
                                        moved = true
                                        holdJob?.cancel()
                                        dragMode = when {
                                            // Swipe inward from right edge opens Episodes Drawer
                                            downPos.x > viewWidth * 0.88f && accumX < -slop && state.seriesEpisodes.isNotEmpty() -> {
                                                episodesDrawerOpen = true
                                                DragMode.RIGHT_EDGE
                                            }
                                            abs(accumX) > abs(accumY) && state.gestures.horizontalScrub -> DragMode.SCRUB
                                            downPos.x < viewWidth * 0.5f && state.gestures.brightnessSwipe -> DragMode.BRIGHTNESS
                                            downPos.x >= viewWidth * 0.5f && state.gestures.volumeSwipe -> DragMode.VOLUME
                                            else -> DragMode.NONE
                                        }
                                    }

                                    when (dragMode) {
                                        DragMode.BRIGHTNESS -> {
                                            val deltaFrac = -accumY / (viewHeight * 0.65f)
                                            val newB = (startBrightness + deltaFrac).coerceIn(0.01f, 1.0f)
                                            activity?.window?.let { w ->
                                                val lp = w.attributes
                                                lp.screenBrightness = newB
                                                w.attributes = lp
                                            }
                                            brightnessHud = newB
                                            change.consume()
                                        }

                                        DragMode.VOLUME -> {
                                            val deltaFrac = -delta.y / (viewHeight * 0.65f)
                                            virtualVol = (virtualVol + deltaFrac).coerceIn(0f, 1f)
                                            val targetVol = (virtualVol * maxVol).roundToInt().coerceIn(0, maxVol)
                                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
                                            volumeHud = virtualVol
                                            change.consume()
                                        }

                                        DragMode.SCRUB -> {
                                            val dur = viewModel.uiState.value.durationMs.coerceAtLeast(1L)
                                            val msPerPx = (minOf(dur, 120_000L).toFloat() / viewWidth).coerceAtLeast(45f)
                                            val deltaMs = (accumX * msPerPx).toLong()
                                            val target = (startPosMs + deltaMs).coerceIn(0L, dur)
                                            scrubTargetMs = target
                                            scrubDeltaMs = target - startPosMs
                                            viewModel.requestScrubPreview(target)
                                            change.consume()
                                        }

                                        else -> Unit
                                    }
                                }
                            } finally {
                                holdJob?.cancel()
                                if (hold2xTriggered) {
                                    isHolding2x = false
                                    viewModel.setTemporaryHoldSpeed(false)
                                }
                                if (dragMode == DragMode.SCRUB) {
                                    scrubTargetMs?.let { viewModel.seekTo(it) }
                                    scrubTargetMs = null
                                    viewModel.clearScrubPreview()
                                }
                                brightnessHud = null
                                volumeHud = null
                            }

                            // Handle single tap vs stacking double-tap seek
                            if (!moved && !pinchTriggered && !hold2xTriggered) {
                                val now = System.currentTimeMillis()
                                val isDoubleTap = state.gestures.doubleTapSeek &&
                                    (now - lastTapTimeMs) < 310L &&
                                    abs(downPos.x - lastTapX) < viewWidth * 0.35f

                                if (isDoubleTap && (downPos.x < viewWidth * 0.38f || downPos.x > viewWidth * 0.62f)) {
                                    singleTapJob?.cancel()
                                    val side = if (downPos.x < viewWidth * 0.5f) -1 else 1
                                    doubleTapAccumSec = if (doubleTapSide == side) doubleTapAccumSec + 10 else 10
                                    doubleTapSide = side
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.seekBy(side * 10_000L)
                                    doubleTapClearJob?.cancel()
                                    doubleTapClearJob = scope.launch {
                                        delay(750L)
                                        doubleTapSide = 0
                                        doubleTapAccumSec = 0
                                    }
                                    lastTapTimeMs = now
                                    lastTapX = downPos.x
                                } else {
                                    lastTapTimeMs = now
                                    lastTapX = downPos.x
                                    singleTapJob?.cancel()
                                    singleTapJob = scope.launch {
                                        if (state.gestures.doubleTapSeek) delay(230L)
                                        controlsVisible = !controlsVisible
                                    }
                                }
                            }
                        }
                    }
            )
        }

        // 3. Buffering Spinner
        if (state.isBuffering && state.playbackError == null && !isInPipMode) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(44.dp)
            )
        }

        // 4. Gesture Indicators (Double-tap stack, 2x Hold, Brightness, Volume, Scrub Preview)
        if (!isInPipMode) {
            // Double-tap seek ripple pill
            AnimatedVisibility(
                visible = doubleTapSide != 0,
                enter = fadeIn(tween(120)),
                exit = fadeOut(tween(220)),
                modifier = Modifier
                    .align(if (doubleTapSide < 0) Alignment.CenterStart else Alignment.CenterEnd)
                    .padding(horizontal = 48.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.68f)
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = if (doubleTapSide < 0) Icons.Rounded.FastRewind else Icons.Rounded.FastForward,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(30.dp)
                        )
                        Text(
                            text = "${if (doubleTapSide < 0) "−" else "+"}$doubleTapAccumSec s",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White
                        )
                    }
                }
            }

            // 2x Hold speed badge
            AnimatedVisibility(
                visible = isHolding2x,
                enter = fadeIn(tween(100)),
                exit = fadeOut(tween(160)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 28.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Rounded.FastForward, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("2× Speed", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }

            // Transient feedback banner (aspect mode, zoom %, skip intro, etc.)
            AnimatedVisibility(
                visible = transientBanner != null && !isHolding2x,
                enter = fadeIn(tween(120)),
                exit = fadeOut(tween(220)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 28.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.72f)
                ) {
                    Text(
                        text = transientBanner.orEmpty(),
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 7.dp)
                    )
                }
            }

            // Slim vertical Brightness / Volume bars
            brightnessHud?.let { level ->
                SlimVerticalIndicator(
                    icon = Icons.Rounded.Brightness6,
                    fraction = level,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 32.dp)
                )
            }
            volumeHud?.let { level ->
                SlimVerticalIndicator(
                    icon = Icons.AutoMirrored.Rounded.VolumeUp,
                    fraction = level,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 32.dp)
                )
            }

            // Horizontal scrub preview card (time + live thumbnail frame)
            scrubTargetMs?.let { targetMs ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.Black.copy(alpha = 0.82f),
                    modifier = Modifier.align(Alignment.Center)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        state.scrubPreviewBitmap?.let { bmp ->
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .width(176.dp)
                                    .aspectRatio(16f / 9f)
                                    .clip(RoundedCornerShape(10.dp))
                            )
                        }
                        Text(
                            text = formatTimecode(targetMs),
                            style = MaterialTheme.typography.titleLarge,
                            color = Color.White
                        )
                        val sign = if (scrubDeltaMs >= 0L) "+" else "−"
                        Text(
                            text = "$sign${formatTimecode(abs(scrubDeltaMs))}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }

        // 5. Locked-screen Unlock Pill (Long-press to unlock)
        if (!isInPipMode && state.isLocked) {
            AnimatedVisibility(
                visible = lockHintVisible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 32.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.75f),
                    modifier = Modifier
                        .clip(CircleShape)
                        .combinedClickable(
                            onClick = { showTransientBanner("Hold to unlock screen") },
                            onLongClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                viewModel.toggleTouchLock()
                                controlsVisible = true
                            }
                        )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.LockOpen, contentDescription = "Unlock", tint = MaterialTheme.colorScheme.primary)
                        Text("Hold to unlock", style = MaterialTheme.typography.labelLarge, color = Color.White)
                    }
                }
            }
        }

        // 6. Main HUD Controls Overlay (smooth fade)
        AnimatedVisibility(
            visible = controlsVisible && !state.isLocked && !isInPipMode && state.playbackError == null,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(180)),
            modifier = Modifier.fillMaxSize()
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Black.copy(alpha = 0.76f),
                            0.25f to Color.Black.copy(alpha = 0.18f),
                            0.72f to Color.Black.copy(alpha = 0.20f),
                            1.0f to Color.Black.copy(alpha = 0.84f)
                        )
                    )
                    .displayCutoutPadding()
            ) {
                // Top bar
                val availableWidthDp = maxWidth.value
                val narrow = availableWidthDp < 520f
                val iconsOnly = availableWidthDp / LocalDensity.current.fontScale.coerceAtLeast(1f) < 590f
                if (narrow) Text(
                    state.titleHeader, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.align(Alignment.TopStart).padding(start = 24.dp, end = 24.dp, top = 64.dp)
                )
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = {
                        viewModel.onLeavePlayer()
                        onBack()
                    }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = Color.White
                        )
                    }
                    if (narrow) Spacer(Modifier.weight(1f)) else Text(
                        text = state.titleHeader,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 8.dp)
                    )
                    IconButton(onClick = {
                        viewModel.toggleOrientationLock()
                        showTransientBanner(if (!state.isOrientationLocked) "Orientation locked" else "Auto rotate")
                    }) {
                        Icon(
                            imageVector = if (state.isOrientationLocked) Icons.Rounded.ScreenLockRotation else Icons.Rounded.ScreenRotation,
                            contentDescription = "Orientation lock",
                            tint = if (state.isOrientationLocked) MaterialTheme.colorScheme.primary else Color.White
                        )
                    }
                    if (state.seriesEpisodes.isNotEmpty()) {
                        IconButton(onClick = { episodesDrawerOpen = true }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                                contentDescription = "Episodes",
                                tint = Color.White
                            )
                        }
                    }
                    IconButton(onClick = onEnterPip) {
                        Icon(
                            imageVector = Icons.Rounded.PictureInPictureAlt,
                            contentDescription = "Picture in picture",
                            tint = Color.White
                        )
                    }
                    IconButton(onClick = { activeSheet = ActiveSheet.MORE }) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = "More options",
                            tint = Color.White
                        )
                    }
                }

                // Center transport controls (Prev / Large Play-Pause / Next)
                Row(
                    modifier = Modifier.align(Alignment.Center),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(36.dp)
                ) {
                    if (state.previousEpisode != null) {
                        IconButton(
                            onClick = { viewModel.playPreviousEpisode() },
                            modifier = Modifier.size(52.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SkipPrevious,
                                contentDescription = "Previous episode",
                                tint = Color.White,
                                modifier = Modifier.size(34.dp)
                            )
                        }
                    }

                    Surface(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.togglePlayPause()
                        },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.94f),
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(68.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (state.isPlaying) "Pause" else "Play",
                                modifier = Modifier.size(38.dp)
                            )
                        }
                    }

                    if (state.nextEpisode != null) {
                        IconButton(
                            onClick = { viewModel.playNextEpisode() },
                            modifier = Modifier.size(52.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SkipNext,
                                contentDescription = "Next episode",
                                tint = Color.White,
                                modifier = Modifier.size(34.dp)
                            )
                        }
                    }
                }

                // Bottom seek bar + clean controls strip
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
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
                        Text(
                            text = formatTimecode(displayedPos),
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White
                        )

                        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            Slider(
                                value = displayedPos.toFloat().coerceIn(0f, duration.toFloat()),
                                onValueChange = { raw ->
                                    draggingSlider = true
                                    sliderPositionMs = raw.toLong()
                                    scrubTargetMs = sliderPositionMs
                                    scrubDeltaMs = sliderPositionMs - state.positionMs
                                    viewModel.requestScrubPreview(sliderPositionMs)
                                },
                                onValueChangeFinished = {
                                    draggingSlider = false
                                    scrubTargetMs = null
                                    viewModel.clearScrubPreview()
                                    viewModel.seekTo(sliderPositionMs)
                                },
                                valueRange = 0f..duration.toFloat(),
                                colors = SliderDefaults.colors(
                                    thumbColor = MaterialTheme.colorScheme.primary,
                                    activeTrackColor = MaterialTheme.colorScheme.primary,
                                    inactiveTrackColor = Color.White.copy(alpha = 0.25f)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )

                            // Chapter ticks overlay along seek bar
                            if (state.chapters.isNotEmpty() && duration > 1L) {
                                Canvas(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .padding(horizontal = 10.dp)
                                ) {
                                    state.chapters.forEach { ch ->
                                        val frac = (ch.startMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
                                        val x = size.width * frac
                                        drawCircle(
                                            color = Color.White.copy(alpha = 0.78f),
                                            radius = 3.5f,
                                            center = Offset(x, size.height / 2f)
                                        )
                                    }
                                }
                            }
                        }

                        // Remaining / Total time tap toggle (48 dp min touch target)
                        Box(
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .combinedClickable(onClick = { viewModel.toggleRemainingTimeDisplay() })
                                .padding(horizontal = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (state.showRemainingTime) {
                                    "−${formatTimecode((duration - displayedPos).coerceAtLeast(0L))}"
                                } else {
                                    formatTimecode(state.durationMs)
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White
                            )
                        }
                    }

                    // Bottom action pills
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        PlayerActionPill(
                            icon = Icons.Rounded.Speed,
                            label = if (state.playbackSpeed == 1f) "1×" else String.format(Locale.US, "%.2g×", state.playbackSpeed),
                            highlighted = state.playbackSpeed != 1f,
                            iconsOnly = iconsOnly,
                            onClick = { activeSheet = ActiveSheet.SPEED }
                        )
                        PlayerActionPill(
                            icon = Icons.Rounded.Audiotrack,
                            label = "Audio",
                            highlighted = state.audioTracks.size > 1,
                            iconsOnly = iconsOnly,
                            onClick = { activeSheet = ActiveSheet.AUDIO }
                        )
                        PlayerActionPill(
                            icon = Icons.Rounded.ClosedCaption,
                            label = "Subtitles",
                            highlighted = state.subtitlesEnabled && state.subtitleTracks.isNotEmpty(),
                            iconsOnly = iconsOnly,
                            onClick = { activeSheet = ActiveSheet.SUBTITLES }
                        )
                        PlayerActionPill(
                            icon = Icons.Rounded.AspectRatio,
                            label = state.aspectMode.label,
                            highlighted = state.aspectMode != AspectMode.FIT,
                            iconsOnly = iconsOnly,
                            onClick = {
                                val next = viewModel.cycleAspectMode()
                                showTransientBanner("Aspect: ${next.label}")
                            }
                        )
                        PlayerActionPill(
                            icon = Icons.Rounded.Lock,
                            label = "Lock",
                            highlighted = false,
                            iconsOnly = iconsOnly,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                viewModel.toggleTouchLock()
                                lockHintVisible = true
                            }
                        )
                    }
                }
            }
        }

        // 8. Netflix-style "Next episode in 5 s" Card
        if (!isInPipMode && state.nextEpisodeCountdownSec != null && state.nextEpisode != null) {
            val nextEp = state.nextEpisode!!
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Color(0xEE101218),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .displayCutoutPadding()
                    .padding(24.dp)
                    .widthIn(max = 310.dp)
                    .fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        VelaMediaImage(
                            path = nextEp.thumbnailPath,
                            contentDescription = nextEp.seriesTitle,
                            modifier = Modifier
                                .width(92.dp)
                                .aspectRatio(16f / 9f)
                                .clip(RoundedCornerShape(10.dp))
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Next episode in ${state.nextEpisodeCountdownSec} s",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "S${nextEp.season ?: 1} · E${nextEp.episode ?: 1}",
                                style = MaterialTheme.typography.titleMedium,
                                color = Color.White
                            )
                            nextEp.episodeTitle?.let {
                                Text(
                                    text = it,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.White.copy(alpha = 0.72f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = { viewModel.cancelNextEpisodeCountdown() },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) { Text("Cancel") }
                        Button(
                            onClick = { viewModel.playNextEpisode() },
                            modifier = Modifier.weight(1.3f),
                            shape = RoundedCornerShape(12.dp)
                        ) { Text("Play now") }
                    }
                }
            }
        }

        // 9. Friendly Playback Error Overlay with "Try software decoding"
        if (state.playbackError != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.90f)),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .padding(24.dp)
                        .widthIn(max = 420.dp)
                        .fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(40.dp)
                        )
                        Text(
                            text = "Unable to play video",
                            style = MaterialTheme.typography.headlineSmall,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = state.playbackError.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        val stackErrorButtons = LocalDensity.current.fontScale >= 1.5f
                        if (!state.isSoftwareDecoding && state.media != null && stackErrorButtons) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Button(
                                    onClick = { viewModel.retryWithSoftwareDecoding() },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(14.dp)
                                ) { Text("Try software decoding", textAlign = TextAlign.Center) }
                                OutlinedButton(
                                    onClick = {
                                        viewModel.onLeavePlayer()
                                        onBack()
                                    },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(14.dp)
                                ) { Text("Back", textAlign = TextAlign.Center) }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        viewModel.onLeavePlayer()
                                        onBack()
                                    },
                                    modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(14.dp)
                                ) { Text("Back", textAlign = TextAlign.Center) }
                                if (!state.isSoftwareDecoding && state.media != null) {
                                    Button(
                                        onClick = { viewModel.retryWithSoftwareDecoding() },
                                        modifier = Modifier.weight(1.5f).fillMaxHeight().heightIn(min = 48.dp),
                                        shape = RoundedCornerShape(14.dp)
                                    ) { Text("Try software decoding", textAlign = TextAlign.Center) }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 10. Right-Edge Episodes Drawer
        AnimatedVisibility(
            visible = episodesDrawerOpen && !isInPipMode,
            enter = slideInHorizontally { it },
            exit = slideOutHorizontally { it },
            modifier = Modifier.align(Alignment.CenterEnd)
        ) {
            EpisodesSideDrawer(
                seriesTitle = state.media?.seriesTitle.orEmpty(),
                episodes = state.seriesEpisodes,
                currentFingerprint = state.media?.fingerprint,
                onSelectEpisode = { fp -> viewModel.loadByFingerprint(fp, startFromBeginning = false) },
                onDismiss = { episodesDrawerOpen = false }
            )
        }
    }

    // Modal sheets
    when (activeSheet) {
        ActiveSheet.SUBTITLES -> SubtitlesModalSheet(
            tracks = state.subtitleTracks,
            subtitlesEnabled = state.subtitlesEnabled,
            offsetMs = state.subtitleOffsetMs,
            hasSeries = state.media?.seriesId != null,
            style = state.subtitleStyle,
            onSelectTrack = viewModel::selectSubtitleTrack,
            onRemoveFile = if (state.hasAddedSubtitle) viewModel::removeExternalSubtitle else null,
            onAddSubtitleFile = {
                subtitlePicker.launch(arrayOf("*/*"))
            },
            onNudgeOffset = viewModel::nudgeSubtitleOffset,
            onResetOffset = viewModel::resetSubtitleOffset,
            onApplyOffsetToSeries = viewModel::applySubtitleOffsetToSeries,
            onUpdateStyle = viewModel::updateSubtitleStyle,
            onDismiss = { activeSheet = ActiveSheet.NONE }
        )

        ActiveSheet.AUDIO -> AudioTracksSheet(
            tracks = state.audioTracks,
            onSelectTrack = viewModel::selectAudioTrack,
            onDismiss = { activeSheet = ActiveSheet.NONE }
        )

        ActiveSheet.SPEED -> SpeedSheet(
            currentSpeed = state.playbackSpeed,
            onSetSpeed = viewModel::setPlaybackSpeed,
            onDismiss = { activeSheet = ActiveSheet.NONE }
        )

        ActiveSheet.MORE -> MorePlayerOptionsSheet(
            audioDelayMs = state.audioDelayMs,
            volumeBoostPercent = state.volumeBoostPercent,
            isSoftwareDecoding = state.isSoftwareDecoding,
            isLooping = state.isLooping,
            nightModeAudio = state.nightModeAudio,
            techInfo = state.techInfo,
            onAdjustAudioDelay = viewModel::adjustAudioDelay,
            onResetAudioDelay = viewModel::resetAudioDelay,
            onSetVolumeBoost = viewModel::setVolumeBoostPercent,
            onToggleNightModeAudio = viewModel::toggleNightModeAudio,
            onToggleLoop = viewModel::toggleLoop,
            onSwitchSoftwareDecoding = viewModel::retryWithSoftwareDecoding,
            onSwitchHardwareDecoding = viewModel::switchToHardwareDecoding,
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
    iconsOnly: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (highlighted) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.88f) else Color.White.copy(alpha = 0.08f)
    ) {
        Row(
            modifier = Modifier.widthIn(min = 48.dp).heightIn(min = 48.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = if (iconsOnly) label else null,
                tint = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer else Color.White,
                modifier = Modifier.size(24.dp)
            )
            if (!iconsOnly) Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer else Color.White
            )
        }
    }
}

@Composable
private fun SlimVerticalIndicator(
    icon: ImageVector,
    fraction: Float,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = CircleShape,
        color = Color.Black.copy(alpha = 0.72f),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
            Box(
                modifier = Modifier
                    .width(5.dp)
                    .height(110.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.25f)),
                contentAlignment = Alignment.BottomCenter
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight(fraction.coerceIn(0f, 1f))
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                )
            }
            Text(
                text = "${(fraction * 100).roundToInt()}%",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White
            )
        }
    }
}

@OptIn(UnstableApi::class)
private fun applyAspectMode(playerView: PlayerView, mode: AspectMode) {
    val contentFrame = playerView.findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame)
    val videoSize = playerView.player?.videoSize
    val naturalRatio = if (videoSize != null && videoSize.width > 0 && videoSize.height > 0) {
        (videoSize.width.toFloat() * videoSize.pixelWidthHeightRatio) / videoSize.height.toFloat()
    } else 0f
    when (mode) {
        AspectMode.FIT -> {
            if (naturalRatio > 0f) contentFrame?.setAspectRatio(naturalRatio)
            playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        AspectMode.FILL -> {
            if (naturalRatio > 0f) contentFrame?.setAspectRatio(naturalRatio)
            playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
        }
        AspectMode.ZOOM -> {
            if (naturalRatio > 0f) contentFrame?.setAspectRatio(naturalRatio)
            playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        }
        AspectMode.RATIO_16_9 -> {
            playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            contentFrame?.setAspectRatio(16f / 9f)
        }
        AspectMode.RATIO_4_3 -> {
            playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            contentFrame?.setAspectRatio(4f / 3f)
        }
    }
}

@OptIn(UnstableApi::class)
private fun applySubtitleStyleToView(playerView: PlayerView, style: SubtitleStyleSettings) {
    val subView = playerView.subtitleView ?: return
    val edgeType = when {
        style.outlineWidthDp > 0f -> CaptionStyleCompat.EDGE_TYPE_OUTLINE
        style.shadowEnabled -> CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
        else -> CaptionStyleCompat.EDGE_TYPE_NONE
    }
    val typeface = if (style.bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    subView.setApplyEmbeddedStyles(style.useOriginalAssStyling)
    subView.setApplyEmbeddedFontSizes(style.useOriginalAssStyling)
    subView.setStyle(
        CaptionStyleCompat(
            style.textColorArgb,
            style.backgroundColorArgb,
            android.graphics.Color.TRANSPARENT,
            edgeType,
            style.outlineColorArgb,
            typeface
        )
    )
    subView.setFixedTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, style.fontSizeSp)
    subView.setBottomPaddingFraction(style.bottomPaddingFraction)
}

fun formatTimecode(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L)
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}
