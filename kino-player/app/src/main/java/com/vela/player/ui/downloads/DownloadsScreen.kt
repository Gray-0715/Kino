package com.vela.player.ui.downloads

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vela.player.data.torrent.*
import com.vela.player.ui.components.AnimatedProgressBar
import com.vela.player.ui.components.VelaPrimaryButton
import com.vela.player.ui.theme.VelaRedGlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

@Composable
fun DownloadsScreen(
    incomingMagnetOrUri: String?,
    onIncomingConsumed: () -> Unit,
    onWatchFile: (Uri) -> Unit,
    bottomBarPadding: PaddingValues,
    viewModel: DownloadsViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val torrents by viewModel.torrents.collectAsStateWithLifecycle()
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    val isInspecting by viewModel.isInspecting.collectAsStateWithLifecycle()
    val activePreview by viewModel.activePreview.collectAsStateWithLifecycle()
    val errorMessage by viewModel.errorMessage.collectAsStateWithLifecycle()
    val statusBanner by viewModel.statusBanner.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var showMagnetDialog by remember { mutableStateOf(false) }
    var magnetInput by remember { mutableStateOf("") }
    var removeTarget by remember { mutableStateOf<TorrentItemUi?>(null) }
    var diagTargetHash by remember { mutableStateOf<String?>(null) }
    var editFilesTarget by remember { mutableStateOf<TorrentItemUi?>(null) }
    var batteryBannerDismissed by remember { mutableStateOf(false) }
    var batteryUnrestricted by remember {
        mutableStateOf(isBatteryOptimizationIgnored(context))
    }
    val scope = rememberCoroutineScope()

    val batteryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        batteryUnrestricted = isBatteryOptimizationIgnored(context)
    }

    val notifPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val torrentFilePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            ensureNotificationPermission()
            viewModel.inspectTorrentUri(uri)
        }
    }

    fun readClipboardMagnet(): String {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return ""
        val txt = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
        return if (txt.startsWith("magnet:?", ignoreCase = true)) txt else ""
    }

    LaunchedEffect(incomingMagnetOrUri) {
        val req = incomingMagnetOrUri ?: return@LaunchedEffect
        onIncomingConsumed()
        ensureNotificationPermission()
        if (req.startsWith("magnet:?", ignoreCase = true)) {
            viewModel.inspectMagnet(req)
        } else {
            viewModel.inspectTorrentUri(Uri.parse(req))
        }
    }

    LaunchedEffect(errorMessage) {
        val msg = errorMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearError()
    }

    LaunchedEffect(statusBanner) {
        val msg = statusBanner ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearBanner()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(bottom = bottomBarPadding.calculateBottomPadding()),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(modifier = Modifier.fillMaxSize().widthIn(max = 920.dp).statusBarsPadding()) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        "Downloads",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    val subtitle = when {
                        stats.engineError != null -> stats.engineError!!
                        stats.waitingForWifi -> "Paused · Waiting for Wi-Fi"
                        !stats.engineReady -> "Starting BitTorrent engine…"
                        else -> "BitTorrent · ${stats.activeCount} active"
                    }
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = when {
                            stats.engineError != null -> MaterialTheme.colorScheme.error
                            stats.waitingForWifi -> Color(0xFFFBBF24)
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    IconButton(onClick = {
                        torrentFilePicker.launch(arrayOf("application/x-bittorrent", "application/octet-stream", "*/*"))
                    }) {
                        Icon(Icons.Rounded.Description, contentDescription = "Open .torrent", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    FilledIconButton(
                        onClick = {
                            magnetInput = readClipboardMagnet()
                            showMagnetDialog = true
                        },
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    ) {
                        Icon(Icons.Rounded.AddLink, contentDescription = "Paste magnet link")
                    }
                }
            }

            // Compact live session stats panel (Speed, Peers, Seeds, DHT, Listen port reachable)
            if (stats.engineReady) {
                AndroidSessionStatsStrip(
                    stats = stats,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)
                )
                Spacer(Modifier.height(6.dp))
            }

            if (isInspecting) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
                Spacer(Modifier.height(6.dp))
            }

            if (stats.waitingForWifi) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFFF59E0B).copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "Paused · Waiting for Wi-Fi",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFFBBF24),
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { viewModel.setWifiOnly(false) }) {
                            Text("Allow mobile data", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }

            if (!batteryUnrestricted && !batteryBannerDismissed && torrents.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Rounded.BatteryChargingFull,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            "Allow unrestricted battery so Android doesn't throttle downloads.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = {
                            launchBatteryExemptionRequest(context, batteryLauncher)
                        }) {
                            Text("Allow", style = MaterialTheme.typography.labelMedium)
                        }
                        IconButton(
                            onClick = { batteryBannerDismissed = true },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = "Dismiss", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            if (torrents.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize().padding(28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            border = BorderStroke(1.5.dp, VelaRedGlow),
                            modifier = Modifier.size(80.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Rounded.DownloadForOffline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(38.dp)
                                )
                            }
                        }
                        Text(
                            "No downloads yet",
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            "Paste a magnet link or open a .torrent file. Completed videos automatically sort into your Kino library.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(4.dp))
                        VelaPrimaryButton(
                            onClick = {
                                magnetInput = readClipboardMagnet()
                                showMagnetDialog = true
                            },
                            shape = RoundedCornerShape(14.dp),
                            contentPadding = PaddingValues(horizontal = 26.dp, vertical = 14.dp),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        ) {
                            Icon(Icons.Rounded.AddLink, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Paste magnet link", style = MaterialTheme.typography.labelLarge)
                        }
                        OutlinedButton(
                            onClick = {
                                torrentFilePicker.launch(arrayOf("application/x-bittorrent", "application/octet-stream", "*/*"))
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Open .torrent file")
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(torrents, key = { it.infoHash }) { item ->
                        AndroidTorrentCard(
                            item = item,
                            onPause = { viewModel.pause(item.infoHash) },
                            onResume = {
                                ensureNotificationPermission()
                                viewModel.resume(item.infoHash)
                            },
                            onRemove = { removeTarget = item },
                            onDiagnostics = { diagTargetHash = item.infoHash },
                            onEditFiles = { editFilesTarget = item },
                            onWatchNow = {
                                val vp = item.primaryVideoPath
                                if (vp != null && File(vp).isFile) {
                                    onWatchFile(Uri.fromFile(File(vp)))
                                }
                            },
                            onToggleSequential = { enabled ->
                                viewModel.setSequential(item.infoHash, enabled)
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

    if (showMagnetDialog) {
        AlertDialog(
            onDismissRequest = { if (!isInspecting) showMagnetDialog = false },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("Paste magnet link") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = magnetInput,
                        onValueChange = { magnetInput = it },
                        placeholder = { Text("magnet:?xt=urn:btih:…") },
                        maxLines = 4,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextButton(onClick = {
                        val clip = readClipboardMagnet()
                        if (clip.isNotBlank()) magnetInput = clip
                    }) {
                        Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Paste from clipboard")
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = magnetInput.trim().startsWith("magnet:?", ignoreCase = true),
                    onClick = {
                        ensureNotificationPermission()
                        showMagnetDialog = false
                        viewModel.inspectMagnet(magnetInput.trim())
                        magnetInput = ""
                    },
                    shape = RoundedCornerShape(10.dp)
                ) { Text("Inspect") }
            },
            dismissButton = {
                TextButton(onClick = { showMagnetDialog = false }) { Text("Cancel") }
            }
        )
    }

    activePreview?.let { preview ->
        AndroidAddTorrentDialog(
            preview = preview,
            onDismiss = { viewModel.dismissPreview() },
            onConfirm = { selected, dest, autoSort, seq ->
                ensureNotificationPermission()
                viewModel.startDownload(preview, selected, dest, autoSort, seq)
            }
        )
    }

    removeTarget?.let { target ->
        var deleteFiles by remember(target.infoHash) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { removeTarget = null },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("Remove download?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(target.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable { deleteFiles = !deleteFiles }
                    ) {
                        Checkbox(checked = deleteFiles, onCheckedChange = { deleteFiles = it })
                        Spacer(Modifier.width(6.dp))
                        Text("Also delete downloaded files", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.remove(target.infoHash, deleteFiles)
                        removeTarget = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (deleteFiles) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    ),
                    shape = RoundedCornerShape(10.dp)
                ) { Text(if (deleteFiles) "Delete & remove" else "Remove") }
            },
            dismissButton = {
                TextButton(onClick = { removeTarget = null }) { Text("Cancel") }
            }
        )
    }

    editFilesTarget?.let { target ->
        AndroidEditTorrentFilesDialog(
            torrent = target,
            loadFiles = { viewModel.getTorrentFiles(target.infoHash) },
            onDismiss = { editFilesTarget = null },
            onSave = { selectedSet ->
                scope.launch {
                    viewModel.updateFileSelection(target.infoHash, selectedSet)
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

    diagTargetHash?.let { targetHash ->
        var diag by remember(targetHash) { mutableStateOf<TorrentDiagnostics?>(null) }
        LaunchedEffect(targetHash) {
            while (true) {
                diag = viewModel.getDiagnostics(targetHash)
                kotlinx.coroutines.delay(1500L)
            }
        }
        Dialog(onDismissRequest = { diagTargetHash = null }) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth().heightIn(max = 620.dp)
            ) {
                val d = diag
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            item {
                                Text("State: ${d.state} · Flags: ${d.flagsSummary}", style = MaterialTheme.typography.bodySmall)
                                Text("Session: running=${d.sessionRunning}, paused=${d.sessionPaused}", style = MaterialTheme.typography.bodySmall)
                                Text(
                                    "Network: wifiOnly=${d.wifiOnlySetting}, onWifi=${d.onWifi}, waiting=${d.waitingForWifi}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (d.waitingForWifi) Color(0xFFFBBF24) else MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    "Storage: allFiles=${d.allFilesAccess}, writable=${d.savePathWritable}\nPath: ${d.savePath}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (!d.savePathWritable) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    "Error: ${d.errorText}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (d.errorText != "None") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    "Listen Port: ${d.listenPortSetting} · Endpoints (${d.listenEndpoints.size}): ${d.listenEndpoints.take(3).joinToString(", ").ifBlank { "none" }}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    "DHT: running=${d.dhtRunning}, nodes=${d.dhtNodes} · Seeds ${d.seeds} (${d.listSeeds}) · Peers ${d.peers} (${d.listPeers})",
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
                            items(d.filePriorities.take(12)) { fp ->
                                Text(
                                    "#${fp.index} [${fp.priorityValue}:${fp.priorityName}] ${File(fp.path).name}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (fp.priorityValue == 0) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
                                )
                            }
                            item {
                                Spacer(Modifier.height(4.dp))
                                Text("Recent Logs (${d.recentLogs.size})", style = MaterialTheme.typography.titleSmall)
                            }
                            items(d.recentLogs.takeLast(25)) { line ->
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
                                viewModel.forceReannounce(targetHash)
                                scope.launch { snackbarHostState.showSnackbar("Re-announced to trackers & DHT") }
                            },
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("Reannounce", style = MaterialTheme.typography.labelMedium)
                        }
                        Button(
                            enabled = d != null,
                            onClick = {
                                val report = d?.formatReport() ?: return@Button
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(android.content.ClipData.newPlainText("Kino Torrent Diagnostics", report))
                                scope.launch { snackbarHostState.showSnackbar("Diagnostics & logs copied") }
                            },
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Copy logs", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AndroidSessionStatsStrip(
    stats: TorrentSessionStats,
    modifier: Modifier = Modifier
) {
    val portColor = when (stats.portReachable) {
        true -> Color(0xFF34D399)
        false -> Color(0xFFFBBF24)
        null -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val portLabel = when (stats.portReachable) {
        true -> "Port ${stats.listenPort}: Reachable"
        false -> "Port ${stats.listenPort}: Not reachable"
        null -> "Port ${stats.listenPort}: Checking"
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "↓ ${TorrentFormatters.formatSpeed(stats.totalDownloadRateBps)}  ·  ↑ ${TorrentFormatters.formatSpeed(stats.totalUploadRateBps)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    "Seeds ${stats.totalSeeds} · Peers ${stats.totalPeers}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "DHT ${stats.dhtNodes} nodes",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    portLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = portColor,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AndroidTorrentCard(
    item: TorrentItemUi,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRemove: () -> Unit,
    onDiagnostics: () -> Unit,
    onEditFiles: () -> Unit,
    onWatchNow: () -> Unit,
    onToggleSequential: (Boolean) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (item.hasDangerousFiles || item.state == TorrentState.ERROR) MaterialTheme.colorScheme.error.copy(alpha = 0.6f)
            else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(item.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val badgeColor = when (item.state) {
                            TorrentState.DOWNLOADING -> MaterialTheme.colorScheme.primary
                            TorrentState.SEEDING, TorrentState.COMPLETED -> Color(0xFF10B981)
                            TorrentState.ERROR -> MaterialTheme.colorScheme.error
                            TorrentState.FETCHING_METADATA, TorrentState.CHECKING -> Color(0xFFFBBF24)
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Surface(shape = RoundedCornerShape(6.dp), color = badgeColor.copy(alpha = 0.16f)) {
                            Text(
                                item.state.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = badgeColor,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                        Text(
                            String.format(Locale.US, "%.1f%%", item.progress * 100f),
                            style = MaterialTheme.typography.labelMedium
                        )
                        if (item.totalFileCount > 1 && item.selectedFileCount in 1 until item.totalFileCount) {
                            Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                                Text(
                                    "${item.selectedFileCount}/${item.totalFileCount} files",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        if (item.autoSortStatus == AutoSortStatus.UNSORTED) {
                            Text("_Unsorted", style = MaterialTheme.typography.labelSmall, color = Color(0xFFFBBF24))
                        } else if (item.autoSortStatus == AutoSortStatus.SORTED) {
                            Text("Sorted", style = MaterialTheme.typography.labelSmall, color = Color(0xFF34D399))
                        }
                    }
                }

                val isPaused = item.state == TorrentState.PAUSED || item.state == TorrentState.COMPLETED
                IconButton(onClick = if (isPaused) onResume else onPause) {
                    Icon(if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, contentDescription = if (isPaused) "Resume" else "Pause")
                }
                if (item.totalFileCount > 0) {
                    IconButton(onClick = onEditFiles) {
                        Icon(Icons.Rounded.Checklist, contentDescription = "Select files", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                IconButton(onClick = onDiagnostics) {
                    Icon(Icons.Rounded.Info, contentDescription = "Diagnostics", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = onRemove) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            AnimatedProgressBar(progress = item.progress, height = 4.dp)

            val remainingLabel = if (item.remainingBytes > 0L) " · Left ${TorrentFormatters.formatBytes(item.remainingBytes)}" else ""
            Text(
                "${TorrentFormatters.formatBytes(item.downloadedBytes)} / ${TorrentFormatters.formatBytes(item.totalBytes)}$remainingLabel · ↓ ${TorrentFormatters.formatSpeed(item.downloadRateBps)} · ETA ${TorrentFormatters.formatEta(item.etaSeconds)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                "Seeds ${item.seeds} · Peers ${item.peers} · ↑ ${TorrentFormatters.formatSpeed(item.uploadRateBps)} · Ratio ${String.format(Locale.US, "%.2f", item.shareRatio)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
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
                        Icon(
                            Icons.Rounded.Stream,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                )
                if (item.canWatchNow) {
                    Button(
                        onClick = onWatchNow,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 38.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Watch now", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            if (!item.errorMessage.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(modifier = Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                        Text(
                            item.errorMessage,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            if (item.hasDangerousFiles) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(modifier = Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                        Text(
                            "Executable files found (${item.dangerousFileNames.joinToString(", ")}). Never auto-run untrusted files.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AndroidAddTorrentDialog(
    preview: TorrentAddPreview,
    onDismiss: () -> Unit,
    onConfirm: (selectedIndices: Set<Int>, dest: String, autoSort: Boolean, sequential: Boolean) -> Unit
) {
    var destination by remember(preview) { mutableStateOf(preview.suggestedDestination) }
    var autoSort by remember(preview) { mutableStateOf(preview.autoSort) }
    var sequential by remember(preview) { mutableStateOf(preview.sequential) }
    val selected = remember(preview) {
        mutableStateMapOf<Int, Boolean>().apply {
            preview.files.forEach { put(it.index, !it.isDangerous) }
        }
    }
    val selectedCount = preview.files.count { selected[it.index] == true }
    val selectedSize = preview.files.filter { selected[it.index] == true }.sumOf { it.sizeBytes }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .padding(horizontal = 20.dp)
                .fillMaxWidth()
                .widthIn(max = 560.dp)
                .heightIn(max = 640.dp)
        ) {
            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Add torrent", style = MaterialTheme.typography.titleLarge)
                Text(preview.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    if (preview.totalSizeBytes > 0L) {
                        "Selected ${TorrentFormatters.formatBytes(selectedSize)} ($selectedCount/${preview.files.size} files) · Torrent total ${TorrentFormatters.formatBytes(preview.totalSizeBytes)}"
                    } else {
                        "Metadata pending — files will appear once connected to peers"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (preview.dangerousFiles.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(modifier = Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Rounded.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                            Text(
                                "${preview.dangerousFiles.size} executable file(s) detected and unchecked by default.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = destination,
                    onValueChange = { destination = it },
                    label = { Text("Save folder") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                if (preview.files.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Files", style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { preview.files.forEach { selected[it.index] = true } }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("All") }
                            TextButton(onClick = { preview.files.forEach { selected[it.index] = it.isVideo } }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Videos") }
                            TextButton(onClick = { preview.files.forEach { selected[it.index] = false } }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("None") }
                        }
                    }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                    ) {
                        items(preview.files, key = { it.index }) { f ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selected[f.index] = !(selected[f.index] ?: true) }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(checked = selected[f.index] ?: true, onCheckedChange = { selected[f.index] = it })
                                Column(modifier = Modifier.weight(1f).padding(start = 6.dp)) {
                                    Text(
                                        File(f.path).name,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (f.isDangerous) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        TorrentFormatters.formatBytes(f.sizeBytes),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Auto-sort into library", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = autoSort, onCheckedChange = { autoSort = it })
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Download in sequence", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = sequential, onCheckedChange = { sequential = it })
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        enabled = preview.files.isEmpty() || selected.values.any { it },
                        onClick = { onConfirm(selected.filterValues { it }.keys, destination, autoSort, sequential) },
                        shape = RoundedCornerShape(10.dp)
                    ) { Text("Download", fontWeight = FontWeight.SemiBold) }
                }
            }
        }
    }
}

@Composable
private fun AndroidEditTorrentFilesDialog(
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

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .padding(horizontal = 20.dp)
                .fillMaxWidth()
                .widthIn(max = 560.dp)
                .heightIn(max = 620.dp)
        ) {
            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Select files", style = MaterialTheme.typography.titleLarge)
                Text(torrent.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (files == null) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    Text(
                        "Selected ${TorrentFormatters.formatBytes(selectedSize)} ($selectedCount/${currentFiles.size} files)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = { currentFiles.forEach { selected[it.index] = true } }) { Text("All") }
                        TextButton(onClick = { currentFiles.forEach { selected[it.index] = it.isVideo } }) { Text("Videos") }
                        TextButton(onClick = { currentFiles.forEach { selected[it.index] = false } }) { Text("None") }
                    }
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                    ) {
                        items(currentFiles, key = { it.index }) { f ->
                            val isChecked = selected[f.index] ?: f.selected
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selected[f.index] = !isChecked }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(checked = isChecked, onCheckedChange = { selected[f.index] = it })
                                Column(modifier = Modifier.weight(1f).padding(start = 6.dp)) {
                                    Text(
                                        File(f.path).name,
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
                        shape = RoundedCornerShape(10.dp)
                    ) { Text("Apply") }
                }
            }
        }
    }
}

internal fun isBatteryOptimizationIgnored(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
    return runCatching { pm.isIgnoringBatteryOptimizations(context.packageName) }.getOrDefault(true)
}

@SuppressLint("BatteryLife")
internal fun launchBatteryExemptionRequest(
    context: Context,
    launcher: androidx.activity.result.ActivityResultLauncher<Intent>
) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
    val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
        data = Uri.parse("package:${context.packageName}")
    }
    runCatching {
        launcher.launch(direct)
    }.onFailure {
        runCatching {
            launcher.launch(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }
}
