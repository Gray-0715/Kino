package com.vela.player.ui.settings

import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vela.player.BuildConfig
import com.vela.player.data.local.entity.WatchHistoryEntity
import com.vela.player.data.preferences.ThemeMode
import com.vela.player.ui.player.SubtitleStyleEditor
import com.vela.player.ui.player.formatTimecode
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    onPlayFromHistory: (fingerprint: String) -> Unit,
    bottomBarPadding: PaddingValues = PaddingValues(0.dp),
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val history by viewModel.watchHistory.collectAsStateWithLifecycle()
    val statusMsg by viewModel.statusMessage.collectAsStateWithLifecycle()
    val syncState by viewModel.syncState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var hasAllFiles by remember { mutableStateOf(Environment.isExternalStorageManager()) }
    var batteryUnrestricted by remember { mutableStateOf(com.vela.player.ui.downloads.isBatteryOptimizationIgnored(context)) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        hasAllFiles = Environment.isExternalStorageManager()
        batteryUnrestricted = com.vela.player.ui.downloads.isBatteryOptimizationIgnored(context)
    }
    val batteryExemptionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        batteryUnrestricted = com.vela.player.ui.downloads.isBatteryOptimizationIgnored(context)
    }
    val snackbarHostState = remember { SnackbarHostState() }

    var showSubtitleStyleSheet by remember { mutableStateOf(false) }
    var showGesturesSheet by remember { mutableStateOf(false) }
    var showHistorySheet by remember { mutableStateOf(false) }
    var showTmdbDialog by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }

    LaunchedEffect(statusMsg) {
        statusMsg?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatusMessage()
        }
    }

    val safFolderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) viewModel.addSafFolder(uri)
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri != null) viewModel.exportBackup(uri)
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) viewModel.importBackup(uri)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        SnackbarHost(hostState = snackbarHostState)

        val chipColors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primary,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
            selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize().widthIn(max = 880.dp),
            contentPadding = PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = 12.dp,
                bottom = bottomBarPadding.calculateBottomPadding() + 32.dp
            ),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            item(key = "title") {
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }

            // 1. Library Folders
            item(key = "folders") {
                SettingsGroupCard(title = "Library folders", icon = Icons.Rounded.Folder) {
                    if (!hasAllFiles) {
                        OutlinedButton(
                            onClick = {
                                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                                    data = Uri.parse("package:${context.packageName}")
                                }
                                runCatching { context.startActivity(intent) }.onFailure { safFolderPicker.launch(null) }
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) { Text("Grant All files access", textAlign = TextAlign.Center) }
                    }

                    settings.libraryFolders.forEach { folder ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = folder.removePrefix("/storage/emulated/0/"),
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { viewModel.removeLibraryFolder(folder) }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Remove folder")
                            }
                        }
                    }

                    settings.safFolderUris.forEach { uri ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = Uri.decode(uri).substringAfterLast(':').ifBlank { uri },
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { viewModel.removeSafFolder(uri) }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Remove folder")
                            }
                        }
                    }

                    val stackButtons = LocalDensity.current.fontScale >= 1.5f
                    if (stackButtons) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = { safFolderPicker.launch(null) },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text("Add folder", textAlign = TextAlign.Center)
                            }
                            Button(
                                onClick = viewModel::rescanNow,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text("Scan now", textAlign = TextAlign.Center)
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = { safFolderPicker.launch(null) },
                                modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text("Add folder", textAlign = TextAlign.Center)
                            }
                            Button(
                                onClick = viewModel::rescanNow,
                                modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text("Scan now", textAlign = TextAlign.Center)
                            }
                        }
                    }
                }
            }

            // 2. Resume & Playback
            item(key = "resume") {
                SettingsGroupCard(title = "Resume & playback", icon = Icons.Rounded.PlayCircle) {
                    Text("Rewind on resume", style = MaterialTheme.typography.titleSmall)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf(0, 3, 5, 10).forEach { sec ->
                            FilterChip(
                                selected = settings.resumeRewindSeconds == sec,
                                onClick = { viewModel.setResumeRewindSeconds(sec) },
                                label = { Text("${sec}s") },
                                colors = chipColors
                            )
                        }
                    }

                    Column {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Mark watched at", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            Text(
                                "${settings.watchedThresholdPercent}%",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Slider(
                            value = settings.watchedThresholdPercent.toFloat(),
                            onValueChange = { viewModel.setWatchedThreshold(it.roundToInt()) },
                            valueRange = 85f..98f
                        )
                    }

                    SettingsToggleRow(
                        title = "Auto-play next episode",
                        subtitle = "Show 5-second Up Next countdown when an episode ends",
                        checked = settings.autoPlayNext,
                        onCheckedChange = viewModel::setAutoPlayNext
                    )
                    SettingsToggleRow(
                        title = "Picture-in-Picture on Home",
                        subtitle = "Shrink video cleanly when leaving the app during playback",
                        checked = settings.autoEnterPipOnHome,
                        onCheckedChange = viewModel::setAutoEnterPipOnHome
                    )
                    SettingsToggleRow(
                        title = "Resume last video on launch",
                        subtitle = "Jump straight into playback when opening Kino",
                        checked = settings.autoOpenLastVideo,
                        onCheckedChange = viewModel::setAutoOpenLastVideo
                    )
                }
            }

            // 3. Subtitles & Audio Defaults
            item(key = "subtitles_audio") {
                SettingsGroupCard(title = "Subtitles & audio", icon = Icons.Rounded.Subtitles) {
                    Text("Preferred audio language", style = MaterialTheme.typography.titleSmall)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf("" to "Default", "en" to "English", "ja" to "Japanese", "ms" to "Malay").forEach { (code, label) ->
                            FilterChip(
                                selected = settings.preferredAudioLanguage == code,
                                onClick = { viewModel.setPreferredAudioLanguage(code) },
                                label = { Text(label) },
                                colors = chipColors
                            )
                        }
                    }

                    Text("Preferred subtitle language", style = MaterialTheme.typography.titleSmall)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf("en" to "English", "ms" to "Malay", "zh" to "Chinese", "off" to "Off").forEach { (code, label) ->
                            FilterChip(
                                selected = settings.preferredSubtitleLanguage == code,
                                onClick = { viewModel.setPreferredSubtitleLanguage(code) },
                                label = { Text(label) },
                                colors = chipColors
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = { showSubtitleStyleSheet = true },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Subtitle appearance & ASS styling")
                    }
                }
            }

            // 4. Gestures
            item(key = "gestures") {
                SettingsGroupCard(title = "Player gestures", icon = Icons.Rounded.TouchApp) {
                    val enabledCount = with(settings.gestures) {
                        listOf(doubleTapSeek, brightnessSwipe, volumeSwipe, horizontalScrub, holdFor2xSpeed, pinchToZoom).count { it }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { showGesturesSheet = true }
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Customize gestures", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "$enabledCount of 6 gestures enabled",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text("Edit", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            // 5. Theme
            item(key = "theme") {
                SettingsGroupCard(title = "Appearance", icon = Icons.Rounded.Palette) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf(
                            ThemeMode.OLED_DARK to "AMOLED Black",
                            ThemeMode.LIGHT to "Light",
                            ThemeMode.SYSTEM to "System"
                        ).forEach { (mode, label) ->
                            FilterChip(
                                selected = settings.themeMode == mode,
                                onClick = { viewModel.setThemeMode(mode) },
                                label = { Text(label) },
                                colors = chipColors
                            )
                        }
                    }
                    SettingsToggleRow(
                        title = "Material You dynamic color",
                        subtitle = "Match accent color to your Galaxy S25 wallpaper",
                        checked = settings.dynamicColor,
                        onCheckedChange = viewModel::setDynamicColor
                    )
                }
            }

            // 6. Backup, History & Optional TMDB
            item(key = "backup_extras") {
                val stackBackupButtons = LocalDensity.current.fontScale >= 1.5f
                SettingsGroupCard(title = "Backup, history & extras", icon = Icons.Rounded.Backup) {
                    if (stackBackupButtons) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = { exportLauncher.launch("kino-progress-backup.json") },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Icon(Icons.Rounded.Backup, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("Export")
                            }
                            OutlinedButton(
                                onClick = { importLauncher.launch(arrayOf("application/json", "*/*")) },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Icon(Icons.Rounded.Restore, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("Import")
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = { exportLauncher.launch("kino-progress-backup.json") },
                                modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Icon(Icons.Rounded.Backup, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("Export")
                            }
                            OutlinedButton(
                                onClick = { importLauncher.launch(arrayOf("application/json", "*/*")) },
                                modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Icon(Icons.Rounded.Restore, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("Import")
                            }
                        }
                    }

                    SettingsToggleRow(
                        title = "Auto-backup to Documents/Vela",
                        subtitle = "Periodically saves progress JSON locally",
                        checked = settings.autoBackupToDocuments,
                        onCheckedChange = viewModel::setAutoBackupToDocuments
                    )

                    HorizontalDivider()

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { showHistorySheet = true }
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f).padding(end = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Rounded.History, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Column {
                                Text("Watch history", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "${history.size} recent entries",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Text("View", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }

                    HorizontalDivider()

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { showTmdbDialog = true }
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f).padding(end = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Rounded.CloudDownload, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Column {
                                Text("TMDB posters & summaries", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    if (settings.tmdbEnabled) "Enabled (cached locally)" else "Off · Fully offline",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Text("Configure", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            // 6b. Cross-Device Sync (Optional — OFF by default)
            item(key = "cross_device_sync") {
                val sCfg = settings.sync
                var serverUrlText by remember(sCfg.serverUrl) { mutableStateOf(sCfg.serverUrl) }
                var deviceNameText by remember(sCfg.deviceName) { mutableStateOf(sCfg.deviceName) }
                var tokenText by remember(sCfg.authToken) { mutableStateOf(sCfg.authToken) }
                var showToken by remember { mutableStateOf(false) }

                SettingsGroupCard(title = "Cross-device sync", icon = Icons.Rounded.Sync) {
                    SettingsToggleRow(
                        title = "Enable cross-device sync",
                        subtitle = if (sCfg.enabled) "Syncs watch progress, watched state & series covers over HTTPS" else "Off · Fully offline",
                        checked = sCfg.enabled,
                        onCheckedChange = { checked ->
                            viewModel.updateSyncSettings { it.copy(enabled = checked) }
                        }
                    )

                    OutlinedTextField(
                        value = serverUrlText,
                        onValueChange = { v ->
                            serverUrlText = v
                            viewModel.updateSyncSettings { it.copy(serverUrl = v) }
                        },
                        label = { Text("Server URL (https://…)") },
                        placeholder = { Text("https://yourdomain.com/kino-sync") },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = deviceNameText,
                        onValueChange = { v ->
                            deviceNameText = v
                            viewModel.updateSyncSettings { it.copy(deviceName = v) }
                        },
                        label = { Text("Device name") },
                        placeholder = { Text("Galaxy S25 / Galaxy Tab") },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = tokenText,
                        onValueChange = { v ->
                            tokenText = v
                            viewModel.updateSyncSettings { it.copy(authToken = v) }
                        },
                        label = { Text("Secret device token") },
                        singleLine = true,
                        visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showToken = !showToken }) {
                                Icon(
                                    imageVector = if (showToken) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = if (showToken) "Hide token" else "Show token"
                                )
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    val effectiveLastSync = maxOf(syncState.lastSyncAtMs, sCfg.lastSyncAtMs)
                    val lastSyncLabel = if (effectiveLastSync > 0L) {
                        "Last sync: ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(effectiveLastSync))}"
                    } else {
                        "Last sync: Never"
                    }
                    val statusLine = syncState.statusMessage.ifBlank { sCfg.lastStatus }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = if (syncState.pendingCount > 0) "$lastSyncLabel · ${syncState.pendingCount} queued" else lastSyncLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (statusLine.isNotBlank()) {
                            Text(
                                text = statusLine,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (syncState.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    Button(
                        enabled = sCfg.enabled && !syncState.isSyncing,
                        onClick = { viewModel.syncNow() },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp)
                    ) {
                        Icon(Icons.Rounded.Sync, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (syncState.isSyncing) "Syncing…" else "Sync now")
                    }
                }
            }

            // 6c. Downloads (BitTorrent)
            item(key = "downloads_settings") {
                val tCfg = settings.torrent
                var saveFolderText by remember(tCfg.saveFolder) { mutableStateOf(tCfg.saveFolder) }
                var dlLimitText by remember(tCfg.downloadLimitKbps) { mutableStateOf(tCfg.downloadLimitKbps.toString()) }
                var ulLimitText by remember(tCfg.uploadLimitKbps) { mutableStateOf(tCfg.uploadLimitKbps.toString()) }
                var portText by remember(tCfg.listenPort) { mutableStateOf(tCfg.listenPort.toString()) }

                SettingsGroupCard(title = "Downloads (BitTorrent)", icon = Icons.Rounded.CloudDownload) {
                    OutlinedTextField(
                        value = saveFolderText,
                        onValueChange = {
                            saveFolderText = it
                            viewModel.updateTorrentSettings { cfg -> cfg.copy(saveFolder = it) }
                        },
                        label = { Text("Save folder (blank = library root)") },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    SettingsToggleRow(
                        title = "Auto-sort completed downloads",
                        subtitle = "Moves finished shows/movies into Series/ or Movies/ while seeding",
                        checked = tCfg.autoSortOnComplete,
                        onCheckedChange = { checked ->
                            viewModel.updateTorrentSettings { it.copy(autoSortOnComplete = checked) }
                        }
                    )

                    SettingsToggleRow(
                        title = "Wi-Fi only",
                        subtitle = "Automatically pauses downloads on mobile data",
                        checked = tCfg.wifiOnly,
                        onCheckedChange = { checked ->
                            viewModel.updateTorrentSettings { it.copy(wifiOnly = checked) }
                        }
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Unrestricted battery", style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (batteryUnrestricted) "Granted · Background downloads run at full speed"
                                else "Recommended so Android doesn't throttle active downloads",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (!batteryUnrestricted) {
                            OutlinedButton(
                                onClick = {
                                    com.vela.player.ui.downloads.launchBatteryExemptionRequest(context, batteryExemptionLauncher)
                                },
                                shape = RoundedCornerShape(10.dp)
                            ) { Text("Allow") }
                        } else {
                            Text("Enabled", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = dlLimitText,
                            onValueChange = { v ->
                                dlLimitText = v.filter { it.isDigit() }
                                val kb = dlLimitText.toIntOrNull() ?: 0
                                viewModel.updateTorrentSettings { it.copy(downloadLimitKbps = kb) }
                            },
                            label = { Text("DL KB/s (0=∞)") },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = ulLimitText,
                            onValueChange = { v ->
                                ulLimitText = v.filter { it.isDigit() }
                                val kb = ulLimitText.toIntOrNull() ?: 0
                                viewModel.updateTorrentSettings { it.copy(uploadLimitKbps = kb) }
                            },
                            label = { Text("UL KB/s (0=∞)") },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = portText,
                            onValueChange = { v ->
                                portText = v.filter { it.isDigit() }
                                val p = portText.toIntOrNull()
                                if (p != null && p in 1024..65535) {
                                    viewModel.updateTorrentSettings { it.copy(listenPort = p) }
                                }
                            },
                            label = { Text("Port") },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.width(92.dp)
                        )
                    }

                    Text("Max active downloads: ${tCfg.maxActiveDownloads}", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(1, 2, 3, 5).forEach { n ->
                            FilterChip(
                                selected = tCfg.maxActiveDownloads == n,
                                onClick = { viewModel.updateTorrentSettings { it.copy(maxActiveDownloads = n) } },
                                label = { Text("$n") },
                                colors = chipColors
                            )
                        }
                    }

                    Text("Stop seeding at ratio", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0f to "∞", 0.5f to "0.5", 1.0f to "1.0", 2.0f to "2.0").forEach { (r, label) ->
                            FilterChip(
                                selected = kotlin.math.abs(tCfg.stopSeedRatio - r) < 0.05f,
                                onClick = { viewModel.updateTorrentSettings { it.copy(stopSeedRatio = r) } },
                                label = { Text(label) },
                                colors = chipColors
                            )
                        }
                    }
                }
            }

            // 7. About
            item(key = "about") {
                SettingsGroupCard(title = "About", icon = Icons.Rounded.Info) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { showAboutDialog = true },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                "Kino · Version ${BuildConfig.VERSION_NAME} (build ${BuildConfig.GIT_SHA}, ${BuildConfig.BUILD_DATE})",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                "Offline local video player · Zero ads, zero tracking",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text("Licenses", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }

    // Subtitle style modal sheet
    if (showSubtitleStyleSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSubtitleStyleSheet = false },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ) {
            SubtitleStyleEditor(
                style = settings.subtitleStyle,
                onUpdateStyle = viewModel::updateSubtitleStyle,
                modifier = Modifier.padding(bottom = 28.dp)
            )
        }
    }

    // Gestures toggle sheet
    if (showGesturesSheet) {
        ModalBottomSheet(
            onDismissRequest = { showGesturesSheet = false },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Player gestures", style = MaterialTheme.typography.titleLarge)
                val g = settings.gestures
                SettingsToggleRow("Double-tap to seek ±10 s", "Stacks on repeated taps", g.doubleTapSeek) { v ->
                    viewModel.updateGestures { it.copy(doubleTapSeek = v) }
                }
                SettingsToggleRow("Left vertical swipe brightness", "Adjust screen brightness smoothly", g.brightnessSwipe) { v ->
                    viewModel.updateGestures { it.copy(brightnessSwipe = v) }
                }
                SettingsToggleRow("Right vertical swipe volume", "Adjust media volume smoothly", g.volumeSwipe) { v ->
                    viewModel.updateGestures { it.copy(volumeSwipe = v) }
                }
                SettingsToggleRow("Horizontal swipe scrub", "Drag anywhere to seek with preview", g.horizontalScrub) { v ->
                    viewModel.updateGestures { it.copy(horizontalScrub = v) }
                }
                SettingsToggleRow("Press and hold for 2× speed", "Returns to normal when released", g.holdFor2xSpeed) { v ->
                    viewModel.updateGestures { it.copy(holdFor2xSpeed = v) }
                }
                SettingsToggleRow("Pinch to zoom", "Two-finger zoom on video canvas", g.pinchToZoom) { v ->
                    viewModel.updateGestures { it.copy(pinchToZoom = v) }
                }
            }
        }
    }

    // Watch History sheet
    if (showHistorySheet) {
        ModalBottomSheet(
            onDismissRequest = { showHistorySheet = false },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ) {
            WatchHistorySheetContent(
                history = history,
                onClear = viewModel::clearWatchHistory,
                onPlay = { fp ->
                    showHistorySheet = false
                    onPlayFromHistory(fp)
                }
            )
        }
    }

    // Optional TMDB configuration dialog
    if (showTmdbDialog) {
        var enabled by remember(settings.tmdbEnabled) { mutableStateOf(settings.tmdbEnabled) }
        var key by remember(settings.tmdbApiKey) { mutableStateOf(settings.tmdbApiKey) }
        AlertDialog(
            onDismissRequest = { showTmdbDialog = false },
            title = { Text("TMDB metadata (optional)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "Off by default. Paste your own free TMDB v3 API key to download posters, backdrops, and summaries. Everything is cached on disk.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    SettingsToggleRow("Enable TMDB fetch", null, enabled) { enabled = it }
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it },
                        label = { Text("TMDB API key") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.setTmdbConfig(enabled, key)
                    showTmdbDialog = false
                    if (enabled && key.isNotBlank()) {
                        viewModel.fetchTmdbMetadataNow()
                    }
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showTmdbDialog = false }) { Text("Cancel") }
            }
        )
    }

    // About & Open-source licenses dialog
    if (showAboutDialog) {
        AlertDialog(
            onDismissRequest = { showAboutDialog = false },
            title = { Text("About Kino") },
            text = {
                Text(
                    "Kino is a personal offline local video player built with Jetpack Compose, AndroidX Media3, NextLib FFmpeg extensions (GPLv3), libass-android (ass-media), Room, Coil, and juniversalchardet.\n\nNo analytics, no ads, no tracking.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(onClick = { showAboutDialog = false }) { Text("Close") }
            }
        )
    }
}

@Composable
internal fun WatchHistorySheetContent(
    history: List<WatchHistoryEntity>,
    onClear: () -> Unit,
    onPlay: (fingerprint: String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 28.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Watch history",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f)
            )
            if (history.isNotEmpty()) {
                TextButton(
                    onClick = onClear,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("Clear") }
            }
        }
        if (history.isEmpty()) {
            Text(
                "Videos you play will appear here.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(24.dp)
            )
        } else {
            val chipColors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primary,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
            selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary
        )

        LazyColumn(modifier = Modifier.heightIn(max = 380.dp)) {
                items(items = history, key = { it.id }) { item ->
                    val dateStr = remember(item.watchedAtMs) {
                        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(item.watchedAtMs))
                    }
                    ListItem(
                        headlineContent = { Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = {
                            Text(
                                "${item.subtitle} · ${formatTimecode(item.positionMs)} · $dateStr",
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        modifier = Modifier
                            .heightIn(min = 56.dp)
                            .clickable { onPlay(item.fingerprint) }
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsGroupCard(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            content()
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
