package com.kino.desktop.ui.downloads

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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.kino.desktop.data.torrent.*
import com.kino.desktop.platform.WindowsIntegration
import com.kino.desktop.ui.components.AnimatedProgressBar
import com.kino.desktop.ui.components.KinoPrimaryButton
import com.kino.desktop.ui.theme.KinoRedGlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

@Composable
fun DownloadsScreen(
    engine: DesktopTorrentEngine,
    incomingTorrentInput: String?,
    onIncomingConsumed: () -> Unit,
    onPickTorrentFile: () -> File?,
    onPickDestinationFolder: () -> File?,
    onWatchFile: (File) -> Unit
) {
    val scope = rememberCoroutineScope()
    val torrents by engine.torrents.collectAsState()
    val stats by engine.stats.collectAsState()
    val banner by engine.statusBanner.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    var showMagnetDialog by remember { mutableStateOf(false) }
    var magnetText by remember { mutableStateOf("") }
    var isInspecting by remember { mutableStateOf(false) }
    var inspectError by remember { mutableStateOf<String?>(null) }
    var activePreview by remember { mutableStateOf<TorrentAddPreview?>(null) }
    var removeTarget by remember { mutableStateOf<TorrentItemUi?>(null) }
    var diagTargetHash by remember { mutableStateOf<String?>(null) }
    var editFilesTarget by remember { mutableStateOf<TorrentItemUi?>(null) }

    fun inspectInput(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return
        scope.launch {
            isInspecting = true
            inspectError = null
            val res = if (trimmed.startsWith("magnet:?", ignoreCase = true)) {
                engine.inspectMagnet(trimmed)
            } else {
                engine.inspectTorrentFile(File(trimmed))
            }
            isInspecting = false
            res.onSuccess { preview ->
                activePreview = preview
                showMagnetDialog = false
                magnetText = ""
            }.onFailure { err ->
                inspectError = err.message ?: "Failed to read torrent metadata."
                snackbarHostState.showSnackbar(inspectError!!)
            }
        }
    }

    LaunchedEffect(incomingTorrentInput) {
        val req = incomingTorrentInput ?: return@LaunchedEffect
        onIncomingConsumed()
        inspectInput(req)
    }

    LaunchedEffect(banner) {
        val msg = banner ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        engine.clearStatusBanner()
    }

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 28.dp, vertical = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "Downloads",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    val subtitle = when {
                        stats.engineError != null -> stats.engineError!!
                        !stats.engineReady -> "Starting BitTorrent engine…"
                        else -> "BitTorrent · ${stats.activeCount} active"
                    }
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (stats.engineError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = {
                            val picked = onPickTorrentFile()
                            if (picked != null) inspectInput(picked.absolutePath)
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.heightIn(min = 42.dp)
                    ) {
                        Icon(Icons.Rounded.Description, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Open .torrent")
                    }
                    KinoPrimaryButton(
                        onClick = {
                            val clip = WindowsIntegration.readClipboardText()?.trim()
                            magnetText = if (clip?.startsWith("magnet:?", ignoreCase = true) == true) clip else ""
                            inspectError = null
                            showMagnetDialog = true
                        },
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                        modifier = Modifier.heightIn(min = 42.dp)
                    ) {
                        Icon(Icons.Rounded.AddLink, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Paste magnet", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }

            if (stats.engineReady) {
                DesktopSessionStatsStrip(
                    stats = stats,
                    modifier = Modifier.fillMaxWidth().padding(start = 28.dp, end = 28.dp, bottom = 12.dp)
                )
            }

            if (isInspecting) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 28.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
                Spacer(Modifier.height(8.dp))
            }

            if (torrents.isEmpty()) {
                // Polished Empty State with prominent Paste Magnet CTA
                Box(
                    modifier = Modifier.fillMaxSize().padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.widthIn(max = 480.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            border = BorderStroke(1.5.dp, KinoRedGlow),
                            modifier = Modifier.size(84.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.DownloadForOffline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(40.dp)
                                )
                            }
                        }
                        Text(
                            "No downloads yet",
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            "Paste a magnet link, open a .torrent file, or drag and drop a .torrent onto Kino. Completed movies and series automatically sort into your library.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp)
                        )
                        Spacer(Modifier.height(4.dp))
                        KinoPrimaryButton(
                            onClick = {
                                val clip = WindowsIntegration.readClipboardText()?.trim()
                                magnetText = if (clip?.startsWith("magnet:?", ignoreCase = true) == true) clip else ""
                                inspectError = null
                                showMagnetDialog = true
                            },
                            shape = RoundedCornerShape(14.dp),
                            contentPadding = PaddingValues(horizontal = 28.dp, vertical = 14.dp),
                            modifier = Modifier.heightIn(min = 52.dp)
                        ) {
                            Icon(Icons.Rounded.AddLink, contentDescription = null, modifier = Modifier.size(22.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Paste magnet link", style = MaterialTheme.typography.labelLarge)
                        }
                        OutlinedButton(
                            onClick = {
                                val picked = onPickTorrentFile()
                                if (picked != null) inspectInput(picked.absolutePath)
                            },
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Browse .torrent file")
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 28.dp, end = 28.dp, top = 4.dp, bottom = 36.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    items(torrents, key = { it.infoHash }) { item ->
                        TorrentDownloadCard(
                            item = item,
                            onPause = { engine.pause(item.infoHash) },
                            onResume = { engine.resume(item.infoHash) },
                            onRemove = { removeTarget = item },
                            onDiagnostics = { diagTargetHash = item.infoHash },
                            onEditFiles = { editFilesTarget = item },
                            onOpenFolder = {
                                val dir = File(item.savePath)
                                if (dir.exists()) WindowsIntegration.openFolderInExplorer(dir)
                            },
                            onWatchNow = {
                                val vp = item.primaryVideoPath
                                if (vp != null && File(vp).isFile) {
                                    onWatchFile(File(vp))
                                } else {
                                    engine.setSequential(item.infoHash, true)
                                    scope.launch {
                                        snackbarHostState.showSnackbar("Prioritizing start & end pieces for Watch Now…")
                                    }
                                }
                            },
                            onToggleSequential = { enabled ->
                                engine.setSequential(item.infoHash, enabled)
                                scope.launch {
                                    snackbarHostState.showSnackbar(
                                        if (enabled) "Sequential download ON — prioritizing start & end pieces for early playback."
                                        else "Sequential download OFF — switched back to rarest-first."
                                    )
                                }
                            }
                        )
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp)
        )
    }

    // Paste Magnet Dialog
    if (showMagnetDialog) {
        Dialog(onDismissRequest = { if (!isInspecting) showMagnetDialog = false }) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.widthIn(min = 440.dp, max = 560.dp)
            ) {
                Column(modifier = Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("Add magnet link", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "Paste a magnet:? URI below. Kino will fetch metadata so you can pick files and destination before downloading.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = magnetText,
                        onValueChange = { magnetText = it; inspectError = null },
                        placeholder = { Text("magnet:?xt=urn:btih:…") },
                        singleLine = false,
                        maxLines = 4,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    inspectError?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    if (isInspecting) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.primary)
                            Text("Fetching torrent metadata from peers…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            enabled = !isInspecting,
                            onClick = {
                                val clip = WindowsIntegration.readClipboardText()?.trim()
                                if (!clip.isNullOrBlank()) magnetText = clip
                            }
                        ) {
                            Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Paste clipboard")
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(enabled = !isInspecting, onClick = { showMagnetDialog = false }) { Text("Cancel") }
                            Button(
                                enabled = !isInspecting && magnetText.trim().startsWith("magnet:?", ignoreCase = true),
                                onClick = { inspectInput(magnetText) },
                                shape = RoundedCornerShape(12.dp)
                            ) { Text("Inspect") }
                        }
                    }
                }
            }
        }
    }

    // Add Torrent Preview Dialog (Name, Size, File Checkboxes, Destination, Auto-Sort, Safety Warning)
    activePreview?.let { preview ->
        AddTorrentPreviewDialog(
            preview = preview,
            onPickDestinationFolder = onPickDestinationFolder,
            onDismiss = { activePreview = null },
            onConfirm = { selectedIndices, destPath, autoSort, sequential ->
                scope.launch {
                    val res = engine.startDownload(
                        preview = preview,
                        selectedFileIndices = selectedIndices,
                        destinationDir = File(destPath),
                        autoSort = autoSort,
                        sequential = sequential
                    )
                    activePreview = null
                    res.onFailure { err ->
                        snackbarHostState.showSnackbar("Failed to start download: ${err.message}")
                    }
                }
            }
        )
    }

    // Remove Confirmation Dialog (with or without deleting files)
    removeTarget?.let { target ->
        var deleteFiles by remember(target.infoHash) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { removeTarget = null },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("Remove download?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(target.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { deleteFiles = !deleteFiles }
                            .padding(vertical = 4.dp)
                    ) {
                        Checkbox(checked = deleteFiles, onCheckedChange = { deleteFiles = it })
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Also permanently delete downloaded files from disk",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (deleteFiles) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        engine.remove(target.infoHash, deleteFiles = deleteFiles)
                        removeTarget = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (deleteFiles) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    ),
                    shape = RoundedCornerShape(10.dp)
                ) { Text(if (deleteFiles) "Delete files & remove" else "Remove") }
            },
            dismissButton = {
                TextButton(onClick = { removeTarget = null }) { Text("Cancel") }
            }
        )
    }

    editFilesTarget?.let { target ->
        DesktopEditTorrentFilesDialog(
            torrent = target,
            loadFiles = { engine.getTorrentFiles(target.infoHash) },
            onDismiss = { editFilesTarget = null },
            onSave = { selectedSet ->
                scope.launch {
                    engine.updateFileSelection(target.infoHash, selectedSet)
                        .onSuccess {
                            editFilesTarget = null
                            snackbarHostState.showSnackbar("File selection updated (${selectedSet.size} selected)")
                        }
                        .onFailure { err ->
                            snackbarHostState.showSnackbar(err.message ?: "Failed to update files")
                        }
                }
            }
        )
    }

    // Per-Torrent Diagnostics Dialog (live-refreshing while open + Copy logs + Reannounce)
    diagTargetHash?.let { targetHash ->
        var diag by remember(targetHash) { mutableStateOf<TorrentDiagnostics?>(null) }
        LaunchedEffect(targetHash) {
            while (true) {
                diag = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    engine.getDiagnostics(targetHash)
                }
                kotlinx.coroutines.delay(1500L)
            }
        }
        Dialog(onDismissRequest = { diagTargetHash = null }) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.widthIn(min = 540.dp, max = 720.dp).heightIn(max = 680.dp)
            ) {
                val d = diag
                Column(modifier = Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Torrent Diagnostics", style = MaterialTheme.typography.titleLarge)
                            Text(
                                d?.name ?: targetHash,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(onClick = { diagTargetHash = null }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Close")
                        }
                    }

                    if (d == null) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            item {
                                Text("State: ${d.state} · Flags: ${d.flagsSummary}", style = MaterialTheme.typography.bodySmall)
                                Text("Session: running=${d.sessionRunning}, paused=${d.sessionPaused}", style = MaterialTheme.typography.bodySmall)
                                Text(
                                    "Error: ${d.errorText}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (d.errorText != "None") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    "Save Path: ${d.savePath} (writable=${d.savePathWritable})",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (!d.savePathWritable) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    "Listen Port: ${d.listenPortSetting} · Endpoints (${d.listenEndpoints.size}): ${d.listenEndpoints.take(4).joinToString(", ").ifBlank { "none" }}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    "DHT: running=${d.dhtRunning}, nodes=${d.dhtNodes} · Seeds ${d.seeds} (swarm ${d.listSeeds}) · Peers ${d.peers} (swarm ${d.listPeers})",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    "Limits: DL=${if (d.downloadLimitKbps <= 0) "unlimited" else "${d.downloadLimitKbps} KB/s"}, UL=${if (d.uploadLimitKbps <= 0) "unlimited" else "${d.uploadLimitKbps} KB/s"}, maxActive=${d.maxActiveDownloads}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            item {
                                Spacer(Modifier.height(4.dp))
                                Text("Trackers (${d.trackers.size})", style = MaterialTheme.typography.titleSmall)
                            }
                            if (d.trackers.isEmpty()) {
                                item { Text("No trackers", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            } else {
                                items(d.trackers) { tr ->
                                    Text(
                                        "[T${tr.tier}${if (tr.verified) " OK" else ""}] ${tr.url} -> ${tr.status}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            item {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "File Priorities (${d.filePriorities.count { it.priorityValue > 0 }}/${d.filePriorities.size} active)",
                                    style = MaterialTheme.typography.titleSmall
                                )
                            }
                            items(d.filePriorities.take(15)) { fp ->
                                Text(
                                    "#${fp.index} [${fp.priorityValue}:${fp.priorityName}] ${File(fp.path).name} (${TorrentFormatters.formatBytes(fp.sizeBytes)})",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (fp.priorityValue == 0) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
                                )
                            }
                            item {
                                Spacer(Modifier.height(4.dp))
                                Text("Recent Logs (${d.recentLogs.size})", style = MaterialTheme.typography.titleSmall)
                            }
                            items(d.recentLogs.takeLast(30)) { line ->
                                Text(line, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = {
                                engine.forceReannounce(targetHash)
                                scope.launch { snackbarHostState.showSnackbar("Re-announced to trackers & DHT") }
                            },
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Reannounce")
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                enabled = d != null,
                                onClick = {
                                    val report = d?.formatReport() ?: return@Button
                                    runCatching {
                                        val sel = java.awt.datatransfer.StringSelection(report)
                                        java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(sel, sel)
                                    }
                                    scope.launch { snackbarHostState.showSnackbar("Diagnostics & logs copied to clipboard") }
                                },
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Copy logs")
                            }
                            TextButton(onClick = { diagTargetHash = null }) { Text("Close") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopSessionStatsStrip(
    stats: TorrentSessionStats,
    modifier: Modifier = Modifier
) {
    val portColor = when (stats.portReachable) {
        true -> Color(0xFF34D399)
        false -> Color(0xFFFBBF24)
        null -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val portLabel = when (stats.portReachable) {
        true -> "Port ${stats.listenPort}: Reachable (Yes)"
        false -> "Port ${stats.listenPort}: Not reachable (No)"
        null -> "Port ${stats.listenPort}: Checking…"
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "↓ ${TorrentFormatters.formatSpeed(stats.totalDownloadRateBps)}  ·  ↑ ${TorrentFormatters.formatSpeed(stats.totalUploadRateBps)}  ·  Seeds ${stats.totalSeeds}  ·  Peers ${stats.totalPeers}  ·  DHT ${stats.dhtNodes}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                portLabel,
                style = MaterialTheme.typography.labelMedium,
                color = portColor,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun TorrentDownloadCard(
    item: TorrentItemUi,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRemove: () -> Unit,
    onDiagnostics: () -> Unit,
    onEditFiles: () -> Unit,
    onOpenFolder: () -> Unit,
    onWatchNow: () -> Unit,
    onToggleSequential: (Boolean) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (item.hasDangerousFiles || item.state == TorrentState.ERROR) MaterialTheme.colorScheme.error.copy(alpha = 0.65f)
            else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        item.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        val badgeColor = when (item.state) {
                            TorrentState.DOWNLOADING -> MaterialTheme.colorScheme.primary
                            TorrentState.SEEDING, TorrentState.COMPLETED -> Color(0xFF10B981)
                            TorrentState.ERROR -> MaterialTheme.colorScheme.error
                            TorrentState.FETCHING_METADATA, TorrentState.CHECKING -> Color(0xFFFBBF24)
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = badgeColor.copy(alpha = 0.16f)
                        ) {
                            Text(
                                item.state.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = badgeColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                        if (item.totalFileCount > 1 && item.selectedFileCount in 1 until item.totalFileCount) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant
                            ) {
                                Text(
                                    "${item.selectedFileCount}/${item.totalFileCount} files selected",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                        if (item.autoSortStatus == AutoSortStatus.SORTED && !item.sortedDestination.isNullOrBlank()) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = Color(0xFF10B981).copy(alpha = 0.14f)
                            ) {
                                Text(
                                    item.sortedDestination,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF34D399),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        } else if (item.autoSortStatus == AutoSortStatus.UNSORTED) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = Color(0xFFF59E0B).copy(alpha = 0.18f)
                            ) {
                                Text(
                                    "Flagged → _Unsorted",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFFFBBF24),
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Text(
                            String.format(Locale.US, "%.1f%%", item.progress * 100f),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                // Controls
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(
                        selected = item.sequential,
                        onClick = { onToggleSequential(!item.sequential) },
                        label = {
                            Text(
                                if (item.sequential) "Sequential: ON" else "Sequential: OFF",
                                style = MaterialTheme.typography.labelSmall
                            )
                        },
                        leadingIcon = {
                            Icon(Icons.Rounded.Stream, contentDescription = null, modifier = Modifier.size(15.dp))
                        }
                    )
                    if (item.canWatchNow) {
                        Button(
                            onClick = onWatchNow,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier.height(36.dp)
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Watch now", style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    val isPaused = item.state == TorrentState.PAUSED || item.state == TorrentState.COMPLETED
                    IconButton(onClick = if (isPaused) onResume else onPause) {
                        Icon(
                            if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                            contentDescription = if (isPaused) "Resume" else "Pause",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    if (item.totalFileCount > 0) {
                        IconButton(onClick = onEditFiles) {
                            Icon(Icons.Rounded.Checklist, contentDescription = "Select files", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    IconButton(onClick = onDiagnostics) {
                        Icon(Icons.Rounded.Info, contentDescription = "Diagnostics", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = onOpenFolder) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = "Open folder", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = onRemove) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            AnimatedProgressBar(progress = item.progress, height = 5.dp)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val remText = if (item.remainingBytes > 0L) "  ·  Left ${TorrentFormatters.formatBytes(item.remainingBytes)}" else ""
                Text(
                    "${TorrentFormatters.formatBytes(item.downloadedBytes)} / ${TorrentFormatters.formatBytes(item.totalBytes)}$remText",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "↓ ${TorrentFormatters.formatSpeed(item.downloadRateBps)}  ·  ↑ ${TorrentFormatters.formatSpeed(item.uploadRateBps)}  ·  ETA ${TorrentFormatters.formatEta(item.etaSeconds)}  ·  Seeds ${item.seeds} · Peers ${item.peers}  ·  Ratio ${String.format(Locale.US, "%.2f", item.shareRatio)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (item.hasDangerousFiles) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                        Text(
                            "Contains executable files (${item.dangerousFileNames.joinToString(", ")}). Kino will never run them automatically — exercise caution.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            if (!item.errorMessage.isNullOrBlank()) {
                Text(
                    "Error: ${item.errorMessage}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun AddTorrentPreviewDialog(
    preview: TorrentAddPreview,
    onPickDestinationFolder: () -> File?,
    onDismiss: () -> Unit,
    onConfirm: (selectedIndices: Set<Int>, destinationPath: String, autoSort: Boolean, sequential: Boolean) -> Unit
) {
    var destination by remember(preview) { mutableStateOf(preview.suggestedDestination) }
    var autoSort by remember(preview) { mutableStateOf(preview.autoSort) }
    var sequential by remember(preview) { mutableStateOf(preview.sequential) }
    val selected = remember(preview) {
        mutableStateMapOf<Int, Boolean>().apply {
            preview.files.forEach { put(it.index, !it.isDangerous) }
        }
    }

    val selectedSize = preview.files.filter { selected[it.index] == true }.sumOf { it.sizeBytes }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.widthIn(min = 520.dp, max = 660.dp).heightIn(max = 680.dp)
        ) {
            Column(modifier = Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Add torrent", style = MaterialTheme.typography.titleLarge)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(preview.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val sizeText = if (preview.totalSizeBytes > 0L) {
                        "Total ${TorrentFormatters.formatBytes(preview.totalSizeBytes)} · Selected ${TorrentFormatters.formatBytes(selectedSize)} · ${preview.files.size} files"
                    } else {
                        "Metadata pending — files will appear once connected to peers"
                    }
                    Text(sizeText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                if (preview.dangerousFiles.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Rounded.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                            Text(
                                "Warning: ${preview.dangerousFiles.size} executable/script file(s) detected and unchecked by default. Never run untrusted executables.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }

                // Destination folder picker
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                        Text("Save to", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(destination, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    TextButton(onClick = {
                        val picked = onPickDestinationFolder()
                        if (picked != null) destination = picked.absolutePath
                    }) { Text("Change") }
                }

                // File checkboxes
                if (preview.files.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Files", style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { preview.files.forEach { selected[it.index] = true } }) { Text("All") }
                            TextButton(onClick = { preview.files.forEach { selected[it.index] = it.isVideo } }) { Text("Videos only") }
                            TextButton(onClick = { preview.files.forEach { selected[it.index] = false } }) { Text("None") }
                        }
                    }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 210.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.background)
                    ) {
                        items(preview.files, key = { it.index }) { f ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selected[f.index] = !(selected[f.index] ?: true) }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = selected[f.index] ?: true,
                                    onCheckedChange = { selected[f.index] = it }
                                )
                                Column(modifier = Modifier.weight(1f).padding(horizontal = 8.dp)) {
                                    Text(
                                        f.path,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (f.isDangerous) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        TorrentFormatters.formatBytes(f.sizeBytes) + if (f.isDangerous) " · Executable warning" else "",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (f.isDangerous) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                // Auto-sort & Sequential toggles
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Auto-sort into library on completion", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Moves to Series/<Show>/Season XX/ or Movies/ while continuing to seed",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = autoSort, onCheckedChange = { autoSort = it })
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Sequential download (Watch now)", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Prioritizes start & end pieces so you can start watching once buffered",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = sequential, onCheckedChange = { sequential = it })
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        enabled = preview.files.isEmpty() || selected.values.any { it },
                        onClick = {
                            val chosen = selected.filterValues { it }.keys
                            onConfirm(chosen, destination, autoSort, sequential)
                        },
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Start download", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopEditTorrentFilesDialog(
    torrent: TorrentItemUi,
    loadFiles: suspend () -> List<TorrentFileItem>,
    onDismiss: () -> Unit,
    onSave: (Set<Int>) -> Unit
) {
    var files by remember(torrent.infoHash) { mutableStateOf<List<TorrentFileItem>?>(null) }
    val selected = remember(torrent.infoHash) { mutableStateMapOf<Int, Boolean>() }

    LaunchedEffect(torrent.infoHash) {
        val loaded = loadFiles()
        selected.clear()
        loaded.forEach { selected[it.index] = it.selected }
        files = loaded
    }

    val currentFiles = files.orEmpty()
    val selectedCount = currentFiles.count { selected[it.index] == true }
    val selectedSize = currentFiles.filter { selected[it.index] == true }.sumOf { it.sizeBytes }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.widthIn(min = 520.dp, max = 660.dp).heightIn(max = 660.dp)
        ) {
            Column(modifier = Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Select files", style = MaterialTheme.typography.titleLarge)
                Text(torrent.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (files == null) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Selected ${TorrentFormatters.formatBytes(selectedSize)} ($selectedCount/${currentFiles.size} files)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TextButton(onClick = { currentFiles.forEach { selected[it.index] = true } }) { Text("All") }
                            TextButton(onClick = { currentFiles.forEach { selected[it.index] = it.isVideo } }) { Text("Videos only") }
                            TextButton(onClick = { currentFiles.forEach { selected[it.index] = false } }) { Text("None") }
                        }
                    }
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.background)
                    ) {
                        items(currentFiles, key = { it.index }) { f ->
                            val isChecked = selected[f.index] ?: f.selected
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selected[f.index] = !isChecked }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(checked = isChecked, onCheckedChange = { selected[f.index] = it })
                                Column(modifier = Modifier.weight(1f).padding(horizontal = 8.dp)) {
                                    Text(
                                        f.path,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (f.isDangerous) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val pct = String.format(Locale.US, "%.0f%%", f.progress * 100f)
                                    Text(
                                        "${TorrentFormatters.formatBytes(f.downloadedBytes)} / ${TorrentFormatters.formatBytes(f.sizeBytes)} ($pct)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        enabled = selectedCount > 0,
                        onClick = { onSave(selected.filterValues { it }.keys) },
                        shape = RoundedCornerShape(12.dp)
                    ) { Text("Apply selection") }
                }
            }
        }
    }
}
