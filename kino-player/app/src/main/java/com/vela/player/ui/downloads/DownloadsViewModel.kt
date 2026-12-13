package com.vela.player.ui.downloads

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vela.player.data.torrent.AndroidTorrentEngine
import com.vela.player.data.torrent.TorrentAddPreview
import com.vela.player.data.torrent.TorrentItemUi
import com.vela.player.data.torrent.TorrentSessionStats
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

@HiltViewModel
class DownloadsViewModel @Inject constructor(
    private val engine: AndroidTorrentEngine
) : ViewModel() {

    val torrents: StateFlow<List<TorrentItemUi>> = engine.torrents
    val stats: StateFlow<TorrentSessionStats> = engine.stats
    val statusBanner: StateFlow<String?> = engine.statusBanner

    private val _isInspecting = MutableStateFlow(false)
    val isInspecting: StateFlow<Boolean> = _isInspecting.asStateFlow()

    private val _activePreview = MutableStateFlow<TorrentAddPreview?>(null)
    val activePreview: StateFlow<TorrentAddPreview?> = _activePreview.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    init {
        engine.ensureStartedAsync()
    }

    fun inspectMagnet(magnet: String) {
        if (magnet.isBlank()) return
        viewModelScope.launch {
            _isInspecting.value = true
            _errorMessage.value = null
            engine.inspectMagnet(magnet)
                .onSuccess { _activePreview.value = it }
                .onFailure { _errorMessage.value = it.message ?: "Failed to read magnet link." }
            _isInspecting.value = false
        }
    }

    fun inspectTorrentUri(uri: Uri) {
        viewModelScope.launch {
            _isInspecting.value = true
            _errorMessage.value = null
            engine.inspectTorrentUri(uri)
                .onSuccess { _activePreview.value = it }
                .onFailure { _errorMessage.value = it.message ?: "Failed to open .torrent file." }
            _isInspecting.value = false
        }
    }

    fun dismissPreview() {
        _activePreview.value = null
    }

    fun startDownload(
        preview: TorrentAddPreview,
        selectedIndices: Set<Int>,
        destinationPath: String,
        autoSort: Boolean,
        sequential: Boolean
    ) {
        viewModelScope.launch {
            _activePreview.value = null
            engine.startDownload(
                preview = preview,
                selectedFileIndices = selectedIndices,
                destinationDir = File(destinationPath),
                autoSort = autoSort,
                sequential = sequential
            ).onFailure {
                _errorMessage.value = it.message ?: "Failed to start download."
            }
        }
    }

    fun pause(infoHash: String) = engine.pause(infoHash)
    fun resume(infoHash: String) = engine.resume(infoHash)
    fun remove(infoHash: String, deleteFiles: Boolean) = engine.remove(infoHash, deleteFiles)
    fun enableSequentialForWatch(infoHash: String) = engine.enableSequentialForWatch(infoHash)
    fun setSequential(infoHash: String, enabled: Boolean) = engine.setSequential(infoHash, enabled)
    fun forceReannounce(infoHash: String) = engine.forceReannounce(infoHash)
    fun setWifiOnly(enabled: Boolean) {
        viewModelScope.launch { engine.setWifiOnly(enabled) }
    }
    suspend fun getDiagnostics(infoHash: String): com.vela.player.data.torrent.TorrentDiagnostics =
        engine.getDiagnostics(infoHash)
    suspend fun getTorrentFiles(infoHash: String): List<com.vela.player.data.torrent.TorrentFileItem> =
        engine.getTorrentFiles(infoHash)
    suspend fun updateFileSelection(infoHash: String, selectedIndices: Set<Int>): Result<Unit> =
        engine.updateFileSelection(infoHash, selectedIndices)
    fun clearError() { _errorMessage.value = null }
    fun clearBanner() = engine.clearStatusBanner()
}
