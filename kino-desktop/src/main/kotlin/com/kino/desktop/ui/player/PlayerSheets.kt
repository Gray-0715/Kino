package com.kino.desktop.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.kino.desktop.data.preferences.SubtitleStyleSettings
import com.kino.desktop.domain.model.EpisodeUiModel
import com.kino.desktop.playback.SubtitleOffsetHelper
import com.kino.desktop.playback.TrackOption
import com.kino.desktop.playback.VideoTechInfo
import com.kino.desktop.ui.components.AnimatedProgressBar
import com.kino.desktop.ui.components.KinoMediaImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun DesktopOverlaySheet(
    onDismiss: () -> Unit,
    maxWidthDp: Int = 520,
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .widthIn(min = 380.dp, max = maxWidthDp.dp)
                .heightIn(max = 660.dp)
                .fillMaxWidth()
        ) {
            Column(content = content)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SubtitlesModalSheet(
    tracks: List<TrackOption>,
    subtitlesEnabled: Boolean,
    offsetMs: Long,
    hasSeries: Boolean,
    style: SubtitleStyleSettings,
    onSelectTrack: (TrackOption?) -> Unit,
    onAddSubtitleFile: () -> Unit,
    onRemoveFile: (() -> Unit)?,
    onNudgeOffset: (Int) -> Unit,
    onResetOffset: () -> Unit,
    onApplyOffsetToSeries: () -> Unit,
    onUpdateStyle: ((SubtitleStyleSettings) -> SubtitleStyleSettings) -> Unit,
    onDismiss: () -> Unit,
    initialTab: Int = 0
) {
    var selectedTab by remember(initialTab) { mutableIntStateOf(initialTab) }

    DesktopOverlaySheet(onDismiss = onDismiss, maxWidthDp = 540) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Subtitles", style = MaterialTheme.typography.titleLarge)
            IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, contentDescription = "Close") }
        }
        PrimaryTabRow(selectedTabIndex = selectedTab, containerColor = MaterialTheme.colorScheme.surface) {
            Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("Tracks") })
            Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("Sync") })
            Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("Style") })
        }

        when (selectedTab) {
            0 -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 8.dp)
                ) {
                    ListItem(
                        headlineContent = { Text("Off") },
                        leadingContent = { Icon(Icons.Rounded.SubtitlesOff, contentDescription = null) },
                        trailingContent = {
                            if (!subtitlesEnabled) {
                                Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary)
                            }
                        },
                        modifier = Modifier.clickable {
                            onSelectTrack(null)
                            onDismiss()
                        }
                    )
                    tracks.forEach { track ->
                        val active = subtitlesEnabled && track.isSelected
                        ListItem(
                            headlineContent = {
                                Text(
                                    text = track.label,
                                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                )
                            },
                            supportingContent = if (track.isExternal) ({ Text("External file") }) else null,
                            leadingContent = {
                                Icon(
                                    Icons.Rounded.Subtitles,
                                    contentDescription = null,
                                    tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            },
                            trailingContent = {
                                if (active) Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary)
                            },
                            modifier = Modifier.clickable {
                                onSelectTrack(track)
                                onDismiss()
                            }
                        )
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    ListItem(
                        headlineContent = { Text(if (onRemoveFile == null) "Add subtitle file…" else "Replace added file…") },
                        supportingContent = { Text("SRT, VTT, ASS, or SSA from your PC") },
                        leadingContent = { Icon(Icons.Rounded.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                        modifier = Modifier.clickable {
                            onDismiss()
                            onAddSubtitleFile()
                        }
                    )
                    if (onRemoveFile != null) {
                        ListItem(
                            headlineContent = { Text("Remove added subtitle") },
                            supportingContent = { Text("Keeps the file on disk") },
                            leadingContent = { Icon(Icons.Rounded.Close, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                            modifier = Modifier.clickable {
                                onRemoveFile()
                                onDismiss()
                            }
                        )
                    }
                }
            }

            1 -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text("Subtitle sync offset", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(SubtitleOffsetHelper.formatOffset(offsetMs), style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        HoldToRepeatPillButton(label = "−100 ms", onStep = { onNudgeOffset(-1) })
                        OutlinedButton(onClick = onResetOffset, modifier = Modifier.heightIn(min = 46.dp), shape = RoundedCornerShape(14.dp)) {
                            Text("Reset")
                        }
                        HoldToRepeatPillButton(label = "+100 ms", onStep = { onNudgeOffset(1) })
                    }
                    Text(
                        text = "Minus shows subtitles earlier, plus later. Hold to repeat (or press Z / X).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    if (hasSeries) {
                        Button(onClick = onApplyOffsetToSeries, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                            Text("Apply ${SubtitleOffsetHelper.formatOffset(offsetMs)} to all episodes")
                        }
                    }
                }
            }

            else -> {
                SubtitleStyleEditor(style = style, onUpdateStyle = onUpdateStyle)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SubtitleStyleEditor(
    style: SubtitleStyleSettings,
    onUpdateStyle: ((SubtitleStyleSettings) -> SubtitleStyleSettings) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(104.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Brush.linearGradient(listOf(Color(0xFF1F2B3D), Color(0xFF3E352B), Color(0xFF111319))))
                .padding(horizontal = 14.dp, vertical = (style.bottomPaddingFraction * 90f).dp.coerceIn(4.dp, 28.dp)),
            contentAlignment = Alignment.BottomCenter
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(style.backgroundColorArgb))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = "Winter is coming.",
                    style = TextStyle(
                        color = Color(style.textColorArgb),
                        fontSize = style.fontSizeSp.sp,
                        fontWeight = if (style.bold) FontWeight.Bold else FontWeight.Medium,
                        shadow = if (style.shadowEnabled || style.outlineWidthDp > 0f) {
                            Shadow(color = Color(style.outlineColorArgb), blurRadius = (style.outlineWidthDp * 3.5f).coerceAtLeast(2f))
                        } else null
                    ),
                    textAlign = TextAlign.Center
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Use original ASS styling", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Renders anime fonts, positions, and typesetting via libass",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(checked = style.useOriginalAssStyling, onCheckedChange = { checked -> onUpdateStyle { it.copy(useOriginalAssStyling = checked) } })
        }

        Column {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Text size", style = MaterialTheme.typography.titleSmall)
                Text("${style.fontSizeSp.roundToInt()} sp", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            Slider(value = style.fontSizeSp, onValueChange = { v -> onUpdateStyle { it.copy(fontSizeSp = v) } }, valueRange = 14f..36f)
        }

        Column {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Vertical position", style = MaterialTheme.typography.titleSmall)
                Text("${(style.bottomPaddingFraction * 100).roundToInt()}%", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            Slider(value = style.bottomPaddingFraction, onValueChange = { v -> onUpdateStyle { it.copy(bottomPaddingFraction = v) } }, valueRange = 0.03f..0.28f)
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Text color", style = MaterialTheme.typography.titleSmall)
            val colors = listOf(
                0xFFFFFFFF.toInt() to "White",
                0xFFFCE277.toInt() to "Warm Yellow",
                0xFF9EE8FF.toInt() to "Ice",
                0xFFA6F0B4.toInt() to "Mint"
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                colors.forEach { (argb, _) ->
                    val selected = style.textColorArgb == argb
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(Color(argb))
                            .border(
                                width = if (selected) 3.dp else 1.dp,
                                color = if (selected) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.3f),
                                shape = CircleShape
                            )
                            .clickable { onUpdateStyle { it.copy(textColorArgb = argb) } }
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Background box", style = MaterialTheme.typography.titleSmall)
            val presets = listOf(0x00000000 to "None", 0x66000000 to "Soft", 0xB3000000.toInt() to "Dark")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                presets.forEach { (argb, label) ->
                    FilterChip(
                        selected = style.backgroundColorArgb == argb,
                        onClick = { onUpdateStyle { it.copy(backgroundColorArgb = argb) } },
                        label = { Text(label) }
                    )
                }
            }
        }

        FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilterChip(selected = style.bold, onClick = { onUpdateStyle { it.copy(bold = !it.bold) } }, label = { Text("Bold") })
            FilterChip(
                selected = style.outlineWidthDp > 0f,
                onClick = { onUpdateStyle { it.copy(outlineWidthDp = if (it.outlineWidthDp > 0f) 0f else 2f) } },
                label = { Text("Outline") }
            )
            FilterChip(selected = style.shadowEnabled, onClick = { onUpdateStyle { it.copy(shadowEnabled = !it.shadowEnabled) } }, label = { Text("Shadow") })
        }
    }
}

@Composable
private fun HoldToRepeatPillButton(label: String, onStep: () -> Unit) {
    val scope = rememberCoroutineScope()
    val currentOnStep by rememberUpdatedState(onStep)
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier.heightIn(min = 46.dp).pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                currentOnStep()
                val repeatJob = scope.launch {
                    delay(360L)
                    while (true) {
                        currentOnStep()
                        delay(110L)
                    }
                }
                try { waitForUpOrCancellation() } finally { repeatJob.cancel() }
            }
        }
    ) {
        Box(modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
            Text(text = label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
fun AudioTracksSheet(
    tracks: List<TrackOption>,
    onSelectTrack: (TrackOption) -> Unit,
    onDismiss: () -> Unit
) {
    DesktopOverlaySheet(onDismiss = onDismiss, maxWidthDp = 460) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Audio track", style = MaterialTheme.typography.titleLarge)
            IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, contentDescription = "Close") }
        }
        Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 18.dp)) {
            if (tracks.isEmpty()) {
                Text(
                    "Single default audio track",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp)
                )
            } else {
                tracks.forEach { track ->
                    ListItem(
                        headlineContent = {
                            Text(track.label, color = if (track.isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                        },
                        leadingContent = {
                            Icon(
                                Icons.Rounded.Audiotrack,
                                contentDescription = null,
                                tint = if (track.isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        trailingContent = {
                            if (track.isSelected) Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary)
                        },
                        modifier = Modifier.clickable {
                            onSelectTrack(track)
                            onDismiss()
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SpeedSheet(
    currentSpeed: Float,
    onSetSpeed: (Float) -> Unit,
    onDismiss: () -> Unit
) {
    DesktopOverlaySheet(onDismiss = onDismiss, maxWidthDp = 460) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Playback speed", style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = { onSetSpeed(1.0f) }) { Text("Reset 1×") }
            }
            Text(String.format(Locale.US, "%.2f×", currentSpeed), style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)
            Slider(
                value = currentSpeed,
                onValueChange = { raw -> onSetSpeed((raw * 20f).roundToInt() / 20f) },
                valueRange = 0.25f..3.0f
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { preset ->
                    FilterChip(
                        selected = kotlin.math.abs(currentSpeed - preset) < 0.03f,
                        onClick = { onSetSpeed(preset) },
                        label = { Text("${if (preset % 1f == 0f) preset.toInt() else preset}×") }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MorePlayerOptionsSheet(
    audioDelayMs: Long,
    volumeBoostPercent: Int,
    isSoftwareDecoding: Boolean,
    isLooping: Boolean,
    rotationDegrees: Int,
    nightModeAudio: Boolean,
    techInfo: VideoTechInfo,
    onAdjustAudioDelay: (Long) -> Unit,
    onResetAudioDelay: () -> Unit,
    onSetVolumeBoost: (Int) -> Unit,
    onToggleNightModeAudio: () -> Unit,
    onToggleLoop: () -> Unit,
    onRotateVideo: () -> Unit,
    onTakeSnapshot: () -> Unit,
    onSwitchSoftwareDecoding: () -> Unit,
    onSwitchHardwareDecoding: () -> Unit,
    onDismiss: () -> Unit
) {
    var showVideoInfo by remember { mutableStateOf(false) }

    DesktopOverlaySheet(onDismiss = onDismiss, maxWidthDp = 480) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Audio & Playback", style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, contentDescription = "Close") }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Volume boost (soft-limited)", style = MaterialTheme.typography.titleSmall)
                    Text("$volumeBoostPercent%", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
                Slider(
                    value = volumeBoostPercent.toFloat(),
                    onValueChange = { onSetVolumeBoost(it.roundToInt()) },
                    valueRange = 100f..200f
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Night mode (Voice clarity)", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Balances quiet dialogue and loud action (D)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = nightModeAudio, onCheckedChange = { onToggleNightModeAudio() })
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Audio delay", style = MaterialTheme.typography.titleSmall)
                    Text(SubtitleOffsetHelper.formatOffset(audioDelayMs), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onAdjustAudioDelay(-50L) }, shape = RoundedCornerShape(12.dp)) { Text("−50 ms") }
                    OutlinedButton(onClick = onResetAudioDelay, shape = RoundedCornerShape(12.dp)) { Text("Reset") }
                    OutlinedButton(onClick = { onAdjustAudioDelay(50L) }, shape = RoundedCornerShape(12.dp)) { Text("+50 ms") }
                }
            }

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Loop current video", style = MaterialTheme.typography.titleSmall)
                    Text("Repeats until turned off (L)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = isLooping, onCheckedChange = { onToggleLoop() })
            }

            ListItem(
                headlineContent = { Text("Rotate video (${rotationDegrees}°)") },
                supportingContent = { Text("Fix sideways recordings (R)") },
                leadingContent = { Icon(Icons.AutoMirrored.Rounded.RotateRight, contentDescription = null) },
                modifier = Modifier.clickable { onRotateVideo() }
            )

            ListItem(
                headlineContent = { Text("Take snapshot (PNG)") },
                supportingContent = { Text("Saves current frame to Pictures\\Kino (F12)") },
                leadingContent = { Icon(Icons.Rounded.CameraAlt, contentDescription = null) },
                modifier = Modifier.clickable {
                    onTakeSnapshot()
                    onDismiss()
                }
            )

            if (!isSoftwareDecoding) {
                ListItem(
                    headlineContent = { Text("Try software decoding (FFmpeg)") },
                    supportingContent = { Text("Use if video stutters or shows color artifacts") },
                    leadingContent = { Icon(Icons.Rounded.Tune, contentDescription = null) },
                    modifier = Modifier.clickable {
                        onSwitchSoftwareDecoding()
                        onDismiss()
                    }
                )
            } else {
                ListItem(
                    headlineContent = { Text("Switch back to hardware decoding") },
                    supportingContent = { Text("Uses GPU acceleration for lower CPU & battery use") },
                    leadingContent = { Icon(Icons.Rounded.Memory, contentDescription = null) },
                    modifier = Modifier.clickable {
                        onSwitchHardwareDecoding()
                        onDismiss()
                    }
                )
            }

            ListItem(
                headlineContent = { Text("Video info") },
                supportingContent = { Text("${techInfo.resolution} · ${techInfo.videoCodec}".trim(' ', '·')) },
                leadingContent = { Icon(Icons.Rounded.Info, contentDescription = null) },
                modifier = Modifier.clickable { showVideoInfo = true }
            )
        }
    }

    if (showVideoInfo) {
        AlertDialog(
            onDismissRequest = { showVideoInfo = false },
            title = { Text("Video info") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    InfoLine("File", techInfo.fileName)
                    if (techInfo.resolution.isNotBlank()) InfoLine("Resolution", techInfo.resolution)
                    if (techInfo.videoCodec.isNotBlank()) InfoLine("Video", techInfo.videoCodec)
                    if (techInfo.frameRate.isNotBlank()) InfoLine("Frame rate", techInfo.frameRate)
                    if (techInfo.audioCodec.isNotBlank()) InfoLine("Audio", techInfo.audioCodec)
                    InfoLine("Decoder", techInfo.decoderMode)
                    InfoLine("Path", techInfo.filePath)
                }
            },
            confirmButton = { TextButton(onClick = { showVideoInfo = false }) { Text("Close") } }
        )
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun EpisodesSideDrawer(
    seriesTitle: String,
    episodes: List<EpisodeUiModel>,
    currentFingerprint: String?,
    onSelectEpisode: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxHeight().width(360.dp),
        color = Color(0xF20C0E13),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Episodes", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Text(seriesTitle, style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, contentDescription = "Close episodes", tint = Color.White) }
            }
            HorizontalDivider(color = Color.White.copy(alpha = 0.1f))
            LazyColumn(
                contentPadding = PaddingValues(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(episodes, key = { it.media.fingerprint }) { ep ->
                    val current = ep.media.fingerprint == currentFingerprint
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (current) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.04f))
                            .border(
                                1.dp,
                                if (current) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.08f),
                                RoundedCornerShape(12.dp)
                            )
                            .clickable {
                                onSelectEpisode(ep.media.fingerprint)
                                onDismiss()
                            }
                            .padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(modifier = Modifier.width(104.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp))) {
                            KinoMediaImage(path = ep.media.thumbnailPath, contentDescription = ep.displayTitle, modifier = Modifier.fillMaxSize())
                            if (ep.progressFraction > 0.01f && !ep.isWatched) {
                                AnimatedProgressBar(
                                    progress = ep.progressFraction,
                                    height = 3.dp,
                                    modifier = Modifier.align(Alignment.BottomCenter).padding(4.dp)
                                )
                            }
                            if (ep.isWatched) {
                                Icon(
                                    Icons.Rounded.CheckCircle,
                                    contentDescription = "Watched",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(16.dp)
                                )
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                ep.displayCode,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (current) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.7f)
                            )
                            Text(ep.displayTitle, style = MaterialTheme.typography.titleSmall, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (ep.remainingText.isNotEmpty()) {
                                Text(ep.remainingText, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.6f))
                            }
                        }
                    }
                }
            }
        }
    }
}

fun formatTimecode(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L)
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%02d:%02d", m, s)
}
