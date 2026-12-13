package com.kino.desktop.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kino.desktop.data.local.AppPaths
import com.kino.desktop.data.local.WatchHistoryEntity
import com.kino.desktop.data.preferences.AccentPreset
import com.kino.desktop.data.preferences.ThemeMode
import com.kino.desktop.data.preferences.UserPreferencesRepository
import com.kino.desktop.data.repository.LibraryRepository
import com.kino.desktop.data.scanner.BackupManager
import com.kino.desktop.data.sync.DesktopSyncManager
import com.kino.desktop.data.tmdb.TmdbMetadataFetcher
import com.kino.desktop.platform.WindowsIntegration
import com.kino.desktop.ui.player.DesktopOverlaySheet
import com.kino.desktop.ui.player.SubtitleStyleEditor
import com.kino.desktop.ui.player.formatTimecode
import kotlinx.coroutines.launch
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    preferencesRepository: UserPreferencesRepository,
    repository: LibraryRepository,
    backupManager: BackupManager,
    tmdbFetcher: TmdbMetadataFetcher,
    syncManager: DesktopSyncManager,
    onRescanNow: () -> Unit,
    onPlayFromHistory: (fingerprint: String) -> Unit,
    onPickFolder: () -> File?,
    onPickExportFile: () -> File?,
    onPickImportFile: () -> File?
) {
    val settings by preferencesRepository.settingsFlow.collectAsState()
    val syncState by syncManager.uiState.collectAsState()
    val history by remember { repository.observeWatchHistory() }.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var showSubtitleStyleSheet by remember { mutableStateOf(false) }
    var showShortcutsSheet by remember { mutableStateOf(false) }
    var showHistorySheet by remember { mutableStateOf(false) }
    var showTmdbDialog by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }
    var openWithRegistered by remember { mutableStateOf(WindowsIntegration.isOpenWithRegistered()) }

    fun notify(msg: String) {
        scope.launch { snackbarHostState.showSnackbar(msg) }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val chipColors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primary,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
            selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = ((maxWidth - 880.dp) / 2f).coerceAtLeast(28.dp), vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            item(key = "title") {
                Text("Settings", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onBackground)
            }

            // 1. Library Folders
            item(key = "folders") {
                SettingsGroupCard(title = "Library folders", icon = Icons.Rounded.Folder) {
                    settings.libraryFolders.forEach { folder ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(folder, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            IconButton(onClick = { scope.launch { preferencesRepository.removeLibraryFolder(folder) } }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Remove folder")
                            }
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(
                            onClick = {
                                val dir = onPickFolder()
                                if (dir != null && dir.isDirectory) {
                                    scope.launch {
                                        preferencesRepository.addLibraryFolder(dir.absolutePath)
                                        onRescanNow()
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) { Text("Add folder") }
                        Button(
                            onClick = onRescanNow,
                            modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) { Text("Scan now") }
                    }
                }
            }

            // 2. Resume & Playback
            item(key = "resume") {
                SettingsGroupCard(title = "Resume & playback", icon = Icons.Rounded.PlayCircle) {
                    Text("Rewind on resume", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0, 3, 5, 10).forEach { sec ->
                            FilterChip(
                                selected = settings.resumeRewindSeconds == sec,
                                onClick = { scope.launch { preferencesRepository.setResumeRewindSeconds(sec) } },
                                label = { Text("${sec}s") },
                                colors = chipColors
                            )
                        }
                    }
                    Column {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Mark watched at", style = MaterialTheme.typography.titleSmall)
                            Text("${settings.watchedThresholdPercent}%", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        }
                        Slider(
                            value = settings.watchedThresholdPercent.toFloat(),
                            onValueChange = { v -> scope.launch { preferencesRepository.setWatchedThresholdPercent(v.roundToInt()) } },
                            valueRange = 85f..98f
                        )
                    }
                    SettingsToggleRow(
                        title = "Auto-play next episode",
                        subtitle = "Show 5-second Up Next countdown when an episode ends",
                        checked = settings.autoPlayNext,
                        onCheckedChange = { scope.launch { preferencesRepository.setAutoPlayNext(it) } }
                    )
                    SettingsToggleRow(
                        title = "Resume last video on launch",
                        subtitle = "Jump straight into playback when opening Kino",
                        checked = settings.autoOpenLastVideo,
                        onCheckedChange = { scope.launch { preferencesRepository.setAutoOpenLastVideo(it) } }
                    )
                }
            }

            // 3. Subtitles & Audio
            item(key = "subtitles_audio") {
                SettingsGroupCard(title = "Subtitles & audio", icon = Icons.Rounded.Subtitles) {
                    Text("Preferred audio language", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("" to "Default", "en" to "English", "ja" to "Japanese", "ms" to "Malay").forEach { (code, label) ->
                            FilterChip(
                                selected = settings.preferredAudioLanguage == code,
                                onClick = { scope.launch { preferencesRepository.setPreferredAudioLanguage(code) } },
                                label = { Text(label) },
                                colors = chipColors
                            )
                        }
                    }
                    Text("Preferred subtitle language", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("en" to "English", "ms" to "Malay", "zh" to "Chinese", "off" to "Off").forEach { (code, label) ->
                            FilterChip(
                                selected = settings.preferredSubtitleLanguage == code,
                                onClick = { scope.launch { preferencesRepository.setPreferredSubtitleLanguage(code) } },
                                label = { Text(label) },
                                colors = chipColors
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = { showSubtitleStyleSheet = true },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) { Text("Subtitle appearance & ASS styling") }
                }
            }

            // 4. Controls & Keyboard Shortcuts
            item(key = "controls") {
                SettingsGroupCard(title = "Keyboard & mouse controls", icon = Icons.Rounded.Keyboard) {
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp).clickable { showShortcutsSheet = true },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Keyboard & mouse shortcuts", style = MaterialTheme.typography.titleMedium)
                            Text("Space, Arrows, F, M, S, A, N/P, [ ], Z/X, wheel, double-click, drag-and-drop", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text("View", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            // 5. Appearance (Theme + Accent Presets + Windows Dynamic Accent)
            item(key = "theme") {
                SettingsGroupCard(title = "Appearance", icon = Icons.Rounded.Palette) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            ThemeMode.OLED_DARK to "AMOLED Black",
                            ThemeMode.LIGHT to "Light",
                            ThemeMode.SYSTEM to "System"
                        ).forEach { (mode, label) ->
                            FilterChip(
                                selected = settings.themeMode == mode,
                                onClick = { scope.launch { preferencesRepository.setThemeMode(mode) } },
                                label = { Text(label) },
                                colors = chipColors
                            )
                        }
                    }

                    Text("Accent preset", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AccentPreset.entries.forEach { preset ->
                            val selected = !settings.dynamicColor && settings.accentPreset == preset
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    scope.launch {
                                        preferencesRepository.setDynamicColor(false)
                                        preferencesRepository.setAccentPreset(preset)
                                    }
                                },
                                leadingIcon = {
                                    Box(
                                        modifier = Modifier
                                            .size(14.dp)
                                            .clip(CircleShape)
                                            .background(Color(preset.darkHex))
                                            .border(1.dp, Color.White.copy(alpha = 0.4f), CircleShape)
                                    )
                                },
                                label = { Text(preset.label) },
                                colors = chipColors
                            )
                        }
                    }

                    SettingsToggleRow(
                        title = "Windows system accent color",
                        subtitle = "Match highlight color to your Windows 10/11 accent",
                        checked = settings.dynamicColor,
                        onCheckedChange = { scope.launch { preferencesRepository.setDynamicColor(it) } }
                    )
                }
            }

            // 6. Backup, History & Optional TMDB
            item(key = "backup_extras") {
                SettingsGroupCard(title = "Backup, history & extras", icon = Icons.Rounded.Backup) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(
                            onClick = {
                                val dest = onPickExportFile()
                                if (dest != null) {
                                    scope.launch {
                                        backupManager.exportToFile(dest)
                                            .onSuccess { n -> notify("Exported $n progress entries to ${dest.name}") }
                                            .onFailure { notify("Export failed: ${it.message}") }
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.Backup, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Export")
                        }
                        OutlinedButton(
                            onClick = {
                                val src = onPickImportFile()
                                if (src != null) {
                                    scope.launch {
                                        backupManager.importFromFile(src)
                                            .onSuccess { n -> notify("Imported $n progress entries") }
                                            .onFailure { notify("Import failed: ${it.message}") }
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.Restore, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Import")
                        }
                    }

                    SettingsToggleRow(
                        title = "Auto-backup to Documents\\Kino",
                        subtitle = "Periodically saves progress JSON locally (compatible with Android Kino)",
                        checked = settings.autoBackupToDocuments,
                        onCheckedChange = { enabled ->
                            scope.launch {
                                preferencesRepository.setAutoBackupToDocuments(enabled)
                                if (enabled) backupManager.writePeriodicBackupToDocuments()
                            }
                        }
                    )

                    HorizontalDivider()

                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { showHistorySheet = true },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(Icons.Rounded.History, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Column {
                                Text("Watch history", style = MaterialTheme.typography.titleMedium)
                                Text("${history.size} recent entries", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Text("View", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }

                    HorizontalDivider()

                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { showTmdbDialog = true },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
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

            // 7. Windows Integration & Data Location
            item(key = "windows") {
                SettingsGroupCard(title = "Windows integration", icon = Icons.Rounded.DesktopWindows) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("\"Open with Kino\" & Default player", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Registers Kino for MKV, MP4, AVI, WebM, MOV, TS, WMV, MPG & more, or set Kino as your default video player.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    val res = if (openWithRegistered) WindowsIntegration.unregisterOpenWithAssociations()
                                    else WindowsIntegration.registerOpenWithAssociations()
                                    res.onSuccess { msg ->
                                        openWithRegistered = WindowsIntegration.isOpenWithRegistered()
                                        notify(msg)
                                    }.onFailure { notify(it.message ?: "Failed") }
                                },
                                shape = RoundedCornerShape(12.dp)
                            ) { Text(if (openWithRegistered) "Remove" else "Register") }
                            Button(
                                onClick = {
                                    WindowsIntegration.openDefaultAppsSettings()
                                        .onSuccess { msg ->
                                            openWithRegistered = WindowsIntegration.isOpenWithRegistered()
                                            notify(msg)
                                        }
                                        .onFailure { notify(it.message ?: "Failed") }
                                },
                                shape = RoundedCornerShape(12.dp)
                            ) { Text("Set as default") }
                        }
                    }

                    HorizontalDivider()

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                if (AppPaths.isPortable) "Storage mode: Portable (portable.txt)" else "Storage mode: Standard (%APPDATA%\\Kino)",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(AppPaths.dataDir.absolutePath, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        TextButton(onClick = { WindowsIntegration.openFolderInExplorer(AppPaths.dataDir) }) { Text("Open folder") }
                    }
                }
            }

            // 7b. Downloads (BitTorrent)
            item(key = "downloads_settings") {
                var magnetRegistered by remember { mutableStateOf(WindowsIntegration.isTorrentHandlersRegistered()) }
                val tCfg = settings.torrent
                var dlLimitText by remember(tCfg.downloadLimitKbps) { mutableStateOf(tCfg.downloadLimitKbps.toString()) }
                var ulLimitText by remember(tCfg.uploadLimitKbps) { mutableStateOf(tCfg.uploadLimitKbps.toString()) }
                var portText by remember(tCfg.listenPort) { mutableStateOf(tCfg.listenPort.toString()) }

                SettingsGroupCard(title = "Downloads (BitTorrent)", icon = Icons.Rounded.Download) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Default save folder", style = MaterialTheme.typography.titleSmall)
                            Text(
                                tCfg.saveFolder.ifBlank { settings.libraryFolders.firstOrNull() ?: "Videos folder" },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                val picked = onPickFolder()
                                if (picked != null) {
                                    scope.launch {
                                        preferencesRepository.updateTorrentSettings { it.copy(saveFolder = picked.absolutePath) }
                                    }
                                    notify("Download folder updated")
                                }
                            },
                            shape = RoundedCornerShape(10.dp)
                        ) { Text("Change") }
                    }

                    HorizontalDivider()

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Auto-sort completed downloads", style = MaterialTheme.typography.titleSmall)
                            Text("Moves finished series/movies into your library while seeding continues", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = tCfg.autoSortOnComplete,
                            onCheckedChange = { checked ->
                                scope.launch { preferencesRepository.updateTorrentSettings { it.copy(autoSortOnComplete = checked) } }
                            }
                        )
                    }

                    HorizontalDivider()

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(
                            value = dlLimitText,
                            onValueChange = { v ->
                                dlLimitText = v.filter { it.isDigit() }
                                val kb = dlLimitText.toIntOrNull() ?: 0
                                scope.launch { preferencesRepository.updateTorrentSettings { it.copy(downloadLimitKbps = kb) } }
                            },
                            label = { Text("Download limit (KB/s, 0=∞)") },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = ulLimitText,
                            onValueChange = { v ->
                                ulLimitText = v.filter { it.isDigit() }
                                val kb = ulLimitText.toIntOrNull() ?: 0
                                scope.launch { preferencesRepository.updateTorrentSettings { it.copy(uploadLimitKbps = kb) } }
                            },
                            label = { Text("Upload limit (KB/s, 0=∞)") },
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
                                    scope.launch { preferencesRepository.updateTorrentSettings { it.copy(listenPort = p) } }
                                }
                            },
                            label = { Text("Listen port") },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.width(120.dp)
                        )
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Max active downloads: ${tCfg.maxActiveDownloads}", style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(1, 2, 3, 5, 8).forEach { n ->
                                FilterChip(
                                    selected = tCfg.maxActiveDownloads == n,
                                    onClick = { scope.launch { preferencesRepository.updateTorrentSettings { it.copy(maxActiveDownloads = n) } } },
                                    label = { Text("$n") },
                                    colors = chipColors
                                )
                            }
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Stop seeding at ratio", style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(0f to "Unlimited", 0.5f to "0.5", 1.0f to "1.0", 2.0f to "2.0").forEach { (r, label) ->
                                FilterChip(
                                    selected = kotlin.math.abs(tCfg.stopSeedRatio - r) < 0.05f,
                                    onClick = { scope.launch { preferencesRepository.updateTorrentSettings { it.copy(stopSeedRatio = r) } } },
                                    label = { Text(label) },
                                    colors = chipColors
                                )
                            }
                        }
                    }

                    HorizontalDivider()

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("magnet: & .torrent handler (HKCU)", style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (magnetRegistered) "Registered in Windows Default Apps (per-user, no admin)"
                                else "Register Kino capabilities, then pick Kino in Windows Default Apps",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    val res = if (magnetRegistered) WindowsIntegration.unregisterTorrentHandlers() else WindowsIntegration.registerTorrentHandlers()
                                    res.onSuccess { msg ->
                                        magnetRegistered = WindowsIntegration.isTorrentHandlersRegistered()
                                        notify(msg)
                                    }.onFailure { notify(it.message ?: "Failed") }
                                },
                                shape = RoundedCornerShape(10.dp)
                            ) { Text(if (magnetRegistered) "Unregister" else "Register") }
                            Button(
                                onClick = {
                                    WindowsIntegration.openTorrentDefaultAppsSettings()
                                        .onSuccess { msg ->
                                            magnetRegistered = WindowsIntegration.isTorrentHandlersRegistered()
                                            notify(msg)
                                        }
                                        .onFailure { notify(it.message ?: "Failed") }
                                },
                                shape = RoundedCornerShape(10.dp)
                            ) { Text("Default Apps") }
                        }
                    }
                }
            }

            // 7b. Cross-Device Sync (OFF by default)
            item(key = "cross_device_sync") {
                val sCfg = settings.sync
                var serverUrlText by remember(sCfg.serverUrl) { mutableStateOf(sCfg.serverUrl) }
                var deviceNameText by remember(sCfg.deviceName) { mutableStateOf(sCfg.deviceName) }
                var tokenText by remember(sCfg.authToken) { mutableStateOf(sCfg.authToken) }
                var showToken by remember { mutableStateOf(false) }

                SettingsGroupCard(title = "Cross-device sync", icon = Icons.Rounded.Sync) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Enable cross-device sync", style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (sCfg.enabled) "Syncs watch progress, watched state & series covers over HTTPS"
                                else "Off · Fully offline",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = sCfg.enabled,
                            onCheckedChange = { checked ->
                                scope.launch { preferencesRepository.updateSyncSettings { it.copy(enabled = checked) } }
                            }
                        )
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(
                            value = serverUrlText,
                            onValueChange = { v ->
                                serverUrlText = v
                                scope.launch { preferencesRepository.updateSyncSettings { it.copy(serverUrl = v) } }
                            },
                            label = { Text("Server URL (https://…)") },
                            placeholder = { Text("https://yourdomain.com/kino-sync") },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1.4f)
                        )
                        OutlinedTextField(
                            value = deviceNameText,
                            onValueChange = { v ->
                                deviceNameText = v
                                scope.launch { preferencesRepository.updateSyncSettings { it.copy(deviceName = v) } }
                            },
                            label = { Text("Device name") },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(0.8f)
                        )
                    }

                    OutlinedTextField(
                        value = tokenText,
                        onValueChange = { v ->
                            tokenText = v
                            scope.launch { preferencesRepository.updateSyncSettings { it.copy(authToken = v) } }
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

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
                            onClick = {
                                scope.launch {
                                    syncManager.syncNow()
                                        .onSuccess { notify(it) }
                                        .onFailure { notify(it.message ?: "Sync failed") }
                                }
                            },
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (syncState.isSyncing) "Syncing…" else "Sync now")
                        }
                    }
                }
            }

            // 8. About
            item(key = "about") {
                SettingsGroupCard(title = "About", icon = Icons.Rounded.Info) {
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { showAboutDialog = true },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Kino · ${com.kino.desktop.platform.BuildInfo.DISPLAY_VERSION}", style = MaterialTheme.typography.titleMedium)
                            Text("Windows x64 · Offline local video player · Zero ads, zero tracking", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text("Licenses", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }

        SnackbarHost(hostState = snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp))
    }

    if (showSubtitleStyleSheet) {
        DesktopOverlaySheet(onDismiss = { showSubtitleStyleSheet = false }, maxWidthDp = 520) {
            Row(modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Subtitle appearance", style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = { showSubtitleStyleSheet = false }) { Icon(Icons.Rounded.Close, contentDescription = "Close") }
            }
            SubtitleStyleEditor(
                style = settings.subtitleStyle,
                onUpdateStyle = { t -> scope.launch { preferencesRepository.updateSubtitleStyle(t) } }
            )
        }
    }

    if (showShortcutsSheet) {
        DesktopOverlaySheet(onDismiss = { showShortcutsSheet = false }, maxWidthDp = 520) {
            Column(modifier = Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Keyboard & mouse shortcuts", style = MaterialTheme.typography.titleLarge)
                val shortcuts = listOf(
                    "Space / K / Click" to "Play / Pause",
                    "Right-click video" to "Quick player context menu",
                    "Left / Right" to "Seek ±5s (Ctrl ±10s, Shift ±30s)",
                    ". / ," to "Step forward / backward 1 frame",
                    "Up / Down / Wheel" to "Volume ±5% (up to 200%)",
                    "F / Double-click" to "Toggle Fullscreen",
                    "M" to "Mute / Unmute",
                    "S / Shift+S" to "Subtitles menu / Cycle tracks",
                    "A / Shift+A" to "Cycle Aspect Ratio / Audio tracks",
                    "N / P" to "Next / Previous item",
                    "[ / ] / Backspace" to "Speed −0.25× / +0.25× / Reset 1×",
                    "Z / X" to "Subtitle sync −100ms / +100ms",
                    "L / R / D" to "Loop video / Rotate 90° / Night mode",
                    "F12" to "Save PNG snapshot to Pictures\\Kino",
                    "E / I" to "Episodes drawer / Mini Player",
                    "Drag & Drop" to "Drop video(s), subtitle, or folder"
                )
                shortcuts.forEach { (k, v) ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(k, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Text(v, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { showShortcutsSheet = false }) { Text("Close") }
                }
            }
        }
    }

    if (showHistorySheet) {
        DesktopOverlaySheet(onDismiss = { showHistorySheet = false }, maxWidthDp = 520) {
            WatchHistoryDialogContent(
                history = history,
                onClear = { scope.launch { repository.clearWatchHistory() } },
                onPlay = { fp -> showHistorySheet = false; onPlayFromHistory(fp) },
                onDismiss = { showHistorySheet = false }
            )
        }
    }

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
                    OutlinedTextField(value = key, onValueChange = { key = it }, label = { Text("TMDB API key") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        preferencesRepository.setTmdbConfig(enabled, key)
                        if (enabled && key.isNotBlank()) {
                            tmdbFetcher.fetchMissingSeriesMetadata().onSuccess { n ->
                                if (n > 0) notify("Fetched TMDB artwork for $n series")
                            }
                        }
                    }
                    showTmdbDialog = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showTmdbDialog = false }) { Text("Cancel") } }
        )
    }

    if (showAboutDialog) {
        AlertDialog(
            onDismissRequest = { showAboutDialog = false },
            title = { Text("About Kino") },
            text = {
                Text(
                    "Kino is a personal offline local video player built with Kotlin, Compose Multiplatform (Skiko), libmpv (FFmpeg + libass + dav1d + libplacebo, GPLv3), SQLite JDBC, JNA, and juniversalchardet.\n\nNo analytics, no ads, no tracking.\nSee THIRD-PARTY-LICENSES.txt in the app folder for full open-source notices.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = { TextButton(onClick = { showAboutDialog = false }) { Text("Close") } }
        )
    }
}

@Composable
private fun WatchHistoryDialogContent(
    history: List<WatchHistoryEntity>,
    onClear: () -> Unit,
    onPlay: (String) -> Unit,
    onDismiss: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Watch history", style = MaterialTheme.typography.titleLarge)
            Row {
                if (history.isNotEmpty()) TextButton(onClick = onClear) { Text("Clear") }
                IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, contentDescription = "Close") }
            }
        }
        if (history.isEmpty()) {
            Text("Videos you play will appear here.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
        } else {
            val chipColors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primary,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
            selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary
        )

        LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                items(history, key = { it.id }) { item ->
                    val dateStr = remember(item.watchedAtMs) {
                        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(item.watchedAtMs))
                    }
                    ListItem(
                        headlineContent = { Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text("${item.subtitle} · ${formatTimecode(item.positionMs)} · $dateStr", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.clickable { onPlay(item.fingerprint) }
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsGroupCard(
    title: String,
    icon: ImageVector,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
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
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
