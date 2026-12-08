package com.vela.player.ui.player

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SubtitlesOff
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import com.vela.player.data.preferences.SubtitleStyleSettings
import com.vela.player.domain.model.EpisodeUiModel
import com.vela.player.playback.SubtitleOffsetHelper
import com.vela.player.ui.components.AnimatedProgressBar
import com.vela.player.ui.components.VelaMediaImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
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
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedTab by remember(initialTab) { mutableIntStateOf(initialTab) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp)
        ) {
            PrimaryTabRow(
                selectedTabIndex = selectedTab,
                containerColor = MaterialTheme.colorScheme.surface
            ) {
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
                                supportingContent = if (track.isExternal) {
                                    { Text("External file") }
                                } else null,
                                leadingContent = {
                                    Icon(
                                        Icons.Rounded.Subtitles,
                                        contentDescription = null,
                                        tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                },
                                trailingContent = {
                                    if (active) {
                                        Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary)
                                    }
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
                            supportingContent = { Text("SRT, VTT, ASS, or SSA from device storage") },
                            leadingContent = {
                                Icon(Icons.Rounded.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            },
                            modifier = Modifier.clickable {
                                onDismiss()
                                onAddSubtitleFile()
                            }
                        )
                        if (onRemoveFile != null) {
                            ListItem(
                                headlineContent = { Text("Remove added subtitle") },
                                supportingContent = { Text("Keeps the file on your device") },
                                leadingContent = {
                                    Icon(Icons.Rounded.Close, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                },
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
                            .padding(horizontal = 16.dp, vertical = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Text(
                            text = "Subtitle sync offset",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = SubtitleOffsetHelper.formatOffset(offsetMs),
                            style = MaterialTheme.typography.displaySmall,
                            color = MaterialTheme.colorScheme.primary
                        )

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            HoldToRepeatPillButton(
                                label = "−100 ms",
                                onStep = { onNudgeOffset(-1) }
                            )
                            OutlinedButton(
                                onClick = onResetOffset,
                                modifier = Modifier.heightIn(min = 48.dp),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Text("Reset")
                            }
                            HoldToRepeatPillButton(
                                label = "+100 ms",
                                onStep = { onNudgeOffset(1) }
                            )
                        }

                        Text(
                            text = "Minus shows subtitles earlier, plus later. Hold to repeat.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )

                        if (hasSeries) {
                            Button(
                                onClick = onApplyOffsetToSeries,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Apply ${SubtitleOffsetHelper.formatOffset(offsetMs)} to all episodes")
                            }
                        }
                    }
                }

                else -> {
                    SubtitleStyleEditor(
                        style = style,
                        onUpdateStyle = onUpdateStyle
                    )
                }
            }
        }
    }
}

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
        // Live preview box against a simulated cinema scene
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(104.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF1F2B3D), Color(0xFF3E352B), Color(0xFF111319))
                    )
                )
                .padding(horizontal = 14.dp, vertical = (style.bottomPaddingFraction * 90f).dp.coerceIn(4.dp, 28.dp)),
            contentAlignment = Alignment.BottomCenter
        ) {
            val bgColor = Color(style.backgroundColorArgb)
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(bgColor)
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = "Winter is coming.",
                    style = TextStyle(
                        color = Color(style.textColorArgb),
                        fontSize = style.fontSizeSp.sp,
                        fontWeight = if (style.bold) FontWeight.Bold else FontWeight.Medium,
                        shadow = if (style.shadowEnabled || style.outlineWidthDp > 0f) {
                            Shadow(
                                color = Color(style.outlineColorArgb),
                                blurRadius = (style.outlineWidthDp * 3.5f).coerceAtLeast(2f)
                            )
                        } else null
                    ),
                    textAlign = TextAlign.Center
                )
            }
        }

        // Use original ASS styling toggle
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
            Switch(
                checked = style.useOriginalAssStyling,
                onCheckedChange = { checked -> onUpdateStyle { it.copy(useOriginalAssStyling = checked) } }
            )
        }

        // Font size
        Column {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Text size", style = MaterialTheme.typography.titleSmall)
                Text("${style.fontSizeSp.roundToInt()} sp", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            Slider(
                value = style.fontSizeSp,
                onValueChange = { v -> onUpdateStyle { it.copy(fontSizeSp = v) } },
                valueRange = 14f..36f
            )
        }

        // Vertical position
        Column {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Vertical position", style = MaterialTheme.typography.titleSmall)
                Text("${(style.bottomPaddingFraction * 100).roundToInt()}%", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            Slider(
                value = style.bottomPaddingFraction,
                onValueChange = { v -> onUpdateStyle { it.copy(bottomPaddingFraction = v) } },
                valueRange = 0.03f..0.28f
            )
        }

        // Text color swatches
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Text color", style = MaterialTheme.typography.titleSmall)
            val colors = listOf(
                0xFFFFFFFF.toInt() to "White",
                0xFFFCE277.toInt() to "Warm Yellow",
                0xFF9EE8FF.toInt() to "Ice",
                0xFFA6F0B4.toInt() to "Mint"
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                colors.forEach { (argb, label) ->
                    val selected = style.textColorArgb == argb
                    Box(
                        modifier = Modifier
                            .size(48.dp)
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

        // Background box presets
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Background box", style = MaterialTheme.typography.titleSmall)
            val presets = listOf(
                0x00000000 to "None",
                0x66000000 to "Soft",
                0xB3000000.toInt() to "Dark"
            )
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

        // Bold & Shadow toggles
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FilterChip(
                selected = style.bold,
                onClick = { onUpdateStyle { it.copy(bold = !it.bold) } },
                label = { Text("Bold") }
            )
            FilterChip(
                selected = style.outlineWidthDp > 0f,
                onClick = { onUpdateStyle { it.copy(outlineWidthDp = if (it.outlineWidthDp > 0f) 0f else 2f) } },
                label = { Text("Outline") }
            )
            FilterChip(
                selected = style.shadowEnabled,
                onClick = { onUpdateStyle { it.copy(shadowEnabled = !it.shadowEnabled) } },
                label = { Text("Shadow") }
            )
        }
    }
}

@Composable
private fun HoldToRepeatPillButton(
    label: String,
    onStep: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val currentOnStep by rememberUpdatedState(onStep)
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier.heightIn(min = 48.dp).semantics { onClick { currentOnStep(); true } }.pointerInput(Unit) {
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
        Box(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioTracksSheet(
    tracks: List<TrackOption>,
    onSelectTrack: (TrackOption) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 28.dp)
        ) {
            Text(
                text = "Audio track",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp)
            )
            if (tracks.isEmpty()) {
                Text(
                    text = "Single default audio track",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp)
                )
            } else {
                tracks.forEach { track ->
                    ListItem(
                        headlineContent = {
                            Text(
                                text = track.label,
                                color = if (track.isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                            )
                        },
                        leadingContent = {
                            Icon(
                                Icons.Rounded.Audiotrack,
                                contentDescription = null,
                                tint = if (track.isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        trailingContent = {
                            if (track.isSelected) {
                                Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary)
                            }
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeedSheet(
    currentSpeed: Float,
    onSetSpeed: (Float) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 30.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Playback speed", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = { onSetSpeed(1.0f) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Reset 1×")
                }
            }
            Text(
                text = String.format(Locale.US, "%.2f×", currentSpeed),
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.primary
            )
            Slider(
                value = currentSpeed,
                onValueChange = { raw ->
                    val snapped = (raw * 20f).roundToInt() / 20f
                    onSetSpeed(snapped)
                },
                valueRange = 0.25f..3.0f
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MorePlayerOptionsSheet(
    audioDelayMs: Long,
    volumeBoostPercent: Int,
    isSoftwareDecoding: Boolean,
    isLooping: Boolean = false,
    nightModeAudio: Boolean = false,
    techInfo: VideoTechInfo,
    onAdjustAudioDelay: (Long) -> Unit,
    onResetAudioDelay: () -> Unit = {},
    onSetVolumeBoost: (Int) -> Unit,
    onToggleNightModeAudio: () -> Unit = {},
    onToggleLoop: () -> Unit = {},
    onSwitchSoftwareDecoding: () -> Unit,
    onSwitchHardwareDecoding: () -> Unit = {},
    onDismiss: () -> Unit
) {
    var showVideoInfo by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 30.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("Audio & Playback", style = MaterialTheme.typography.titleLarge)

            // Volume boost (100% - 200% with soft limiter)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Volume boost (soft-limited)", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).padding(end = 8.dp))
                    Text(
                        "$volumeBoostPercent%",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = volumeBoostPercent.toFloat(),
                    onValueChange = { onSetVolumeBoost(it.roundToInt()) },
                    valueRange = 100f..200f
                )
            }

            // Night mode (Voice clarity)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Night mode (Voice clarity)", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Balances quiet dialogue and loud action",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = nightModeAudio,
                    onCheckedChange = { onToggleNightModeAudio() }
                )
            }

            // Audio delay
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Audio delay", style = MaterialTheme.typography.titleSmall)
                    Text(
                        SubtitleOffsetHelper.formatOffset(audioDelayMs),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onAdjustAudioDelay(-50L) },
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("−50 ms")
                    }
                    OutlinedButton(
                        onClick = onResetAudioDelay,
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Reset")
                    }
                    OutlinedButton(
                        onClick = { onAdjustAudioDelay(50L) },
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("+50 ms")
                    }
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
                    Text(
                        "Repeats until turned off",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = isLooping,
                    onCheckedChange = { onToggleLoop() }
                )
            }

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
                    supportingContent = { Text("Uses hardware MediaCodec for lower battery use") },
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
            confirmButton = {
                TextButton(onClick = { showVideoInfo = false }) { Text("Close") }
            }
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
        modifier = modifier
            .fillMaxHeight()
            .width(340.dp),
        color = Color(0xF20C0E13),
        shape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Episodes", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Text(
                        text = seriesTitle,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close episodes", tint = Color.White)
                }
            }
            HorizontalDivider(color = Color.White.copy(alpha = 0.1f))
            LazyColumn(
                contentPadding = PaddingValues(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(items = episodes, key = { it.media.fingerprint }) { ep ->
                    val isCurrent = ep.media.fingerprint == currentFingerprint
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (isCurrent) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                                else Color.White.copy(alpha = 0.05f)
                            )
                            .border(
                                width = 1.dp,
                                color = if (isCurrent) MaterialTheme.colorScheme.primary else Color.Transparent,
                                shape = RoundedCornerShape(12.dp)
                            )
                            .clickable {
                                onSelectEpisode(ep.media.fingerprint)
                                onDismiss()
                            }
                            .padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(92.dp)
                                .aspectRatio(16f / 9f)
                                .clip(RoundedCornerShape(8.dp))
                        ) {
                            VelaMediaImage(
                                path = ep.media.thumbnailPath,
                                contentDescription = ep.displayTitle,
                                modifier = Modifier.fillMaxSize()
                            )
                            if (ep.isWatched) {
                                Icon(
                                    Icons.Rounded.CheckCircle,
                                    contentDescription = "Watched",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(4.dp)
                                        .size(16.dp)
                                )
                            } else if (ep.progressFraction > 0.01f) {
                                AnimatedProgressBar(
                                    progress = ep.progressFraction,
                                    height = 2.5.dp,
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(horizontal = 4.dp, vertical = 4.dp)
                                )
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = ep.displayCode,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isCurrent) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.68f)
                            )
                            Text(
                                text = ep.displayTitle,
                                style = MaterialTheme.typography.titleSmall,
                                color = Color.White,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}
