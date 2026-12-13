package com.kino.desktop.playback

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.kino.desktop.data.local.AppPaths
import com.kino.desktop.data.local.MediaItemEntity
import com.kino.desktop.data.preferences.GestureSettings
import com.kino.desktop.data.preferences.SubtitleStyleSettings
import com.kino.desktop.data.preferences.UserPreferencesRepository
import com.kino.desktop.data.preferences.UserSettings
import com.kino.desktop.data.repository.LibraryRepository
import com.kino.desktop.data.scanner.ExternalSubtitleFile
import com.kino.desktop.data.scanner.LibraryScanner
import com.kino.desktop.data.scanner.SubtitleLocator
import com.kino.desktop.data.scanner.ThumbnailGenerator
import com.kino.desktop.domain.logic.ResumePolicy
import com.kino.desktop.domain.model.ChapterMarker
import com.kino.desktop.domain.model.EpisodeUiModel
import com.sun.jna.Pointer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.skia.Image as SkiaImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.imageio.ImageIO

enum class AspectMode(val label: String) {
    FIT("Fit"),
    FILL("Fill"),
    ZOOM("Zoom"),
    RATIO_16_9("16:9"),
    RATIO_4_3("4:3");

    fun next(): AspectMode = entries[(ordinal + 1) % entries.size]
}

data class TrackOption(
    val id: String,
    val mpvId: Int,
    val label: String,
    val language: String?,
    val codec: String,
    val channels: Int,
    val isSelected: Boolean,
    val isExternal: Boolean = false
)

data class VideoTechInfo(
    val fileName: String = "",
    val filePath: String = "",
    val resolution: String = "",
    val videoCodec: String = "",
    val audioCodec: String = "",
    val frameRate: String = "",
    val decoderMode: String = "Hardware (Auto)"
)

data class PlayerUiState(
    val media: MediaItemEntity? = null,
    val titleHeader: String = "",
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val volumePercent: Int = 100,
    val isMuted: Boolean = false,
    val playbackSpeed: Float = 1.0f,
    val aspectMode: AspectMode = AspectMode.FIT,
    val zoomScale: Float = 1.0f,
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
    val scrubPreviewBitmap: ImageBitmap? = null,
    val playbackError: String? = null,
    val isSoftwareDecoding: Boolean = false,
    val isLooping: Boolean = false,
    val rotationDegrees: Int = 0,
    val nightModeAudio: Boolean = false,
    val hasPreviousItem: Boolean = false,
    val hasNextItem: Boolean = false,
    val techInfo: VideoTechInfo = VideoTechInfo(),
    val subtitleStyle: SubtitleStyleSettings = SubtitleStyleSettings(),
    val gestures: GestureSettings = GestureSettings(),
    val toastMessage: String? = null
)

@Serializable
private data class MpvTrackJson(
    val id: Int = 0,
    val type: String = "",
    val title: String? = null,
    val lang: String? = null,
    val codec: String? = null,
    val selected: Boolean = false,
    val external: Boolean = false,
    @SerialName("external-filename") val externalFilename: String? = null,
    @SerialName("demux-channel-count") val channels: Int? = null,
    val default: Boolean = false,
    val forced: Boolean = false
)

@Serializable
private data class MpvChapterJson(
    val title: String? = null,
    val time: Double = 0.0
)

/**
 * Full desktop video playback controller powered by libmpv.
 * Manages hardware decoding + software fallback, track switching + per-series memory,
 * libass styled ASS & external subtitles, volume boost (0-200% soft-limited),
 * ordered 5s + exit progress persistence, last-stopped resume covers, and Up Next.
 */
class MpvPlayerController(
    private val repository: LibraryRepository,
    private val scanner: LibraryScanner,
    private val preferencesRepository: UserPreferencesRepository,
    private val thumbnailGenerator: ThumbnailGenerator,
    private val forceSoftwareRender: Boolean = false,
    private val onSleepInhibitChanged: (Boolean) -> Unit = {},
    private val onTaskbarProgressChanged: (positionMs: Long, durationMs: Long, isPlaying: Boolean) -> Unit = { _, _, _ -> },
    private val onMediaOverlayChanged: (title: String, subtitle: String, isPlaying: Boolean, hasNext: Boolean, hasPrev: Boolean) -> Unit = { _, _, _, _, _ -> }
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mpvExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "kino-mpv-owner").apply { isDaemon = true }
    }
    private val mpvDispatcher = mpvExecutor.asCoroutineDispatcher()
    private val mpvScope = CoroutineScope(SupervisorJob() + mpvDispatcher)
    private val shuttingDown = AtomicBoolean(false)
    private val json = Json { ignoreUnknownKeys = true }
    private val saveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val scrubDispatcher = Dispatchers.IO.limitedParallelism(1)

    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    val lib: LibMpvNative? by lazy { LibMpvNative.loadOrNull() }
    @Volatile
    var mpvHandle: Pointer? = null
        private set
    @Volatile
    var videoRenderer: MpvVideoRenderer? = null
        private set

    private val eventLoopRunning = AtomicBoolean(false)
    @Volatile
    private var eventThread: Thread? = null
    private var renderReady = CompletableDeferred<Unit>()

    private suspend fun <T> withMpv(block: (LibMpvNative, Pointer) -> T): T? {
        if (shuttingDown.get()) return null
        return withContext(mpvDispatcher) {
            if (shuttingDown.get()) return@withContext null
            val native = lib ?: return@withContext null
            val h = mpvHandle ?: return@withContext null
            block(native, h)
        }
    }

    private fun launchMpv(block: (LibMpvNative, Pointer) -> Unit) {
        if (shuttingDown.get()) return
        mpvScope.launch {
            if (shuttingDown.get()) return@launch
            val native = lib ?: return@launch
            val h = mpvHandle ?: return@launch
            block(native, h)
        }
    }

    private data class PlaybackSession(
        val sessionId: Long,
        val fingerprint: String,
        val filePath: String,
        val normalizedPath: String,
        @Volatile var loaded: Boolean = false,
        @Volatile var lastPositionMs: Long = 0L,
        @Volatile var lastDurationMs: Long = 0L,
        @Volatile var eofHandled: Boolean = false
    )

    private val openMutex = Mutex()
    private val openRequestSeq = AtomicLong(0L)
    private val sessionSeq = AtomicLong(0L)
    @Volatile
    private var activeSession: PlaybackSession? = null
    @Volatile
    private var adHocQueue: List<File> = emptyList()
    @Volatile
    private var adHocIndex: Int = -1

    private var positionTickerJob: Job? = null
    private var periodicSaveJob: Job? = null
    private var nextCountdownJob: Job? = null
    private var scrubJob: Job? = null
    private var episodesObserverJob: Job? = null
    private var settingsJob: Job? = null

    private var activeExternalSubtitles: List<ExternalSubtitleFile> = emptyList()
    private var audioPreference: String? = null
    private var subtitlePreference: String? = null
    private var pendingResumePosMs: Long = 0L
    private var tracksAppliedForFile: Boolean = false
    private var currentSettings: UserSettings = preferencesRepository.current()
    private var frameNotify: (() -> Unit)? = null

    private fun normalizePathKey(path: String): String =
        runCatching { File(path).canonicalPath }.getOrElse { File(path).absolutePath }.lowercase(Locale.ROOT)

    private val skipChapterRegex = Regex("""(?i)\b(opening|op|intro|recap|ending|ed|outro|credits|preview)\b""")

    fun attachFrameCallback(onFrame: () -> Unit) {
        frameNotify = onFrame
    }

    suspend fun ensureEngineCreated(): Boolean {
        if (shuttingDown.get()) return false
        return withContext(mpvDispatcher) {
            if (shuttingDown.get()) return@withContext false
            if (mpvHandle != null) return@withContext true
            val native = lib ?: return@withContext false
            val h = native.mpv_create() ?: return@withContext false

            native.mpv_set_option_string(h, "vo", "libmpv")
            native.mpv_set_option_string(h, "hwdec", "auto-copy")
            native.mpv_set_option_string(h, "keep-open", "yes")
            native.mpv_set_option_string(h, "idle", "yes")
            native.mpv_set_option_string(h, "audio-device", "auto")
            native.mpv_set_option_string(h, "volume-max", "200")
            native.mpv_set_option_string(h, "sub-auto", "no") // Kino handles sidecars + UTF-8 detection itself
            native.mpv_set_option_string(h, "sub-ass", "yes")
            native.mpv_set_option_string(h, "deinterlace", "auto")
            native.mpv_set_option_string(h, "tone-mapping", "auto")
            native.mpv_set_option_string(h, "hdr-compute-peak", "yes")
            native.mpv_set_option_string(h, "ytdl", "no")
            native.mpv_set_option_string(h, "config", "no")
            native.mpv_set_option_string(h, "input-default-bindings", "no")
            native.mpv_set_option_string(h, "input-vo-keyboard", "no")
            if (System.getProperty("kino.mute.audio") == "true") {
                native.mpv_set_option_string(h, "mute", "yes")
            }

            if (native.mpv_initialize(h) < 0) {
                native.mpv_terminate_destroy(h)
                return@withContext false
            }
            mpvHandle = h

            native.mpv_observe_property(h, 1L, "pause", LibMpvNative.MPV_FORMAT_FLAG)
            native.mpv_observe_property(h, 2L, "paused-for-cache", LibMpvNative.MPV_FORMAT_FLAG)
            native.mpv_observe_property(h, 3L, "eof-reached", LibMpvNative.MPV_FORMAT_FLAG)
            native.mpv_observe_property(h, 4L, "duration", LibMpvNative.MPV_FORMAT_DOUBLE)

            renderReady = CompletableDeferred()
            videoRenderer = MpvVideoRenderer(
                lib = native,
                mpvHandle = h,
                onReady = { renderReady.complete(Unit) },
                onNewFrame = { frameNotify?.invoke() },
                forceSoftwareRender = forceSoftwareRender
            )

            startEventLoop(native, h)
            observeSettings()
            true
        }
    }

    private fun observeSettings() {
        settingsJob?.cancel()
        settingsJob = scope.launch {
            preferencesRepository.settingsFlow.collect { s ->
                currentSettings = s
                _uiState.update { it.copy(subtitleStyle = s.subtitleStyle, gestures = s.gestures) }
                launchMpv { native, h -> applySubtitleStyleToMpvLocked(native, h, s.subtitleStyle) }
            }
        }
    }

    private fun startEventLoop(native: LibMpvNative, handle: Pointer) {
        eventLoopRunning.set(true)
        eventThread = Thread({
            while (eventLoopRunning.get()) {
                val evPtr = native.mpv_wait_event(handle, 0.05) ?: break
                val ev = MpvEvent(evPtr)
                when (ev.event_id) {
                    LibMpvNative.MPV_EVENT_SHUTDOWN -> break
                    LibMpvNative.MPV_EVENT_FILE_LOADED -> {
                        val snap = activeSession
                        if (snap != null) {
                            scope.launch { onFileLoaded(snap) }
                        }
                    }
                    LibMpvNative.MPV_EVENT_END_FILE -> {
                        val reason = ev.data?.getInt(0) ?: -1
                        val snap = activeSession
                        if (reason == LibMpvNative.MPV_END_FILE_REASON_ERROR && snap != null) {
                            scope.launch {
                                if (activeSession?.sessionId == snap.sessionId) {
                                    _uiState.update {
                                        it.copy(
                                            isBuffering = false,
                                            isPlaying = false,
                                            playbackError = "Couldn't decode this video. Try software decoding or verify the file is intact."
                                        )
                                    }
                                    onSleepInhibitChanged(false)
                                }
                            }
                        }
                    }
                    LibMpvNative.MPV_EVENT_PROPERTY_CHANGE -> {
                        val propPtr = ev.data ?: continue
                        val prop = MpvEventProperty(propPtr)
                        val snap = activeSession
                        when (prop.name) {
                            "pause" -> {
                                val paused = prop.data?.getInt(0)?.let { it != 0 } ?: true
                                val playing = !paused && snap != null && snap.loaded && activeSession?.sessionId == snap.sessionId
                                _uiState.update { it.copy(isPlaying = playing) }
                                onSleepInhibitChanged(playing)
                                updateExternalOsState(playing)
                            }
                            "paused-for-cache" -> {
                                val buff = prop.data?.getInt(0)?.let { it != 0 } ?: false
                                if (snap != null && activeSession?.sessionId == snap.sessionId) {
                                    _uiState.update { it.copy(isBuffering = buff) }
                                }
                            }
                            "eof-reached" -> {
                                val eof = prop.data?.getInt(0)?.let { it != 0 } ?: false
                                if (eof && snap != null && snap.loaded && activeSession?.sessionId == snap.sessionId) {
                                    scope.launch { onPlaybackReachedEnd(snap) }
                                }
                            }
                            "duration" -> {
                                val d = prop.data?.getDouble(0) ?: 0.0
                                if (d > 0.0 && snap != null && snap.loaded && activeSession?.sessionId == snap.sessionId) {
                                    val durMs = (d * 1000.0).toLong()
                                    snap.lastDurationMs = durMs
                                    _uiState.update { it.copy(durationMs = durMs) }
                                }
                            }
                        }
                    }
                }
            }
        }, "kino-mpv-events").apply {
            isDaemon = true
            start()
        }
    }

    fun openByFingerprint(fingerprint: String, startFromBeginning: Boolean = false) {
        if (shuttingDown.get()) return
        adHocQueue = emptyList()
        adHocIndex = -1
        val token = openRequestSeq.incrementAndGet()
        scope.launch {
            openMutex.withLock {
                if (shuttingDown.get() || openRequestSeq.get() != token) return@withLock
                saveAndDetachOutgoingSession()
                if (shuttingDown.get() || openRequestSeq.get() != token) return@withLock
                val media = repository.getMediaByFingerprint(fingerprint)
                if (shuttingDown.get() || openRequestSeq.get() != token) return@withLock
                if (media == null) {
                    _uiState.update {
                        it.copy(isBuffering = false, playbackError = "Video file not found in library.")
                    }
                    return@withLock
                }
                startPlaybackForMediaLocked(media, startFromBeginning, token)
            }
        }
    }

    fun openFile(file: File, startFromBeginning: Boolean = false) {
        openFiles(listOf(file), startFromBeginning)
    }

    fun openFiles(files: List<File>, startFromBeginning: Boolean = false) {
        val valid = files.filter { it.isFile }
        val first = valid.firstOrNull() ?: return
        if (shuttingDown.get()) return
        adHocQueue = if (valid.size > 1) valid else emptyList()
        adHocIndex = if (valid.size > 1) 0 else -1
        openFileAtCurrentQueue(first, startFromBeginning)
    }

    private fun openFileAtCurrentQueue(file: File, startFromBeginning: Boolean = false) {
        if (shuttingDown.get()) return
        val token = openRequestSeq.incrementAndGet()
        scope.launch {
            openMutex.withLock {
                if (shuttingDown.get() || openRequestSeq.get() != token) return@withLock
                saveAndDetachOutgoingSession()
                if (shuttingDown.get() || openRequestSeq.get() != token) return@withLock
                val media = scanner.resolveOrCreateAdHocMedia(file)
                if (shuttingDown.get() || openRequestSeq.get() != token) return@withLock
                if (media == null) {
                    _uiState.update {
                        it.copy(isBuffering = false, playbackError = "Couldn't open ${file.name}. Check that the file is readable.")
                    }
                    return@withLock
                }
                startPlaybackForMediaLocked(media, startFromBeginning, token)
            }
        }
    }

    private suspend fun saveAndDetachOutgoingSession() {
        cancelNextEpisodeCountdown()
        positionTickerJob?.cancel()
        periodicSaveJob?.cancel()
        positionTickerJob = null
        periodicSaveJob = null

        val outgoing = activeSession
        activeSession = null
        if (outgoing != null && outgoing.loaded) {
            // Capture the latest exact mpv position for the outgoing video before loading the next one
            withMpv { native, h ->
                val loadedPath = LibMpvNative.getPropString(native, h, "path")
                if (loadedPath != null && normalizePathKey(loadedPath) == outgoing.normalizedPath) {
                    val posSec = LibMpvNative.getPropDouble(native, h, "time-pos")
                    val durSec = LibMpvNative.getPropDouble(native, h, "duration")
                    if (posSec != null && posSec >= 0.0) outgoing.lastPositionMs = (posSec * 1000.0).toLong()
                    if (durSec != null && durSec > 0.0) outgoing.lastDurationMs = (durSec * 1000.0).toLong()
                }
            }
            persistSessionProgressNow(outgoing, recordHistory = true)
        }
    }

    private suspend fun startPlaybackForMediaLocked(
        media: MediaItemEntity,
        startFromBeginning: Boolean,
        requestToken: Long
    ) {
        cancelNextEpisodeCountdown()
        currentSettings = preferencesRepository.current()
        if (!ensureEngineCreated()) {
            _uiState.update {
                it.copy(
                    media = media,
                    isBuffering = false,
                    playbackError = "Playback engine (libmpv-2.dll) was not found next to Kino."
                )
            }
            return
        }

        val filePath = media.filePath
        if (filePath.isNullOrBlank() || !File(filePath).isFile) {
            _uiState.update {
                it.copy(
                    media = media,
                    isBuffering = false,
                    playbackError = "Video file is missing or moved: ${media.fileName}"
                )
            }
            return
        }

        val progress = repository.getProgress(media.fingerprint)
        val seriesPref = media.seriesId?.let { repository.getSeriesPreferences(it) }
        val prevEp = repository.getPreviousEpisode(media.fingerprint)
        val nextEp = repository.getNextEpisode(media.fingerprint)

        if (shuttingDown.get() || openRequestSeq.get() != requestToken) return

        episodesObserverJob?.cancel()
        if (media.seriesId != null) {
            episodesObserverJob = scope.launch {
                repository.observeSeriesDetail(media.seriesId).collect { detail ->
                    _uiState.update { it.copy(seriesEpisodes = detail?.allEpisodes.orEmpty()) }
                }
            }
        } else {
            _uiState.update { it.copy(seriesEpisodes = emptyList()) }
        }

        val resumePosMs = if (startFromBeginning) 0L else {
            ResumePolicy.computeResumePositionMs(
                savedPositionMs = progress?.positionMs ?: 0L,
                durationMs = progress?.durationMs?.takeIf { it > 0L } ?: media.durationMs,
                rewindSeconds = currentSettings.resumeRewindSeconds,
                isWatched = progress?.isWatched ?: false
            )
        }
        pendingResumePosMs = resumePosMs

        val effectiveSubOffset = progress?.subtitleOffsetMs ?: seriesPref?.defaultSubtitleOffsetMs ?: 0L
        val effectiveAudioDelay = progress?.audioDelayMs ?: 0L

        val externalSubs = withContext(Dispatchers.IO) {
            val found = SubtitleLocator.findSidecarSubtitles(filePath, media.season, media.episode)
            val manual = progress?.externalSubtitleUri?.let { p ->
                val f = File(p)
                if (f.isFile) SubtitleLocator.describe(f.absolutePath, f.name, File(filePath).nameWithoutExtension).copy(manual = true)
                else null
            }
            (listOfNotNull(manual) + found).distinctBy { it.path }.mapNotNull { sub ->
                SubtitleLocator.ensureUtf8CachedFile(AppPaths.cacheDir, File(sub.path))?.let {
                    sub.copy(path = it.absolutePath)
                }
            }
        }

        if (shuttingDown.get() || openRequestSeq.get() != requestToken) return

        activeExternalSubtitles = externalSubs
        audioPreference = seriesPref?.preferredAudioLanguage ?: currentSettings.preferredAudioLanguage
        subtitlePreference = when {
            seriesPref?.subtitlesDisabled == true -> "off"
            else -> seriesPref?.preferredSubtitleLanguage ?: currentSettings.preferredSubtitleLanguage
        }
        tracksAppliedForFile = false

        val queuePrev = adHocIndex > 0 && adHocIndex <= adHocQueue.lastIndex
        val queueNext = adHocIndex in 0 until adHocQueue.lastIndex
        val headerTitle = buildPlayerHeaderTitle(media)
        _uiState.update {
            it.copy(
                media = media,
                titleHeader = headerTitle,
                isBuffering = true,
                isPlaying = false,
                positionMs = resumePosMs,
                durationMs = media.durationMs,
                subtitleOffsetMs = effectiveSubOffset,
                audioDelayMs = effectiveAudioDelay,
                hasAddedSubtitle = progress?.externalSubtitleUri != null,
                audioTracks = emptyList(),
                subtitleTracks = emptyList(),
                previousEpisode = prevEp,
                nextEpisode = nextEp,
                hasPreviousItem = prevEp != null || queuePrev,
                hasNextItem = nextEp != null || queueNext,
                chapters = emptyList(),
                playbackError = null,
                isSoftwareDecoding = false,
                isLooping = false,
                rotationDegrees = 0,
                zoomScale = 1.0f,
                aspectMode = AspectMode.FIT,
                techInfo = VideoTechInfo(
                    fileName = media.fileName,
                    filePath = filePath,
                    resolution = if (media.width > 0 && media.height > 0) "${media.width}×${media.height}" else "",
                    videoCodec = media.videoCodec.orEmpty(),
                    audioCodec = media.audioCodec.orEmpty(),
                    decoderMode = "Hardware (Auto)"
                )
            )
        }

        // Wait briefly for GL/SW render context to initialize before loadfile so mpv never opens a fallback window
        withTimeoutOrNull(4_000L) { renderReady.await() }
        if (shuttingDown.get() || openRequestSeq.get() != requestToken) return

        val incomingSession = PlaybackSession(
            sessionId = sessionSeq.incrementAndGet(),
            fingerprint = media.fingerprint,
            filePath = filePath,
            normalizedPath = normalizePathKey(filePath),
            loaded = false,
            lastPositionMs = resumePosMs,
            lastDurationMs = media.durationMs
        )

        withMpv { native, h ->
            if (openRequestSeq.get() != requestToken) return@withMpv
            activeSession = incomingSession
            native.mpv_set_property_string(h, "hwdec", "auto-copy")
            native.mpv_set_property_string(h, "loop-file", "no")
            native.mpv_set_property_string(h, "video-rotate", "0")
            LibMpvNative.setPropDouble(native, h, "sub-delay", effectiveSubOffset / 1000.0)
            LibMpvNative.setPropDouble(native, h, "audio-delay", effectiveAudioDelay / 1000.0)
            LibMpvNative.setPropDouble(native, h, "speed", _uiState.value.playbackSpeed.toDouble())
            applyAudioFilterLocked(native, h, _uiState.value.volumePercent, _uiState.value.nightModeAudio)
            applySubtitleStyleToMpvLocked(native, h, currentSettings.subtitleStyle)
            applyAspectToMpvLocked(native, h, AspectMode.FIT, 1.0f)

            if (resumePosMs > 0L) {
                native.mpv_set_property_string(h, "start", String.format(Locale.US, "%.3f", resumePosMs / 1000.0))
            } else {
                native.mpv_set_property_string(h, "start", "none")
            }
            LibMpvNative.setPropFlag(native, h, "pause", false)
            native.mpv_command(h, arrayOf("loadfile", filePath, "replace", null))
        }
    }

    private suspend fun onFileLoaded(session: PlaybackSession) {
        if (shuttingDown.get() || activeSession?.sessionId != session.sessionId) return

        val matched = withMpv { native, h ->
            if (activeSession?.sessionId != session.sessionId) return@withMpv false
            val loadedPath = LibMpvNative.getPropString(native, h, "path") ?: return@withMpv false
            if (normalizePathKey(loadedPath) != session.normalizedPath) return@withMpv false
            for (sub in activeExternalSubtitles) {
                native.mpv_command(h, arrayOf("sub-add", sub.path, "auto", sub.label, sub.languageCode ?: "", null))
            }
            true
        } ?: false
        if (!matched || shuttingDown.get() || activeSession?.sessionId != session.sessionId) return

        delay(120)
        if (shuttingDown.get() || activeSession?.sessionId != session.sessionId) return

        val playing = withMpv { native, h ->
            if (activeSession?.sessionId != session.sessionId) return@withMpv null
            val loadedPath = LibMpvNative.getPropString(native, h, "path") ?: return@withMpv null
            if (normalizePathKey(loadedPath) != session.normalizedPath) return@withMpv null
            val posSec = LibMpvNative.getPropDouble(native, h, "time-pos")
            val durSec = LibMpvNative.getPropDouble(native, h, "duration")
            if (posSec != null && posSec >= 0.0) session.lastPositionMs = (posSec * 1000.0).toLong()
            if (durSec != null && durSec > 0.0) session.lastDurationMs = (durSec * 1000.0).toLong()
            session.loaded = true
            refreshTracksAndChaptersLocked(native, h)
            if (!tracksAppliedForFile) {
                tracksAppliedForFile = true
                applyPreferredTracksLocked(native, h)
            }
            refreshTechInfoLocked(native, h)
            val isPaused = LibMpvNative.getPropFlag(native, h, "pause") ?: false
            !isPaused
        } ?: return

        if (activeSession?.sessionId != session.sessionId) return
        _uiState.update {
            it.copy(
                isBuffering = false,
                isPlaying = playing,
                positionMs = session.lastPositionMs,
                durationMs = session.lastDurationMs.takeIf { d -> d > 0L } ?: it.durationMs,
                playbackError = null
            )
        }
        onSleepInhibitChanged(playing)
        updateExternalOsState(playing)
        startTimers(session)
    }

    private fun refreshTracksAndChaptersLocked(native: LibMpvNative, h: Pointer) {
        val rawTracks = LibMpvNative.getPropString(native, h, "track-list") ?: "[]"
        val parsedTracks = runCatching { json.decodeFromString<List<MpvTrackJson>>(rawTracks) }.getOrDefault(emptyList())

        val audio = parsedTracks.filter { it.type == "audio" }.map { t ->
            val langName = t.lang?.takeIf { it.isNotBlank() }?.let { Locale.forLanguageTag(it).displayLanguage.ifBlank { it } }
            val parts = listOfNotNull(
                t.title?.takeIf { it.isNotBlank() },
                langName,
                t.codec?.uppercase(Locale.ROOT),
                t.channels?.takeIf { it > 0 }?.let { "${it}ch" }
            ).distinct()
            TrackOption(
                id = "a_${t.id}",
                mpvId = t.id,
                label = parts.joinToString(" · ").ifBlank { "Track ${t.id}" },
                language = t.lang,
                codec = t.codec.orEmpty(),
                channels = t.channels ?: 0,
                isSelected = t.selected,
                isExternal = t.external
            )
        }

        val subs = parsedTracks.filter { it.type == "sub" }.map { t ->
            val langName = t.lang?.takeIf { it.isNotBlank() }?.let { Locale.forLanguageTag(it).displayLanguage.ifBlank { it } }
            val parts = listOfNotNull(
                t.title?.takeIf { it.isNotBlank() },
                langName,
                if (t.external) "External" else t.codec?.uppercase(Locale.ROOT)
            ).distinct()
            TrackOption(
                id = "s_${t.id}",
                mpvId = t.id,
                label = parts.joinToString(" · ").ifBlank { "Subtitle ${t.id}" },
                language = t.lang,
                codec = t.codec.orEmpty(),
                channels = 0,
                isSelected = t.selected,
                isExternal = t.external
            )
        }

        val sidStr = LibMpvNative.getPropString(native, h, "sid") ?: "no"
        val subEnabled = sidStr != "no" && sidStr != "0"

        val rawChapters = LibMpvNative.getPropString(native, h, "chapter-list") ?: "[]"
        val parsedChapters = runCatching { json.decodeFromString<List<MpvChapterJson>>(rawChapters) }.getOrDefault(emptyList())
        val durMs = ((LibMpvNative.getPropDouble(native, h, "duration") ?: 0.0) * 1000.0).toLong()
        val chapters = parsedChapters.mapIndexed { idx, ch ->
            val start = (ch.time * 1000.0).toLong().coerceAtLeast(0L)
            val end = parsedChapters.getOrNull(idx + 1)?.let { (it.time * 1000.0).toLong() } ?: durMs
            val title = ch.title?.takeIf { it.isNotBlank() } ?: "Chapter ${idx + 1}"
            ChapterMarker(title, start, end, skipChapterRegex.containsMatchIn(title))
        }

        _uiState.update {
            it.copy(
                audioTracks = audio,
                subtitleTracks = subs,
                subtitlesEnabled = subEnabled,
                chapters = chapters,
                durationMs = durMs.takeIf { d -> d > 0L } ?: it.durationMs
            )
        }
    }

    private fun refreshTechInfoLocked(native: LibMpvNative, h: Pointer) {
        val w = LibMpvNative.getPropLong(native, h, "video-params/w")?.toInt() ?: 0
        val height = LibMpvNative.getPropLong(native, h, "video-params/h")?.toInt() ?: 0
        val vcodec = LibMpvNative.getPropString(native, h, "video-codec").orEmpty()
        val acodec = LibMpvNative.getPropString(native, h, "audio-codec-name").orEmpty()
        val ach = LibMpvNative.getPropLong(native, h, "audio-params/channel-count")?.toInt() ?: 0
        val fps = LibMpvNative.getPropDouble(native, h, "container-fps") ?: 0.0
        val hw = LibMpvNative.getPropString(native, h, "hwdec-current").orEmpty()
        val decoderLabel = when {
            _uiState.value.isSoftwareDecoding || hw.isBlank() || hw == "no" -> "Software (FFmpeg)"
            else -> "Hardware ($hw)"
        }
        val audioSummary = listOfNotNull(
            acodec.uppercase(Locale.ROOT).takeIf { it.isNotBlank() },
            ach.takeIf { it > 0 }?.let { "${it}ch" }
        ).joinToString(" · ")

        _uiState.update {
            it.copy(
                techInfo = it.techInfo.copy(
                    resolution = if (w > 0 && height > 0) "${w}×${height}" else it.techInfo.resolution,
                    videoCodec = vcodec.ifBlank { it.techInfo.videoCodec },
                    audioCodec = audioSummary.ifBlank { it.techInfo.audioCodec },
                    frameRate = if (fps > 0.0) String.format(Locale.US, "%.2f fps", fps) else "",
                    decoderMode = decoderLabel
                )
            )
        }
    }

    private fun buildTrackKeys(tracks: List<TrackOption>): List<TrackKey> {
        val counts = mutableMapOf<TrackKey, Int>()
        return tracks.map { t ->
            val base = TrackKey(t.language.orEmpty(), t.label, t.isExternal, t.codec, 0, t.channels)
            val occ = counts.getOrDefault(base, 0)
            counts[base] = occ + 1
            base.copy(occurrence = occ)
        }
    }

    private fun applyPreferredTracksLocked(native: LibMpvNative, h: Pointer) {
        val state = _uiState.value

        if (state.audioTracks.isNotEmpty() && !audioPreference.isNullOrBlank()) {
            val keys = buildTrackKeys(state.audioTracks)
            val idx = TrackKey.match(keys, audioPreference)
            if (idx != null) {
                native.mpv_set_property_string(h, "aid", state.audioTracks[idx].mpvId.toString())
            }
        }

        if (subtitlePreference == "off") {
            native.mpv_set_property_string(h, "sid", "no")
        } else if (state.subtitleTracks.isNotEmpty() && !subtitlePreference.isNullOrBlank()) {
            val keys = buildTrackKeys(state.subtitleTracks)
            val idx = TrackKey.match(keys, subtitlePreference)
            if (idx != null) {
                native.mpv_set_property_string(h, "sid", state.subtitleTracks[idx].mpvId.toString())
            }
        }
        refreshTracksAndChaptersLocked(native, h)
    }

    private fun startTimers(session: PlaybackSession) {
        positionTickerJob?.cancel()
        positionTickerJob = scope.launch {
            while (isActive && !shuttingDown.get() && activeSession?.sessionId == session.sessionId) {
                if (session.loaded) {
                    val sample = withMpv { native, h ->
                        if (activeSession?.sessionId != session.sessionId || !session.loaded) return@withMpv null
                        val loadedPath = LibMpvNative.getPropString(native, h, "path") ?: return@withMpv null
                        if (normalizePathKey(loadedPath) != session.normalizedPath) return@withMpv null
                        val posSec = LibMpvNative.getPropDouble(native, h, "time-pos")
                        val durSec = LibMpvNative.getPropDouble(native, h, "duration")
                        val isPaused = LibMpvNative.getPropFlag(native, h, "pause")
                        val eof = LibMpvNative.getPropFlag(native, h, "eof-reached") ?: false
                        if (posSec != null && posSec >= 0.0) {
                            Triple(
                                (posSec * 1000.0).toLong(),
                                if (durSec != null && durSec > 0.0) (durSec * 1000.0).toLong() else session.lastDurationMs,
                                if (isPaused != null) !isPaused && !eof else _uiState.value.isPlaying
                            )
                        } else null
                    }
                    if (sample != null && activeSession?.sessionId == session.sessionId) {
                        val (posMs, durMs, playing) = sample
                        val prevPlaying = _uiState.value.isPlaying
                        session.lastPositionMs = posMs
                        if (durMs > 0L) session.lastDurationMs = durMs
                        _uiState.update { it.copy(positionMs = posMs, durationMs = durMs, isPlaying = playing) }
                        if (prevPlaying != playing) onSleepInhibitChanged(playing)
                        onTaskbarProgressChanged(posMs, durMs, playing)
                    }
                }
                delay(250L)
            }
        }

        periodicSaveJob?.cancel()
        periodicSaveJob = scope.launch {
            while (isActive && !shuttingDown.get() && activeSession?.sessionId == session.sessionId) {
                delay(5_000L)
                if (activeSession?.sessionId == session.sessionId && session.loaded && _uiState.value.isPlaying) {
                    persistSessionProgressAsync(session, recordHistory = false)
                }
            }
        }
    }

    private suspend fun onPlaybackReachedEnd(session: PlaybackSession) {
        if (activeSession?.sessionId != session.sessionId || !session.loaded || session.eofHandled) return
        session.eofHandled = true
        _uiState.update { it.copy(isPlaying = false) }
        onSleepInhibitChanged(false)
        val dur = session.lastDurationMs.takeIf { it > 0L } ?: _uiState.value.durationMs
        if (dur > 0L) {
            session.lastPositionMs = dur
            repository.savePlaybackProgress(
                session.fingerprint,
                positionMs = dur,
                durationMs = dur,
                recordHistory = true,
                ended = true
            )
        }
        val next = _uiState.value.nextEpisode
        if (activeSession?.sessionId == session.sessionId && next != null && currentSettings.autoPlayNext) {
            startNextEpisodeCountdown()
        }
    }

    private fun startNextEpisodeCountdown() {
        nextCountdownJob?.cancel()
        nextCountdownJob = scope.launch {
            for (sec in 5 downTo 1) {
                _uiState.update { it.copy(nextEpisodeCountdownSec = sec) }
                delay(1_000L)
            }
            playNextEpisode()
        }
    }

    fun cancelNextEpisodeCountdown() {
        nextCountdownJob?.cancel()
        nextCountdownJob = null
        _uiState.update { it.copy(nextEpisodeCountdownSec = null) }
    }

    // --- Controls ---

    fun togglePlayPause() {
        cancelNextEpisodeCountdown()
        launchMpv { native, h ->
            val paused = LibMpvNative.getPropFlag(native, h, "pause") ?: true
            val eof = LibMpvNative.getPropFlag(native, h, "eof-reached") ?: false
            if (!paused && !eof) {
                captureLastStoppedFrame()
                LibMpvNative.setPropFlag(native, h, "pause", true)
                persistProgressAsync(recordHistory = false, triggerSync = true)
            } else {
                if (eof) {
                    native.mpv_command(h, arrayOf("seek", "0.000", "absolute", null))
                    _uiState.update { it.copy(positionMs = 0L) }
                }
                LibMpvNative.setPropFlag(native, h, "pause", false)
            }
        }
    }

    fun play() {
        launchMpv { native, h -> LibMpvNative.setPropFlag(native, h, "pause", false) }
    }

    fun pause() {
        captureLastStoppedFrame()
        launchMpv { native, h -> LibMpvNative.setPropFlag(native, h, "pause", true) }
        persistProgressAsync(recordHistory = false, triggerSync = true)
    }

    fun seekTo(positionMs: Long) {
        cancelNextEpisodeCountdown()
        val session = activeSession ?: return
        val dur = session.lastDurationMs.takeIf { it > 0L } ?: _uiState.value.durationMs
        val clamped = if (dur > 0L) positionMs.coerceIn(0L, dur) else positionMs.coerceAtLeast(0L)
        session.lastPositionMs = clamped
        _uiState.update { it.copy(positionMs = clamped) }
        launchMpv { native, h ->
            if (activeSession?.sessionId != session.sessionId) return@launchMpv
            native.mpv_command(h, arrayOf("seek", String.format(Locale.US, "%.3f", clamped / 1000.0), "absolute", null))
        }
    }

    fun seekBy(deltaMs: Long) {
        val cur = _uiState.value.positionMs
        seekTo(cur + deltaMs)
    }

    fun setVolumePercent(percent: Int) {
        val clamped = percent.coerceIn(0, 200)
        val wasMuted = _uiState.value.isMuted
        _uiState.update {
            it.copy(
                volumePercent = clamped,
                volumeBoostPercent = clamped.coerceAtLeast(100),
                isMuted = clamped == 0
            )
        }
        launchMpv { native, h ->
            LibMpvNative.setPropDouble(native, h, "volume", clamped.toDouble())
            if (clamped > 0 && wasMuted) {
                LibMpvNative.setPropFlag(native, h, "mute", false)
            }
            applyAudioFilterLocked(native, h, clamped, _uiState.value.nightModeAudio)
        }
    }

    private fun applyAudioFilterLocked(native: LibMpvNative, h: Pointer, volumePercent: Int, nightMode: Boolean) {
        val filters = buildList {
            if (nightMode) add("dynaudnorm=f=150:g=15")
            if (volumePercent > 100) add("alimiter=limit=0.95:attack=5:release=50")
        }
        val afValue = if (filters.isEmpty()) "" else "lavfi=[${filters.joinToString(",")}]"
        native.mpv_set_property_string(h, "af", afValue)
    }

    fun toggleNightModeAudio(): Boolean {
        val next = !_uiState.value.nightModeAudio
        _uiState.update { it.copy(nightModeAudio = next) }
        launchMpv { native, h ->
            applyAudioFilterLocked(native, h, _uiState.value.volumePercent, next)
        }
        showToast(if (next) "Night mode (Voice clarity): On" else "Night mode: Off")
        return next
    }

    fun toggleLoop(): Boolean {
        val next = !_uiState.value.isLooping
        _uiState.update { it.copy(isLooping = next) }
        launchMpv { native, h ->
            native.mpv_set_property_string(h, "loop-file", if (next) "inf" else "no")
        }
        showToast(if (next) "Loop video: On" else "Loop video: Off")
        return next
    }

    fun rotateVideo(): Int {
        val next = (_uiState.value.rotationDegrees + 90) % 360
        _uiState.update { it.copy(rotationDegrees = next) }
        launchMpv { native, h ->
            native.mpv_set_property_string(h, "video-rotate", next.toString())
        }
        showToast("Rotate: ${next}°")
        return next
    }

    fun stepFrame(forward: Boolean) {
        cancelNextEpisodeCountdown()
        launchMpv { native, h ->
            LibMpvNative.setPropFlag(native, h, "pause", true)
            native.mpv_command(h, arrayOf(if (forward) "frame-step" else "frame-back-step", null))
        }
        showToast(if (forward) "Frame +1" else "Frame −1")
    }

    fun takeSnapshot() {
        val media = _uiState.value.media ?: return
        val picsBase = File(System.getProperty("user.home"), "Pictures/Kino")
        val targetDir = if (runCatching { picsBase.mkdirs(); picsBase.isDirectory }.getOrDefault(false)) {
            picsBase
        } else {
            File(AppPaths.dataDir, "Snapshots").apply { mkdirs() }
        }
        val safeTitle = media.seriesTitle.replace(Regex("""[\\/:*?"<>|]"""), "_").take(40).ifBlank { "Kino" }
        val stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
        val outFile = File(targetDir, "${safeTitle}_${stamp}.png")
        launchMpv { native, h ->
            val rc = native.mpv_command(h, arrayOf("screenshot-to-file", outFile.absolutePath, "subtitles", null))
            if (rc >= 0) {
                showToast("Saved snapshot to ${outFile.parentFile.name}\\${outFile.name}")
            } else {
                showToast("Couldn't save snapshot")
            }
        }
    }

    fun adjustVolume(delta: Int) = setVolumePercent(_uiState.value.volumePercent + delta)

    fun toggleMute() {
        val next = !_uiState.value.isMuted
        _uiState.update { it.copy(isMuted = next) }
        launchMpv { native, h -> LibMpvNative.setPropFlag(native, h, "mute", next) }
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.25f, 3.0f)
        _uiState.update { it.copy(playbackSpeed = clamped) }
        launchMpv { native, h -> LibMpvNative.setPropDouble(native, h, "speed", clamped.toDouble()) }
    }

    fun setTemporaryHoldSpeed(holding: Boolean) {
        val target = if (holding) 2.0 else _uiState.value.playbackSpeed.toDouble()
        launchMpv { native, h -> LibMpvNative.setPropDouble(native, h, "speed", target) }
    }

    fun cycleAspectMode(): AspectMode {
        val next = _uiState.value.aspectMode.next()
        _uiState.update { it.copy(aspectMode = next, zoomScale = 1.0f) }
        launchMpv { native, h -> applyAspectToMpvLocked(native, h, next, 1.0f) }
        return next
    }

    fun setZoomScale(scale: Float) {
        val clamped = scale.coerceIn(0.75f, 3.0f)
        _uiState.update { it.copy(zoomScale = clamped) }
        val mode = _uiState.value.aspectMode
        launchMpv { native, h -> applyAspectToMpvLocked(native, h, mode, clamped) }
    }

    private fun applyAspectToMpvLocked(native: LibMpvNative, h: Pointer, mode: AspectMode, zoom: Float) {
        when (mode) {
            AspectMode.FIT -> {
                native.mpv_set_property_string(h, "video-aspect-override", "-1")
                native.mpv_set_property_string(h, "panscan", "0.0")
                native.mpv_set_property_string(h, "keepaspect", "yes")
            }
            AspectMode.FILL -> {
                native.mpv_set_property_string(h, "video-aspect-override", "-1")
                native.mpv_set_property_string(h, "panscan", "0.0")
                native.mpv_set_property_string(h, "keepaspect", "no")
            }
            AspectMode.ZOOM -> {
                native.mpv_set_property_string(h, "video-aspect-override", "-1")
                native.mpv_set_property_string(h, "keepaspect", "yes")
                native.mpv_set_property_string(h, "panscan", "1.0")
            }
            AspectMode.RATIO_16_9 -> {
                native.mpv_set_property_string(h, "keepaspect", "yes")
                native.mpv_set_property_string(h, "panscan", "0.0")
                native.mpv_set_property_string(h, "video-aspect-override", "16:9")
            }
            AspectMode.RATIO_4_3 -> {
                native.mpv_set_property_string(h, "keepaspect", "yes")
                native.mpv_set_property_string(h, "panscan", "0.0")
                native.mpv_set_property_string(h, "video-aspect-override", "4:3")
            }
        }
        val log2Zoom = kotlin.math.ln(zoom.toDouble()) / kotlin.math.ln(2.0)
        LibMpvNative.setPropDouble(native, h, "video-zoom", log2Zoom)
    }

    fun selectAudioTrack(option: TrackOption) {
        val tracks = _uiState.value.audioTracks
        val keys = buildTrackKeys(tracks)
        val idx = tracks.indexOfFirst { it.id == option.id }
        val choice = if (idx >= 0) keys[idx].encode() else option.language
        audioPreference = choice
        val sid = _uiState.value.media?.seriesId
        launchMpv { native, h ->
            native.mpv_set_property_string(h, "aid", option.mpvId.toString())
            refreshTracksAndChaptersLocked(native, h)
            refreshTechInfoLocked(native, h)
        }
        sid?.let { id ->
            saveScope.launch { repository.saveSeriesAudioPreference(id, choice) }
        }
    }

    fun selectSubtitleTrack(option: TrackOption?) {
        val tracks = _uiState.value.subtitleTracks
        val choice = if (option == null) {
            "off"
        } else {
            val keys = buildTrackKeys(tracks)
            val idx = tracks.indexOfFirst { it.id == option.id }
            if (idx >= 0) keys[idx].encode() else option.language ?: "en"
        }
        subtitlePreference = choice
        val sid = _uiState.value.media?.seriesId
        launchMpv { native, h ->
            native.mpv_set_property_string(h, "sid", option?.mpvId?.toString() ?: "no")
            refreshTracksAndChaptersLocked(native, h)
        }
        sid?.let { id ->
            saveScope.launch { repository.saveSeriesSubtitlePreference(id, choice, disabled = option == null) }
        }
    }

    fun cycleSubtitleTrack(): String {
        val subs = _uiState.value.subtitleTracks
        if (subs.isEmpty()) return "No subtitles"
        if (!_uiState.value.subtitlesEnabled) {
            selectSubtitleTrack(subs.first())
            return "Subtitles: ${subs.first().label}"
        }
        val curIdx = subs.indexOfFirst { it.isSelected }
        val next = subs.getOrNull(curIdx + 1)
        return if (next != null) {
            selectSubtitleTrack(next)
            "Subtitles: ${next.label}"
        } else {
            selectSubtitleTrack(null)
            "Subtitles: Off"
        }
    }

    fun addExternalSubtitle(file: File) {
        val media = _uiState.value.media ?: return
        scope.launch {
            val cached = withContext(Dispatchers.IO) {
                if (!SubtitleLocator.isSubtitleFile(file.name)) return@withContext null
                SubtitleLocator.ensureUtf8CachedFile(AppPaths.cacheDir, file)
            }
            if (cached == null) {
                showToast("Choose a readable SRT, VTT, ASS or SSA file up to 16 MB.")
                return@launch
            }
            val desc = SubtitleLocator.describe(cached.absolutePath, file.name, File(media.filePath ?: "").nameWithoutExtension)
                .copy(manual = true)
            withMpv { native, h ->
                native.mpv_command(h, arrayOf("sub-add", cached.absolutePath, "select", desc.label, desc.languageCode ?: "", null))
            }
            delay(80)
            withMpv { native, h -> refreshTracksAndChaptersLocked(native, h) }
            _uiState.update { it.copy(hasAddedSubtitle = true) }
            saveScope.launch { repository.saveEpisodeExternalSubtitle(media.fingerprint, file.absolutePath) }
            showToast("Added subtitle: ${desc.label}")
        }
    }

    fun removeExternalSubtitle() {
        val media = _uiState.value.media ?: return
        val extTrack = _uiState.value.subtitleTracks.lastOrNull { it.isExternal }
        _uiState.update { it.copy(hasAddedSubtitle = false) }
        launchMpv { native, h ->
            if (extTrack != null) {
                native.mpv_command(h, arrayOf("sub-remove", extTrack.mpvId.toString(), null))
            }
            refreshTracksAndChaptersLocked(native, h)
        }
        saveScope.launch { repository.saveEpisodeExternalSubtitle(media.fingerprint, null) }
    }

    fun nudgeSubtitleOffset(deltaSteps: Int) {
        val media = _uiState.value.media ?: return
        val next = SubtitleOffsetHelper.nudge(_uiState.value.subtitleOffsetMs, deltaSteps)
        _uiState.update { it.copy(subtitleOffsetMs = next) }
        launchMpv { native, h -> LibMpvNative.setPropDouble(native, h, "sub-delay", next / 1000.0) }
        saveScope.launch { repository.saveEpisodeSubtitleOffset(media.fingerprint, next) }
    }

    fun resetSubtitleOffset() {
        val media = _uiState.value.media ?: return
        _uiState.update { it.copy(subtitleOffsetMs = 0L) }
        launchMpv { native, h -> LibMpvNative.setPropDouble(native, h, "sub-delay", 0.0) }
        saveScope.launch { repository.saveEpisodeSubtitleOffset(media.fingerprint, 0L) }
    }

    fun applySubtitleOffsetToSeries() {
        val sid = _uiState.value.media?.seriesId ?: return
        val offset = _uiState.value.subtitleOffsetMs
        saveScope.launch {
            repository.applySubtitleOffsetToSeries(sid, offset)
            showToast("Applied ${SubtitleOffsetHelper.formatOffset(offset)} to series")
        }
    }

    fun adjustAudioDelay(deltaMs: Long) {
        val media = _uiState.value.media ?: return
        val next = (_uiState.value.audioDelayMs + deltaMs).coerceIn(-2_000L, 2_000L)
        _uiState.update { it.copy(audioDelayMs = next) }
        launchMpv { native, h -> LibMpvNative.setPropDouble(native, h, "audio-delay", next / 1000.0) }
        saveScope.launch { repository.saveEpisodeAudioDelay(media.fingerprint, next) }
    }

    fun resetAudioDelay() {
        val media = _uiState.value.media ?: return
        _uiState.update { it.copy(audioDelayMs = 0L) }
        launchMpv { native, h -> LibMpvNative.setPropDouble(native, h, "audio-delay", 0.0) }
        saveScope.launch { repository.saveEpisodeAudioDelay(media.fingerprint, 0L) }
    }

    fun updateSubtitleStyle(transform: (SubtitleStyleSettings) -> SubtitleStyleSettings) {
        scope.launch { preferencesRepository.updateSubtitleStyle(transform) }
    }

    private fun applySubtitleStyleToMpvLocked(native: LibMpvNative, h: Pointer, style: SubtitleStyleSettings) {
        native.mpv_set_property_string(h, "sub-ass-override", if (style.useOriginalAssStyling) "no" else "force")
        native.mpv_set_property_string(h, "sub-font-size", (style.fontSizeSp * 2.4f).toInt().toString())
        val pos = (100 - (style.bottomPaddingFraction * 100f).toInt()).coerceIn(65, 98)
        native.mpv_set_property_string(h, "sub-pos", pos.toString())
        native.mpv_set_property_string(h, "sub-color", argbToMpvHex(style.textColorArgb))
        native.mpv_set_property_string(h, "sub-border-color", argbToMpvHex(style.outlineColorArgb))
        native.mpv_set_property_string(h, "sub-border-size", String.format(Locale.US, "%.1f", style.outlineWidthDp * 1.4f))
        native.mpv_set_property_string(h, "sub-shadow-offset", if (style.shadowEnabled) "2" else "0")
        native.mpv_set_property_string(h, "sub-back-color", argbToMpvHex(style.backgroundColorArgb))
        native.mpv_set_property_string(h, "sub-bold", if (style.bold) "yes" else "no")
    }

    private fun argbToMpvHex(argb: Int): String {
        val a = (argb ushr 24) and 0xFF
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return String.format(Locale.US, "#%02X%02X%02X%02X", a, r, g, b)
    }

    fun retryWithSoftwareDecoding() {
        val media = _uiState.value.media ?: return
        val filePath = media.filePath ?: return
        val posMs = _uiState.value.positionMs
        _uiState.update {
            it.copy(
                playbackError = null,
                isBuffering = true,
                isSoftwareDecoding = true,
                techInfo = it.techInfo.copy(decoderMode = "Software (FFmpeg)")
            )
        }
        launchMpv { native, h ->
            native.mpv_set_property_string(h, "hwdec", "no")
            if (posMs > 0L) {
                native.mpv_set_property_string(h, "start", String.format(Locale.US, "%.3f", posMs / 1000.0))
            }
            native.mpv_command(h, arrayOf("loadfile", filePath, "replace", null))
        }
        showToast("Switched to software decoding (FFmpeg)")
    }

    fun switchToHardwareDecoding() {
        val media = _uiState.value.media ?: return
        val filePath = media.filePath ?: return
        val posMs = _uiState.value.positionMs
        _uiState.update {
            it.copy(
                playbackError = null,
                isBuffering = true,
                isSoftwareDecoding = false,
                techInfo = it.techInfo.copy(decoderMode = "Hardware (Auto)")
            )
        }
        launchMpv { native, h ->
            native.mpv_set_property_string(h, "hwdec", "auto-copy")
            if (posMs > 0L) {
                native.mpv_set_property_string(h, "start", String.format(Locale.US, "%.3f", posMs / 1000.0))
            }
            native.mpv_command(h, arrayOf("loadfile", filePath, "replace", null))
        }
        showToast("Switched to hardware decoding")
    }

    fun toggleRemainingTimeDisplay() {
        _uiState.update { it.copy(showRemainingTime = !it.showRemainingTime) }
    }

    fun playNextEpisode() {
        val next = _uiState.value.nextEpisode
        if (next != null) {
            cancelNextEpisodeCountdown()
            openByFingerprint(next.fingerprint, startFromBeginning = false)
            return
        }
        val nextIdx = adHocIndex + 1
        val nextFile = adHocQueue.getOrNull(nextIdx) ?: return
        cancelNextEpisodeCountdown()
        adHocIndex = nextIdx
        openFileAtCurrentQueue(nextFile, startFromBeginning = false)
    }

    fun playPreviousEpisode() {
        val prev = _uiState.value.previousEpisode
        if (prev != null) {
            cancelNextEpisodeCountdown()
            openByFingerprint(prev.fingerprint, startFromBeginning = false)
            return
        }
        val prevIdx = adHocIndex - 1
        val prevFile = adHocQueue.getOrNull(prevIdx) ?: return
        cancelNextEpisodeCountdown()
        adHocIndex = prevIdx
        openFileAtCurrentQueue(prevFile, startFromBeginning = false)
    }

    fun requestScrubPreview(positionMs: Long) {
        val path = _uiState.value.media?.filePath ?: return
        scrubJob?.cancel()
        scrubJob = scope.launch(scrubDispatcher) {
            delay(110L)
            val img = thumbnailGenerator.extractScrubFrame(path, positionMs, maxWidth = 280) ?: return@launch
            val composeBmp = runCatching {
                val baos = ByteArrayOutputStream()
                ImageIO.write(img, "jpg", baos)
                SkiaImage.makeFromEncoded(baos.toByteArray()).toComposeImageBitmap()
            }.getOrNull()
            if (isActive && composeBmp != null) {
                _uiState.update { it.copy(scrubPreviewBitmap = composeBmp) }
            }
        }
    }

    fun clearScrubPreview() {
        scrubJob?.cancel()
        _uiState.update { it.copy(scrubPreviewBitmap = null) }
    }

    fun clearToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    private fun showToast(msg: String) {
        _uiState.update { it.copy(toastMessage = msg) }
    }

    private fun captureLastStoppedFrame() {
        val session = activeSession ?: return
        if (!session.loaded) return
        val pos = session.lastPositionMs
        val dur = session.lastDurationMs
        if (pos >= ThumbnailGenerator.MIN_RESUME_THUMB_POSITION_MS) {
            repository.captureResumeThumbnailAsync(session.fingerprint, pos, dur)
        }
    }

    private fun persistSessionProgressAsync(session: PlaybackSession, recordHistory: Boolean, triggerSync: Boolean = false) {
        if (!session.loaded) return
        val pos = session.lastPositionMs
        val dur = session.lastDurationMs
        if (pos <= 0L && dur <= 0L) return
        saveScope.launch {
            repository.savePlaybackProgress(session.fingerprint, pos, dur, recordHistory = recordHistory, triggerSync = triggerSync)
        }
    }

    private suspend fun persistSessionProgressNow(session: PlaybackSession, recordHistory: Boolean, triggerSync: Boolean = true) {
        if (!session.loaded) return
        val pos = session.lastPositionMs
        val dur = session.lastDurationMs
        if (pos <= 0L && dur <= 0L) return
        withContext(saveScope.coroutineContext) {
            repository.savePlaybackProgress(session.fingerprint, pos, dur, recordHistory = recordHistory, triggerSync = triggerSync)
        }
    }

    fun persistProgressAsync(recordHistory: Boolean = false, triggerSync: Boolean = false) {
        val session = activeSession ?: return
        persistSessionProgressAsync(session, recordHistory, triggerSync)
    }

    suspend fun persistProgressNow(recordHistory: Boolean = false, triggerSync: Boolean = true) {
        val session = activeSession ?: return
        persistSessionProgressNow(session, recordHistory, triggerSync)
    }

    fun onLeavePlayer() {
        openRequestSeq.incrementAndGet()
        cancelNextEpisodeCountdown()
        positionTickerJob?.cancel()
        periodicSaveJob?.cancel()
        val outgoing = activeSession
        activeSession = null
        if (outgoing != null && outgoing.loaded) {
            val pos = outgoing.lastPositionMs
            val dur = outgoing.lastDurationMs
            if (pos >= ThumbnailGenerator.MIN_RESUME_THUMB_POSITION_MS) {
                repository.captureResumeThumbnailAsync(outgoing.fingerprint, pos, dur)
            }
            persistSessionProgressAsync(outgoing, recordHistory = true, triggerSync = true)
        }
        launchMpv { native, h ->
            LibMpvNative.setPropFlag(native, h, "pause", true)
            native.mpv_command(h, arrayOf("stop", null))
        }
        onSleepInhibitChanged(false)
        onTaskbarProgressChanged(0L, 0L, false)
    }

    /**
     * Ordered asynchronous teardown (never blocks the UI/EDT thread):
     * 1. Reject all new mpv calls immediately.
     * 2. Persist active playback progress before closing storage.
     * 3. Cancel & join all player worker coroutines.
     * 4. On the mpv owner thread, stop playback, wake and join the event loop thread.
     * 5. Finish renderer teardown on its owning context (GL thread or locked SW teardown).
     * 6. Destroy the mpv handle on the mpv owner thread.
     * 7. Drain queued DB writes and release executors.
     */
    suspend fun shutdownAsync(onRequestGlDispose: () -> Unit = {}) {
        if (!shuttingDown.compareAndSet(false, true)) return
        openRequestSeq.incrementAndGet()

        persistProgressNow(recordHistory = true)
        activeSession = null
        onSleepInhibitChanged(false)
        onTaskbarProgressChanged(0L, 0L, false)

        // Cancel and join all worker jobs so nothing submits new mpv calls
        listOfNotNull(
            nextCountdownJob,
            positionTickerJob,
            periodicSaveJob,
            scrubJob,
            settingsJob,
            episodesObserverJob
        ).forEach { job ->
            runCatching { job.cancelAndJoin() }
        }
        // Wait for any already-queued mpvScope commands to drain before tearing down
        mpvScope.coroutineContext[Job]?.children?.toList()?.forEach { child ->
            runCatching { child.join() }
        }

        val native = lib
        val handleSnapshot = withContext(mpvDispatcher) {
            val h = mpvHandle
            if (native != null && h != null) {
                eventLoopRunning.set(false)
                runCatching { native.mpv_command(h, arrayOf("stop", null)) }
                runCatching { native.mpv_wakeup(h) }
            }
            h
        }

        // Join the event loop thread off-EDT so it can never touch mpv after teardown starts
        val evThread = eventThread
        if (evThread != null && evThread !== Thread.currentThread()) {
            withContext(Dispatchers.IO) {
                runCatching { evThread.join(3_000L) }
            }
        }
        eventThread = null

        // Tear down renderer strictly on its owning context BEFORE mpv_terminate_destroy
        val renderer = videoRenderer
        if (renderer != null) {
            renderer.requestDispose()
            if (!renderer.disposeIfNeverInitialized()) {
                frameNotify?.invoke()
                onRequestGlDispose()
                if (!renderer.isGlMode) {
                    withContext(Dispatchers.IO) {
                        renderer.disposeSwOffThreadIfNeeded()
                    }
                }
                withTimeoutOrNull(4_000L) { renderer.awaitDisposed() }
            }
        }

        // Destroy mpv handle on its single owner thread ONLY AFTER event loop & renderer finish
        if (native != null && handleSnapshot != null) {
            withContext(mpvDispatcher) {
                mpvHandle = null
                runCatching { native.mpv_terminate_destroy(handleSnapshot) }
            }
        } else {
            mpvHandle = null
        }

        // Drain any remaining DB saves before caller closes KinoDatabase
        runCatching { withContext(saveScope.coroutineContext) { Unit } }
        scope.cancel()
        mpvScope.cancel()
        saveScope.cancel()
        runCatching { mpvDispatcher.close() }
        runCatching { mpvExecutor.shutdownNow() }
    }

    /** Synchronous shutdown helper for non-EDT callers such as JUnit tests. */
    fun shutdown() {
        runBlocking { shutdownAsync() }
    }

    private fun updateExternalOsState(isPlaying: Boolean) {
        val st = _uiState.value
        val media = st.media ?: return
        val sub = if (media.isSeries && media.season != null && media.episode != null) {
            LibraryRepository.formatSeasonEp(media.season, media.episode, media.episodeEnd)
        } else "Movie"
        onMediaOverlayChanged(media.seriesTitle, sub, isPlaying, st.nextEpisode != null, st.previousEpisode != null)
    }

    private fun buildPlayerHeaderTitle(media: MediaItemEntity): String {
        if (!media.isSeries) return media.seriesTitle
        val code = LibraryRepository.formatCompactCode(media.season ?: 1, media.episode ?: 1, media.episodeEnd)
        return buildString {
            append(media.seriesTitle)
            append(" · ")
            append(code)
            media.episodeTitle?.takeIf { it.isNotBlank() }?.let {
                append(" · ")
                append(it)
            }
        }
    }
}
