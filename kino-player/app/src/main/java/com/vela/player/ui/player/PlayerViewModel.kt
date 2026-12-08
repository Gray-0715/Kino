package com.vela.player.ui.player

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.OptIn
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.vela.player.playback.TrackKey
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import com.vela.player.data.local.entity.MediaItemEntity
import com.vela.player.data.preferences.GestureSettings
import com.vela.player.data.preferences.SubtitleStyleSettings
import com.vela.player.data.preferences.UserPreferencesRepository
import com.vela.player.data.preferences.UserSettings
import com.vela.player.data.repository.LibraryRepository
import com.vela.player.data.scanner.ExternalSubtitleFile
import com.vela.player.data.scanner.LibraryScanner
import com.vela.player.data.scanner.SubtitleLocator
import com.vela.player.domain.logic.ResumePolicy
import com.vela.player.domain.model.ChapterMarker
import com.vela.player.domain.model.EpisodeUiModel
import com.vela.player.playback.SubtitleOffsetHelper
import com.vela.player.playback.VelaPlaybackService
import com.vela.player.playback.VelaPlayerManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.anilbeesetti.nextlib.mediainfo.MediaInfoBuilder
import io.github.anilbeesetti.nextlib.mediainfo.MediaThumbnailRetriever
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import javax.inject.Inject

enum class AspectMode(val label: String) {
    FIT("Fit"),
    FILL("Fill"),
    ZOOM("Zoom"),
    RATIO_16_9("16:9"),
    RATIO_4_3("4:3");

    fun next(): AspectMode {
        val entries = AspectMode.entries
        return entries[(ordinal + 1) % entries.size]
    }
}

data class TrackOption(
    val id: String,
    val label: String,
    val language: String?,
    val isSelected: Boolean,
    val isExternal: Boolean = false,
    val groupIndex: Int = -1,
    val trackIndex: Int = -1
)

data class VideoTechInfo(
    val fileName: String = "",
    val filePath: String = "",
    val resolution: String = "",
    val videoCodec: String = "",
    val audioCodec: String = "",
    val frameRate: String = "",
    val decoderMode: String = "Auto"
)

data class PlayerUiState(
    val media: MediaItemEntity? = null,
    val titleHeader: String = "",
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = true,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val aspectMode: AspectMode = AspectMode.FIT,
    val zoomScale: Float = 1.0f,
    val isLocked: Boolean = false,
    val isOrientationLocked: Boolean = false,
    val showRemainingTime: Boolean = false,
    val audioTracks: List<TrackOption> = emptyList(),
    val subtitleTracks: List<TrackOption> = emptyList(),
    val subtitlesEnabled: Boolean = true,
    val hasAddedSubtitle: Boolean = false,
    val subtitleOffsetMs: Long = 0L,
    val audioDelayMs: Long = 0L,
    val volumeBoostPercent: Int = 100,
    val chapters: List<ChapterMarker> = emptyList(),
    val previousEpisode: MediaItemEntity? = null,
    val nextEpisode: MediaItemEntity? = null,
    val seriesEpisodes: List<EpisodeUiModel> = emptyList(),
    val nextEpisodeCountdownSec: Int? = null,
    val scrubPreviewBitmap: Bitmap? = null,
    val playbackError: String? = null,
    val isSoftwareDecoding: Boolean = false,
    val isLooping: Boolean = false,
    val nightModeAudio: Boolean = false,
    val techInfo: VideoTechInfo = VideoTechInfo(),
    val subtitleStyle: SubtitleStyleSettings = SubtitleStyleSettings(),
    val gestures: GestureSettings = GestureSettings(),
    val autoEnterPipOnHome: Boolean = true,
    val toastMessage: String? = null,
    val playerRevision: Int = 0
)

@OptIn(UnstableApi::class)
@HiltViewModel
class PlayerViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    val playerManager: VelaPlayerManager,
    private val repository: LibraryRepository,
    private val scanner: LibraryScanner,
    private val savedState: androidx.lifecycle.SavedStateHandle,
    private val preferencesRepository: UserPreferencesRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null
    private var backgrounded = false
    private var entryHandled = false
    private var positionTickerJob: Job? = null
    private var nextCountdownJob: Job? = null
    private var scrubJob: Job? = null
    private var episodesObserverJob: Job? = null

    private var activeExternalSubtitles: List<ExternalSubtitleFile> = emptyList()
    private var audioPreference: String? = null
    private var subtitlePreference: String? = null
    private var addedTrackId: String? = null
    private var subtitleLoad: Job? = null
    private var currentTrackGroups: List<Tracks.Group> = emptyList()
    private val previewDispatcher = Dispatchers.IO.limitedParallelism(1)
    private var chaptersJob: Job? = null
    private var scrubRetriever: MediaThumbnailRetriever? = null
    private var currentSettings: UserSettings = UserSettings()

    private val skipChapterRegex = Regex(
        """(?i)\b(opening|op|intro|recap|ending|ed|outro|credits|preview)\b"""
    )

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _uiState.update { it.copy(isPlaying = isPlaying) }
            if (isPlaying && !backgrounded) {
                startPositionTicker()
            } else {
                positionTickerJob?.cancel()
                positionTickerJob = null
                syncPositionSnapshot()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val buffering = playbackState == Player.STATE_BUFFERING
            val dur = playerManager.exoPlayer.duration.takeIf { it > 0L && it != C.TIME_UNSET }
                ?: _uiState.value.durationMs
            _uiState.update {
                it.copy(
                    isBuffering = buffering,
                    durationMs = dur,
                    playbackError = if (playbackState == Player.STATE_READY) null else it.playbackError
                )
            }
            if (playbackState == Player.STATE_READY) {
                syncPositionSnapshot()
            }
            if (playbackState == Player.STATE_ENDED) {
                positionTickerJob?.cancel()
                positionTickerJob = null
                handlePlaybackEnded()
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            currentTrackGroups = tracks.groups
            refreshTrackLists(tracks)
            updateTechInfoFromTracks(tracks)
            if (tracks.groups.isNotEmpty()) applyPreferredTracks()
        }

        override fun onPlayerError(error: PlaybackException) {
            val reason = buildFriendlyError(error)
            _uiState.update {
                it.copy(
                    isBuffering = false,
                    isPlaying = false,
                    playbackError = reason
                )
            }
        }
    }

    init {
        viewModelScope.launch {
            preferencesRepository.settingsFlow.collect { settings ->
                val prevAss = currentSettings.subtitleStyle.useOriginalAssStyling
                currentSettings = settings
                _uiState.update {
                    it.copy(
                        subtitleStyle = settings.subtitleStyle,
                        gestures = settings.gestures,
                        autoEnterPipOnHome = settings.autoEnterPipOnHome
                    )
                }
                if (prevAss != settings.subtitleStyle.useOriginalAssStyling && _uiState.value.media != null) {
                    val p = playerManager.ensurePlayer(settings.subtitleStyle.useOriginalAssStyling)
                    attachListener(p)
                    _uiState.update { it.copy(playerRevision = it.playerRevision + 1) }
                }
            }
        }
    }

    // A restored route can still point at E01 after autoplay has advanced to E02.
    fun openEntry(fingerprint: String?, uri: Uri?, restart: Boolean) {
        if (entryHandled) return
        entryHandled = true
        val restored = savedState.get<String>("playingItem")
        when {
            restored != null -> loadByFingerprint(restored)
            uri != null -> loadMedia(false) { scanner.resolveOrCreateAdHocMedia(uri) }
            fingerprint != null -> loadByFingerprint(fingerprint, restart)
        }
    }

    fun loadByFingerprint(fingerprint: String, startFromBeginning: Boolean = false) {
        if (_uiState.value.media?.fingerprint == fingerprint && !startFromBeginning &&
            _uiState.value.playbackError == null && loadJob?.isActive != true) return
        loadMedia(startFromBeginning) { repository.getMediaByFingerprint(fingerprint) }
    }

    private fun loadMedia(restart: Boolean, resolve: suspend () -> MediaItemEntity?) {
        loadJob?.cancel()
        cancelNextEpisodeCountdown()
        positionTickerJob?.cancel()
        playerManager.owner = playerListener
        if (playerManager.currentFingerprint != null) {
            captureLastStoppedFrame()
            playerManager.exoPlayer.pause()
            playerManager.persistProgressAsync(recordHistory = true)
        }
        _uiState.update { it.copy(isPlaying = false, isBuffering = true, playbackError = null, media = null) }
        loadJob = viewModelScope.launch {
            try {
                playerManager.awaitProgress()
                val media = requireNotNull(resolve())
                if (playerManager.owner !== playerListener) return@launch
                startPlaybackForMedia(media, restart)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(isBuffering = false,
                    playbackError = "Couldn't open this video. Check that the download is complete and Kino can access its folder.") }
            }
        }
    }

    private suspend fun startPlaybackForMedia(media: MediaItemEntity, startFromBeginning: Boolean) {
        cancelNextEpisodeCountdown()
        subtitleLoad?.cancel()
        currentSettings = preferencesRepository.settingsFlow.first()

        playerManager.awaitTrackPreferences()
        val progress = repository.getProgress(media.fingerprint)
        val seriesPref = media.seriesId?.let { repository.getSeriesPreferences(it) }
        val prevEp = repository.getPreviousEpisode(media.fingerprint)
        val nextEp = repository.getNextEpisode(media.fingerprint)

        // Observe series episodes for the Episodes Drawer
        episodesObserverJob?.cancel()
        if (media.seriesId != null) {
            episodesObserverJob = viewModelScope.launch {
                repository.observeSeriesDetail(media.seriesId).collect { detail ->
                    _uiState.update { it.copy(seriesEpisodes = detail?.allEpisodes.orEmpty()) }
                }
            }
        } else {
            _uiState.update { it.copy(seriesEpisodes = emptyList()) }
        }

        val resumePosMs = if (startFromBeginning) {
            0L
        } else {
            ResumePolicy.computeResumePositionMs(
                savedPositionMs = progress?.positionMs ?: 0L,
                durationMs = progress?.durationMs?.takeIf { it > 0L } ?: media.durationMs,
                rewindSeconds = currentSettings.resumeRewindSeconds,
                isWatched = progress?.isWatched ?: false
            )
        }

        val effectiveSubOffset = progress?.subtitleOffsetMs
            ?: seriesPref?.defaultSubtitleOffsetMs
            ?: 0L
        val effectiveAudioDelay = progress?.audioDelayMs ?: 0L

        // Discover external subtitles + ensure UTF-8 encoding
        val externalSubs = withContext(Dispatchers.IO) {
            val found = SubtitleLocator.findSidecarSubtitles(media.filePath, media.season, media.episode)
                .ifEmpty { SubtitleLocator.treeSidecars(context, Uri.parse(media.uri), media.fileName) }
            val manual = progress?.externalSubtitleUri?.let {
                val uri = Uri.parse(it)
                val name = SubtitleLocator.resolveDisplayName(context, uri)
                SubtitleLocator.describe(uri, name, media.fileName.substringBeforeLast('.')).copy(manual = true)
            }
            (listOfNotNull(manual) + found).distinctBy { it.uri }.mapNotNull { sub ->
                SubtitleLocator.ensureUtf8CachedUri(context, sub.uri, sub.fileName)?.let { sub.copy(uri = it) }
            }.distinctBy { it.uri }
        }
        if (playerManager.owner !== playerListener) return
        val player = playerManager.ensurePlayer(
            useAssStyling = currentSettings.subtitleStyle.useOriginalAssStyling,
            resetSoftwareFallback = true
        )
        attachListener(player)
        runCatching { context.startService(Intent(context, VelaPlaybackService::class.java)) }
        savedState["playingItem"] = media.fingerprint
        activeExternalSubtitles = externalSubs
        audioPreference = seriesPref?.preferredAudioLanguage ?: currentSettings.preferredAudioLanguage
        subtitlePreference = when {
            seriesPref?.subtitlesDisabled == true -> "off"
            else -> seriesPref?.preferredSubtitleLanguage ?: currentSettings.preferredSubtitleLanguage
        }
        addedTrackId = if (externalSubs.firstOrNull()?.manual == true &&
            seriesPref?.preferredSubtitleLanguage == null && seriesPref?.subtitlesDisabled != true
        ) "ext_sub_0" else null
        if (addedTrackId != null) subtitlePreference = null
        if (progress?.externalSubtitleUri != null && externalSubs.none { it.manual }) {
            showToast("Saved subtitle is unavailable. Add it again or remove it.")
        }

        val headerTitle = buildPlayerHeaderTitle(media)
        _uiState.update {
            it.copy(
                media = media,
                titleHeader = headerTitle,
                isBuffering = true,
                positionMs = resumePosMs,
                durationMs = media.durationMs,
                subtitleOffsetMs = effectiveSubOffset,
                hasAddedSubtitle = progress?.externalSubtitleUri != null,
                audioTracks = emptyList(),
                subtitleTracks = emptyList(),
                volumeBoostPercent = playerManager.audioProcessor.getVolumeBoostPercent(),
                nightModeAudio = playerManager.audioProcessor.isNightModeEnabled(),
                audioDelayMs = effectiveAudioDelay,
                previousEpisode = prevEp,
                nextEpisode = nextEp,
                chapters = emptyList(),
                playbackError = null,
                isSoftwareDecoding = playerManager.isSoftwareVideoForced,
                isLooping = false,
                techInfo = VideoTechInfo(
                    fileName = media.fileName,
                    filePath = media.filePath ?: media.uri,
                    resolution = if (media.width > 0 && media.height > 0) "${media.width}×${media.height}" else "",
                    videoCodec = media.videoCodec ?: "",
                    audioCodec = media.audioCodec ?: "",
                    decoderMode = if (playerManager.isSoftwareVideoForced) "Software (FFmpeg)" else "Auto"
                ),
                playerRevision = it.playerRevision + 1
            )
        }

        playerManager.setCurrentMediaFingerprint(media.fingerprint)
        playerManager.setSubtitleDelayMs(effectiveSubOffset)
        playerManager.setAudioDelayMs(effectiveAudioDelay)
        playerManager.setRepeatLoop(false)

        val mediaItem = buildMediaItem(media, headerTitle, externalSubs)
        player.setMediaItem(mediaItem, resumePosMs)
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, subtitlePreference == "off")
            .build()
        player.prepare()
        player.playWhenReady = !backgrounded

        if (!backgrounded) startPositionTicker()
        loadChaptersAndScrubRetriever(media)
    }

    private fun buildMediaItem(
        media: MediaItemEntity,
        headerTitle: String,
        externalSubs: List<ExternalSubtitleFile>
    ): MediaItem {
        val subConfigs = externalSubs.mapIndexed { idx, sub ->
            MediaItem.SubtitleConfiguration.Builder(sub.uri)
                .setId("ext_sub_$idx")
                .setMimeType(sub.mimeType)
                .setLanguage(sub.languageCode)
                .setLabel("${sub.label} (External)")
                .build()
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(headerTitle)
            .setArtist(media.seriesTitle)
            .build()

        return MediaItem.Builder()
            .setMediaId(media.fingerprint)
            .setUri(Uri.parse(media.uri))
            .setMediaMetadata(metadata)
            .setSubtitleConfigurations(subConfigs)
            .build()
    }

    private fun loadChaptersAndScrubRetriever(media: MediaItemEntity) {
        chaptersJob?.cancel()
        clearScrubPreview()
        chaptersJob = viewModelScope.launch(previewDispatcher) {
            runCatching { scrubRetriever?.release() }
            scrubRetriever = null

            // Load embedded chapters using NextLib MediaInfoBuilder
            val extractedChapters = runCatching {
                val builder = MediaInfoBuilder()
                if (!media.filePath.isNullOrBlank() && File(media.filePath).exists()) {
                    builder.from(media.filePath)
                } else {
                    builder.from(context, Uri.parse(media.uri))
                }
                val info = builder.build()
                if (info != null) {
                    try {
                        info.chapters.map { ch ->
                            val title = ch.title.orEmpty().ifBlank { "Chapter ${ch.index + 1}" }
                            ChapterMarker(
                                title = title,
                                startMs = ch.start,
                                endMs = ch.end,
                                isSkippableIntroOrOutro = skipChapterRegex.containsMatchIn(title)
                            )
                        }
                    } finally {
                        info.release()
                    }
                } else emptyList()
            }.getOrDefault(emptyList())

            if (!isActive) return@launch
            _uiState.update { if (it.media == media) it.copy(chapters = extractedChapters) else it }

            // Prepare scrub thumbnail retriever lazily
            runCatching {
                val retriever = MediaThumbnailRetriever()
                scrubRetriever = retriever
                if (!media.filePath.isNullOrBlank() && File(media.filePath).exists()) {
                    retriever.setDataSource(media.filePath)
                } else {
                    retriever.setDataSource(context, Uri.parse(media.uri))
                }
            }.onFailure {
                runCatching { scrubRetriever?.release() }
                scrubRetriever = null
            }
        }
    }

    fun requestScrubPreview(positionMs: Long) {
        scrubJob?.cancel()
        scrubJob = viewModelScope.launch(previewDispatcher) {
            delay(90L) // Throttle to stay butter-smooth while dragging
            val bmp = runCatching {
                scrubRetriever?.getFrameAtTime(positionMs.coerceAtLeast(0L) * 1_000L)
            }.getOrNull()
            if (isActive && bmp != null) {
                _uiState.update { it.copy(scrubPreviewBitmap = bmp) }
            }
        }
    }

    fun clearScrubPreview() {
        scrubJob?.cancel()
        _uiState.update { it.copy(scrubPreviewBitmap = null) }
    }

    fun togglePlayPause() {
        val p = playerManager.exoPlayer
        cancelNextEpisodeCountdown()
        if (p.playWhenReady && p.playbackState != Player.STATE_ENDED) {
            captureLastStoppedFrame()
            p.pause()
            playerManager.persistProgressAsync()
        } else {
            if (p.playbackState == Player.STATE_ENDED) {
                p.seekTo(0L)
            }
            p.play()
        }
    }

    fun seekTo(positionMs: Long) {
        cancelNextEpisodeCountdown()
        val dur = _uiState.value.durationMs
        val clamped = if (dur > 0L) positionMs.coerceIn(0L, dur) else positionMs.coerceAtLeast(0L)
        playerManager.exoPlayer.seekTo(clamped)
        _uiState.update { it.copy(positionMs = clamped) }
    }

    fun seekBy(deltaMs: Long) {
        val cur = playerManager.exoPlayer.currentPosition.coerceAtLeast(0L)
        seekTo(cur + deltaMs)
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.25f, 3.0f)
        playerManager.exoPlayer.setPlaybackSpeed(clamped)
        _uiState.update { it.copy(playbackSpeed = clamped) }
    }

    fun setTemporaryHoldSpeed(holding: Boolean) {
        if (holding) {
            playerManager.exoPlayer.setPlaybackSpeed(2.0f)
        } else {
            playerManager.exoPlayer.setPlaybackSpeed(_uiState.value.playbackSpeed)
        }
    }

    fun cycleAspectMode(): AspectMode {
        val next = _uiState.value.aspectMode.next()
        _uiState.update { it.copy(aspectMode = next, zoomScale = 1.0f) }
        return next
    }

    fun setZoomScale(scale: Float) {
        _uiState.update { it.copy(zoomScale = scale.coerceIn(0.75f, 3.0f)) }
    }

    fun toggleTouchLock() {
        _uiState.update { it.copy(isLocked = !it.isLocked) }
    }

    fun toggleOrientationLock() {
        _uiState.update { it.copy(isOrientationLocked = !it.isOrientationLocked) }
    }

    fun toggleRemainingTimeDisplay() {
        _uiState.update { it.copy(showRemainingTime = !it.showRemainingTime) }
    }

    fun selectAudioTrack(option: TrackOption) {
        val keys = trackKeys(_uiState.value.audioTracks)
        val choice = keys[option]?.encode() ?: return
        audioPreference = choice
        applyPreferredTracks()
        _uiState.value.media?.seriesId?.let { id ->
            playerManager.saveTrackPreference { repository.saveSeriesAudioPreference(id, choice) }
        }
    }

    fun selectSubtitleTrack(option: TrackOption?) {
        val choice = if (option == null) "off" else {
            trackKeys(_uiState.value.subtitleTracks)[option]?.encode() ?: return
        }
        addedTrackId = null
        subtitlePreference = choice
        applyPreferredTracks()
        _uiState.value.media?.seriesId?.let { id ->
            playerManager.saveTrackPreference {
                repository.saveSeriesSubtitlePreference(id, choice, disabled = option == null)
            }
        }
    }

    fun addExternalSubtitle(uri: Uri) {
        val media = _uiState.value.media ?: return
        subtitleLoad?.cancel()
        subtitleLoad = viewModelScope.launch {
            val added = withContext(Dispatchers.IO) {
                val name = SubtitleLocator.resolveDisplayName(context, uri)
                if (!SubtitleLocator.isSubtitleFile(name)) return@withContext null
                val cached = SubtitleLocator.ensureUtf8CachedUri(context, uri, name) ?: return@withContext null
                runCatching {
                    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                SubtitleLocator.describe(cached, name, media.fileName.substringBeforeLast('.')).copy(manual = true)
            }
            if (_uiState.value.media?.fingerprint != media.fingerprint) return@launch
            if (added == null) {
                showToast("Choose a readable SRT, VTT, ASS or SSA file up to 16 MB.")
                return@launch
            }
            activeExternalSubtitles = listOf(added) + activeExternalSubtitles.filterNot {
                it.manual || it.uri == added.uri
            }
            val choice = TrackKey(added.languageCode.orEmpty(), added.label, true, added.mimeType, 0, -1).encode()
            subtitlePreference = choice
            addedTrackId = "ext_sub_0"
            playerManager.saveTrackPreference {
                repository.saveEpisodeExternalSubtitle(media.fingerprint, uri.toString())
                media.seriesId?.let { repository.saveSeriesSubtitlePreference(it, choice, disabled = false) }
            }
            reloadSubtitles(media)
        }
    }

    fun removeExternalSubtitle() {
        val media = _uiState.value.media ?: return
        subtitleLoad?.cancel()
        playerManager.saveTrackPreference { repository.saveEpisodeExternalSubtitle(media.fingerprint, null) }
        addedTrackId = null
        activeExternalSubtitles = activeExternalSubtitles.filterNot { it.manual }
        reloadSubtitles(media)
    }

    private fun reloadSubtitles(media: MediaItemEntity) {
        val player = playerManager.exoPlayer
        val item = buildMediaItem(media, _uiState.value.titleHeader, activeExternalSubtitles)
        _uiState.update { it.copy(hasAddedSubtitle = activeExternalSubtitles.any { sub -> sub.manual }) }
        player.setMediaItem(item, player.currentPosition.coerceAtLeast(0L))
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, subtitlePreference == "off")
            .build()
        player.prepare()
    }

    fun nudgeSubtitleOffset(deltaSteps: Int) {
        val media = _uiState.value.media ?: return
        val newOffset = SubtitleOffsetHelper.nudge(_uiState.value.subtitleOffsetMs, deltaSteps)
        playerManager.setSubtitleDelayMs(newOffset)
        _uiState.update { it.copy(subtitleOffsetMs = newOffset) }
        playerManager.saveTrackPreference {
            repository.saveEpisodeSubtitleOffset(media.fingerprint, newOffset)
        }
    }

    fun resetSubtitleOffset() {
        val media = _uiState.value.media ?: return
        playerManager.setSubtitleDelayMs(0L)
        _uiState.update { it.copy(subtitleOffsetMs = 0L) }
        playerManager.saveTrackPreference {
            repository.saveEpisodeSubtitleOffset(media.fingerprint, 0L)
        }
    }

    fun applySubtitleOffsetToSeries() {
        val seriesId = _uiState.value.media?.seriesId ?: return
        val offset = _uiState.value.subtitleOffsetMs
        playerManager.saveTrackPreference {
            repository.applySubtitleOffsetToSeries(seriesId, offset)
            showToast("Applied ${SubtitleOffsetHelper.formatOffset(offset)} to series")
        }
    }

    fun adjustAudioDelay(deltaMs: Long) {
        val media = _uiState.value.media ?: return
        val next = (_uiState.value.audioDelayMs + deltaMs).coerceIn(-2_000L, 2_000L)
        playerManager.setAudioDelayMs(next)
        _uiState.update { it.copy(audioDelayMs = next) }
        playerManager.saveTrackPreference {
            repository.saveEpisodeAudioDelay(media.fingerprint, next)
        }
    }

    fun resetAudioDelay() {
        val media = _uiState.value.media ?: return
        playerManager.setAudioDelayMs(0L)
        _uiState.update { it.copy(audioDelayMs = 0L) }
        playerManager.saveTrackPreference {
            repository.saveEpisodeAudioDelay(media.fingerprint, 0L)
        }
    }

    fun setVolumeBoostPercent(percent: Int) {
        val clamped = percent.coerceIn(100, 200)
        playerManager.setVolumeBoostPercent(clamped)
        _uiState.update { it.copy(volumeBoostPercent = clamped) }
    }

    fun toggleNightModeAudio() {
        val next = !_uiState.value.nightModeAudio
        playerManager.setNightModeEnabled(next)
        _uiState.update { it.copy(nightModeAudio = next) }
        showToast(if (next) "Night mode (Voice clarity): On" else "Night mode: Off")
    }

    fun toggleLoop() {
        val next = !_uiState.value.isLooping
        playerManager.setRepeatLoop(next)
        _uiState.update { it.copy(isLooping = next) }
        showToast(if (next) "Loop video: On" else "Loop video: Off")
    }

    fun updateSubtitleStyle(transform: (SubtitleStyleSettings) -> SubtitleStyleSettings) {
        viewModelScope.launch {
            preferencesRepository.updateSubtitleStyle(transform)
        }
    }

    fun playNextEpisode() {
        val next = _uiState.value.nextEpisode ?: return
        cancelNextEpisodeCountdown()
        loadByFingerprint(next.fingerprint)
    }

    fun playPreviousEpisode() {
        val prev = _uiState.value.previousEpisode ?: return
        cancelNextEpisodeCountdown()
        loadByFingerprint(prev.fingerprint)
    }

    fun cancelNextEpisodeCountdown() {
        nextCountdownJob?.cancel()
        nextCountdownJob = null
        _uiState.update { it.copy(nextEpisodeCountdownSec = null) }
    }

    fun retryWithSoftwareDecoding() {
        val media = _uiState.value.media ?: return
        val item = buildMediaItem(media, _uiState.value.titleHeader, activeExternalSubtitles)
        val rebuilt = playerManager.switchToSoftwareDecoding(
            fallbackItem = item,
            positionMs = _uiState.value.positionMs
        )
        attachListener(rebuilt)
        _uiState.update {
            it.copy(
                playbackError = null,
                isBuffering = true,
                isSoftwareDecoding = true,
                techInfo = it.techInfo.copy(decoderMode = "Software (FFmpeg)"),
                playerRevision = it.playerRevision + 1
            )
        }
    }

    fun switchToHardwareDecoding() {
        val rebuilt = playerManager.switchToHardwareDecoding()
        attachListener(rebuilt)
        _uiState.update {
            it.copy(
                playbackError = null,
                isBuffering = true,
                isSoftwareDecoding = false,
                techInfo = it.techInfo.copy(decoderMode = "Hardware + FFmpeg fallback"),
                playerRevision = it.playerRevision + 1
            )
        }
        showToast("Switched to hardware decoding")
    }

    fun isActiveOwner(): Boolean = playerManager.owner === playerListener

    fun onActivityStarted() {
        backgrounded = false
        if (_uiState.value.media != null && playerManager.exoPlayer.isPlaying) {
            startPositionTicker()
        } else if (_uiState.value.media != null) {
            syncPositionSnapshot()
        }
    }

    fun onActivityBackgrounded(inPip: Boolean) {
        if (playerManager.owner !== playerListener) return
        backgrounded = !inPip
        if (!inPip) {
            cancelNextEpisodeCountdown()
            positionTickerJob?.cancel()
            if (playerManager.currentFingerprint != null) {
                captureLastStoppedFrame()
                playerManager.exoPlayer.pause()
            }
        }
        playerManager.persistProgressAsync()
    }

    fun onLeavePlayer() {
        loadJob?.cancel()
        cancelNextEpisodeCountdown()
        if (playerManager.owner === playerListener && playerManager.currentFingerprint != null) {
            captureLastStoppedFrame()
            playerManager.exoPlayer.pause()
            playerManager.persistProgressAsync(recordHistory = true)
        }
    }

    private fun captureLastStoppedFrame() {
        val fp = playerManager.currentFingerprint ?: return
        val p = playerManager.exoPlayer
        if (p.playbackState == Player.STATE_ENDED || p.playerError != null) return
        val pos = p.currentPosition.coerceAtLeast(0L)
        val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: _uiState.value.durationMs
        if (pos >= 3_000L) {
            repository.captureResumeThumbnailAsync(fp, pos, dur)
        }
    }

    fun clearToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    private fun showToast(msg: String) {
        _uiState.update { it.copy(toastMessage = msg) }
    }

    private fun handlePlaybackEnded() {
        val next = _uiState.value.nextEpisode
        if (next != null && currentSettings.autoPlayNext && !backgrounded) {
            startNextEpisodeCountdown()
        }
    }

    private fun startNextEpisodeCountdown() {
        nextCountdownJob?.cancel()
        nextCountdownJob = viewModelScope.launch {
            for (sec in 5 downTo 1) {
                _uiState.update { it.copy(nextEpisodeCountdownSec = sec) }
                delay(1_000L)
            }
            playNextEpisode()
        }
    }

    private fun syncPositionSnapshot() {
        val p = playerManager.exoPlayer
        val pos = p.currentPosition.coerceAtLeast(0L)
        val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: _uiState.value.durationMs
        _uiState.update {
            it.copy(
                positionMs = pos,
                durationMs = dur
            )
        }
    }

    private fun startPositionTicker() {
        positionTickerJob?.cancel()
        positionTickerJob = viewModelScope.launch {
            while (isActive) {
                syncPositionSnapshot()
                if (!playerManager.exoPlayer.isPlaying) break
                delay(250L)
            }
        }
    }

    private fun refreshTrackLists(tracks: Tracks) {
        val audios = mutableListOf<TrackOption>()
        val subs = mutableListOf<TrackOption>()
        var anySubSelected = false

        tracks.groups.forEachIndexed { gIdx, group ->
            when (group.type) {
                C.TRACK_TYPE_AUDIO -> {
                    for (tIdx in 0 until group.length) {
                        val fmt = group.getTrackFormat(tIdx)
                        val selected = group.isTrackSelected(tIdx)
                        audios.add(
                            TrackOption(
                                id = fmt.id ?: "audio_${gIdx}_$tIdx",
                                label = formatAudioTrackLabel(fmt, audios.size + 1),
                                language = fmt.language,
                                isSelected = selected,
                                groupIndex = gIdx,
                                trackIndex = tIdx
                            )
                        )
                    }
                }

                C.TRACK_TYPE_TEXT -> {
                    for (tIdx in 0 until group.length) {
                        val fmt = group.getTrackFormat(tIdx)
                        val selected = group.isTrackSelected(tIdx)
                        if (selected) anySubSelected = true
                        val isExt = fmt.id?.substringAfterLast(':')?.startsWith("ext_sub_") == true ||
                            fmt.label?.contains("(External)") == true
                        subs.add(
                            TrackOption(
                                id = fmt.id ?: "sub_${gIdx}_$tIdx",
                                label = formatSubtitleTrackLabel(fmt, subs.size + 1),
                                language = fmt.language,
                                isSelected = selected,
                                isExternal = isExt,
                                groupIndex = gIdx,
                                trackIndex = tIdx
                            )
                        )
                    }
                }
            }
        }

        val disabled = playerManager.exoPlayer.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        _uiState.update {
            it.copy(
                audioTracks = audios,
                subtitleTracks = subs,
                subtitlesEnabled = !disabled && anySubSelected
            )
        }
    }

    private fun trackKeys(options: List<TrackOption>): Map<TrackOption, TrackKey> {
        val counts = mutableMapOf<TrackKey, Int>()
        return options.associateWith { option ->
            val format = currentTrackGroups[option.groupIndex].getTrackFormat(option.trackIndex)
            val key = TrackKey(
                format.language.orEmpty(), format.label.orEmpty().removeSuffix(" (External)"),
                option.isExternal, format.codecs ?: format.sampleMimeType.orEmpty(), format.roleFlags,
                format.channelCount
            )
            val index = counts[key] ?: 0
            counts[key] = index + 1
            key.copy(occurrence = index)
        }
    }

    private fun applyPreferredTracks() {
        val player = playerManager.exoPlayer
        val original = player.trackSelectionParameters
        val builder = original.buildUpon()
        fun apply(options: List<TrackOption>, preference: String?, id: String? = null) {
            val selected = options.firstOrNull { it.id.substringAfterLast(':') == id }
                ?: TrackKey.match(trackKeys(options).values.toList(), preference)?.let { options[it] }
                ?: return
            val group = currentTrackGroups[selected.groupIndex]
            builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, selected.trackIndex))
        }

        apply(_uiState.value.audioTracks, audioPreference)
        builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, subtitlePreference == "off")
        if (subtitlePreference == "off") {
            builder.clearOverridesOfType(C.TRACK_TYPE_TEXT)
        } else {
            apply(_uiState.value.subtitleTracks, subtitlePreference, addedTrackId)
        }
        val next = builder.build()
        if (next != original) player.trackSelectionParameters = next
    }

    private fun updateTechInfoFromTracks(tracks: Tracks) {
        var res = _uiState.value.techInfo.resolution
        var vCodec = _uiState.value.techInfo.videoCodec
        var aCodec = _uiState.value.techInfo.audioCodec
        var fps = _uiState.value.techInfo.frameRate

        for (group in tracks.groups) {
            for (i in 0 until group.length) {
                if (!group.isTrackSelected(i)) continue
                val f = group.getTrackFormat(i)
                if (group.type == C.TRACK_TYPE_VIDEO) {
                    if (f.width > 0 && f.height > 0) res = "${f.width}×${f.height}"
                    vCodec = f.sampleMimeType?.substringAfter('/')?.uppercase(Locale.ROOT) ?: vCodec
                    if (f.frameRate > 0f) fps = String.format(Locale.US, "%.2f fps", f.frameRate)
                } else if (group.type == C.TRACK_TYPE_AUDIO) {
                    val ch = if (f.channelCount > 0) " · ${f.channelCount}ch" else ""
                    aCodec = (f.sampleMimeType?.substringAfter('/')?.uppercase(Locale.ROOT) ?: aCodec) + ch
                }
            }
        }
        _uiState.update {
            it.copy(
                techInfo = it.techInfo.copy(
                    resolution = res,
                    videoCodec = vCodec,
                    audioCodec = aCodec,
                    frameRate = fps,
                    decoderMode = if (playerManager.isSoftwareVideoForced) "Software (FFmpeg)" else "Hardware + FFmpeg fallback"
                )
            )
        }
    }

    private fun attachListener(player: Player) {
        player.removeListener(playerListener)
        player.addListener(playerListener)
    }

    private fun buildPlayerHeaderTitle(media: MediaItemEntity): String {
        return if (media.isSeries && media.season != null && media.episode != null) {
            val code = LibraryRepository.formatCompactCode(media.season, media.episode, media.episodeEnd)
            val ep = media.episodeTitle?.takeIf { it.isNotBlank() }
            if (ep != null) "${media.seriesTitle} · $code · $ep" else "${media.seriesTitle} · $code"
        } else {
            media.seriesTitle
        }
    }

    private fun formatAudioTrackLabel(fmt: Format, index: Int): String {
        val langName = readableLanguage(fmt.language)
        val label = fmt.label?.takeIf { it.isNotBlank() && !it.equals(langName, ignoreCase = true) }
        val codec = fmt.sampleMimeType?.substringAfter('/')?.uppercase(Locale.ROOT)?.replace("RAW", "PCM")
        val channels = when (fmt.channelCount) {
            1 -> "Mono"
            2 -> "Stereo"
            6 -> "5.1"
            8 -> "7.1"
            else -> if (fmt.channelCount > 0) "${fmt.channelCount}ch" else null
        }
        val base = when {
            langName != null && label != null -> "$langName ($label)"
            langName != null -> langName
            label != null -> label
            else -> "Audio $index"
        }
        val tech = listOfNotNull(codec, channels).joinToString(" ")
        return if (tech.isNotBlank()) "$base · $tech" else base
    }

    private fun formatSubtitleTrackLabel(fmt: Format, index: Int): String {
        val langName = readableLanguage(fmt.language)
        val rawLabel = fmt.label?.removeSuffix(" (External)")?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            rawLabel != null && langName != null && !rawLabel.startsWith(langName, ignoreCase = true) ->
                "$langName ($rawLabel)"
            rawLabel != null -> rawLabel
            langName != null -> langName
            else -> "Subtitle $index"
        } + when (fmt.codecs ?: fmt.sampleMimeType) {
            "text/x-ssa" -> " · ASS"
            "application/x-subrip" -> " · SRT"
            "text/vtt" -> " · VTT"
            else -> ""
        }
    }

    private fun readableLanguage(code: String?): String? {
        if (code.isNullOrBlank() || code.equals("und", ignoreCase = true)) return null
        val normalized = when (code.lowercase(Locale.ROOT)) {
            "ms", "msa", "may" -> "ms"
            "ja", "jpn" -> "ja"
            "en", "eng" -> "en"
            "zh", "zho", "chi" -> "zh"
            else -> code
        }
        val locale = Locale.forLanguageTag(normalized)
        return locale.getDisplayLanguage(Locale.ENGLISH).takeIf { it.isNotBlank() && !it.equals(code, true) }
            ?: code.uppercase(Locale.ROOT)
    }

    private fun buildFriendlyError(error: PlaybackException): String {
        val msg = error.cause?.message ?: error.message ?: ""
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
                "Video file could not be opened. It may have been moved or permission was revoked."
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
                "Hardware decoder could not play this stream. Try software decoding below."
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ->
                "This file appears damaged or uses an unsupported container format."
            else -> "Playback error (${error.errorCodeName}): ${msg.ifBlank { "Unsupported stream or corrupt file." }}"
        }
    }

    override fun onCleared() {
        positionTickerJob?.cancel()
        nextCountdownJob?.cancel()
        scrubJob?.cancel()
        episodesObserverJob?.cancel()
        if (playerManager.owner === playerListener) {
            onLeavePlayer()
            playerManager.owner = null
            context.stopService(Intent(context, VelaPlaybackService::class.java))
            if (playerManager.session == null) playerManager.stopAndRelease()
        }
        chaptersJob?.cancel()
        // Native frame extraction cannot be interrupted. Release only after it returns.
        kotlinx.coroutines.CoroutineScope(previewDispatcher).launch {
            runCatching { scrubRetriever?.release() }
            scrubRetriever = null
        }
        super.onCleared()
    }
}
