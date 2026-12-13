package com.vela.player.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.vela.player.MainActivity
import com.vela.player.data.repository.LibraryRepository
import com.vela.player.widget.ContinueWatchingWidgetUpdater
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory
import io.github.anilbeesetti.nextlib.media3ext.renderer.subtitleDelayMilliseconds
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.kt.withAssMkvSupport
import io.github.peerless2012.ass.media.kt.withAssSupport
import io.github.peerless2012.ass.media.parser.AssSubtitleParserFactory
import io.github.peerless2012.ass.media.type.AssRenderType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Shared singleton bridge owning the active ExoPlayer, NextLib FFmpeg DecoderManager,
 * libass AssHandler, VolumeBoost/Delay AudioProcessor, and rock-solid progress auto-saver.
 * Survives Activity configuration changes (rotation, PiP) without ever restarting playback.
 */
@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class VelaPlayerManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: LibraryRepository,
    private val shortcutUpdater: DynamicShortcutUpdater,
    private val widgetUpdater: ContinueWatchingWidgetUpdater
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val audioProcessor = VolumeBoostAndDelayAudioProcessor()

    private var _exoPlayer: ExoPlayer? = null
    private var _assHandler: AssHandler? = null
    private var assStylingActive: Boolean = true
    private var softwareVideoForced: Boolean = false

    @Volatile
    var currentFingerprint: String? = null
        private set

    private var periodicSaveJob: Job? = null
    // Player events arrive on main. Chain IO jobs in capture order, including backward seeks.
    private var pendingSave: Job? = null
    private var readyMediaId: String? = null
    private var lastSaved: Pair<Long, Long>? = null
    internal var session: MediaSession? = null
    internal val playing = kotlinx.coroutines.flow.MutableStateFlow(false)
    internal var owner: Player.Listener? = null
        set(value) {
            field?.let { _exoPlayer?.removeListener(it) }
            field = value
        }

    init {
        // Defer past cold-start first frame and suspend home library observation while actively playing
        // so 5-second progress saves do not rebuild the full library or push widget IPC mid-video.
        scope.launch(Dispatchers.IO) {
            delay(800L)
            var previousShortcut: Pair<String, String>? = null
            var initial = true
            playing.flatMapLatest { isPlaying ->
                if (isPlaying) emptyFlow() else repository.homeLibraryFlow.map { it.heroContinue }
            }.distinctUntilChanged { a, b ->
                a?.fingerprint == b?.fingerprint && a?.title == b?.title &&
                    a?.subtitleLine == b?.subtitleLine && a?.isUpNext == b?.isUpNext &&
                    a?.backdropPath == b?.backdropPath &&
                    (a?.progressFraction?.times(100))?.toInt() == (b?.progressFraction?.times(100))?.toInt()
            }.collect { card ->
                val shortcut = card?.let { it.fingerprint to (it.title + it.subtitleLine) }
                if (initial || shortcut != previousShortcut) {
                    shortcutUpdater.updateContinueShortcut(card)
                    previousShortcut = shortcut
                    initial = false
                }
                if (widgetUpdater.saveState(card)) {
                    widgetUpdater.updateAllWidgets()
                }
            }
        }
    }

    suspend fun awaitProgress() { pendingSave?.join() }

    val exoPlayer: ExoPlayer
        get() = _exoPlayer ?: createAndBindPlayer(useAss = assStylingActive, forceSoftwareVideo = softwareVideoForced)

    val assHandler: AssHandler?
        get() = _assHandler

    val isUsingAssOverlay: Boolean
        get() = assStylingActive && _assHandler != null

    val isSoftwareVideoForced: Boolean
        get() = softwareVideoForced

    fun ensurePlayer(useAssStyling: Boolean, resetSoftwareFallback: Boolean = false): ExoPlayer {
        val targetSoftware = if (resetSoftwareFallback) false else softwareVideoForced
        if (_exoPlayer == null) {
            return createAndBindPlayer(useAss = useAssStyling, forceSoftwareVideo = targetSoftware)
        }
        if (assStylingActive != useAssStyling || softwareVideoForced != targetSoftware) {
            return rebuildPreservingPlayback(useAss = useAssStyling, forceSoftwareVideo = targetSoftware)
        }
        return _exoPlayer!!
    }

    fun switchToSoftwareDecoding(fallbackItem: MediaItem? = null, positionMs: Long? = null): ExoPlayer {
        softwareVideoForced = true
        return rebuildPreservingPlayback(
            useAss = assStylingActive,
            forceSoftwareVideo = true,
            overrideItem = fallbackItem,
            overridePositionMs = positionMs,
            forcePlayWhenReady = true
        )
    }

    fun switchToHardwareDecoding(): ExoPlayer {
        softwareVideoForced = false
        return rebuildPreservingPlayback(useAss = assStylingActive, forceSoftwareVideo = false)
    }

    fun setCurrentMediaFingerprint(fingerprint: String?) {
        currentFingerprint = fingerprint
        lastSaved = null
        readyMediaId = null
    }

    // Player events and UI callbacks enqueue writes on main. Keep the writes alive if
    // the screen closes, and wait for them before loading the next episode.
    private var pendingTrackWrite: Job? = null

    fun saveTrackPreference(write: suspend () -> Unit) {
        val previous = pendingTrackWrite
        pendingTrackWrite = scope.launch {
            previous?.join()
            runCatching { write() }.onFailure {
                android.widget.Toast.makeText(context, "Couldn’t save track settings", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    suspend fun awaitTrackPreferences() {
        pendingTrackWrite?.join()
    }

    @Volatile
    private var subtitleDelayMs = 0L

    fun setSubtitleDelayMs(delayMs: Long) {
        subtitleDelayMs = delayMs.coerceIn(SubtitleOffsetHelper.MIN_OFFSET_MS, SubtitleOffsetHelper.MAX_OFFSET_MS)
        _exoPlayer?.subtitleDelayMilliseconds = subtitleDelayMs
    }

    fun setAudioDelayMs(delayMs: Long) {
        audioProcessor.setAudioDelayMs(delayMs)
    }

    fun setVolumeBoostPercent(percent: Int) {
        audioProcessor.setVolumeBoostPercent(percent)
    }

    fun setNightModeEnabled(enabled: Boolean) {
        audioProcessor.setNightModeEnabled(enabled)
    }

    fun setRepeatLoop(loop: Boolean) {
        _exoPlayer?.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    private fun createAndBindPlayer(useAss: Boolean, forceSoftwareVideo: Boolean): ExoPlayer {
        assStylingActive = useAss
        softwareVideoForced = forceSoftwareVideo

        val renderersFactory = object : NextRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioOutputPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setAudioProcessors(arrayOf(audioProcessor))
                    .build()
            }
        }.apply {
            setExtensionRendererMode(
                if (forceSoftwareVideo) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
            )
            setEnableDecoderFallback(true)
        }

        val baseExtractors = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)

        val player: ExoPlayer = if (useAss) {
            val handler = AssHandler(AssRenderType.OVERLAY_CANVAS)
            _assHandler = handler
            val assParserFactory = AssSubtitleParserFactory(handler)
            val assExtractors = baseExtractors.withAssMkvSupport(assParserFactory, handler)
            val dataSourceFactory = DefaultDataSource.Factory(context)
            val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory, assExtractors)
                .setSubtitleParserFactory(assParserFactory)
            val assRenderers = renderersFactory.withAssSupport(handler)

            // libass 0.5.1 uses a separate no-sample renderer for the overlay.
            // NextTextRenderer offsets only Media3 cues. Shift the overlay clock
            // before it removes the renderer timestamp base so MKV and sidecar
            // ASS use the same sign, with no seek or modification of the stream.
            val syncedRenderers = object : RenderersFactory {
                override fun createRenderers(
                    eventHandler: android.os.Handler,
                    videoRendererEventListener: androidx.media3.exoplayer.video.VideoRendererEventListener,
                    audioRendererEventListener: androidx.media3.exoplayer.audio.AudioRendererEventListener,
                    textRendererOutput: androidx.media3.exoplayer.text.TextOutput,
                    metadataRendererOutput: androidx.media3.exoplayer.metadata.MetadataOutput
                ): Array<Renderer> {
                    return assRenderers.createRenderers(
                        eventHandler,
                        videoRendererEventListener,
                        audioRendererEventListener,
                        textRendererOutput,
                        metadataRendererOutput
                    ).map { renderer ->
                        if (renderer.name != "AssRenderer") renderer else object : Renderer by renderer {
                            override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
                                renderer.render(subtitleClockUs(positionUs, subtitleDelayMs), elapsedRealtimeUs)
                            }
                        }
                    }.toTypedArray()
                }

                override fun createSecondaryRenderer(
                    renderer: Renderer,
                    eventHandler: android.os.Handler,
                    videoRendererEventListener: androidx.media3.exoplayer.video.VideoRendererEventListener,
                    audioRendererEventListener: androidx.media3.exoplayer.audio.AudioRendererEventListener,
                    textRendererOutput: androidx.media3.exoplayer.text.TextOutput,
                    metadataRendererOutput: androidx.media3.exoplayer.metadata.MetadataOutput
                ): Renderer? {
                    return assRenderers.createSecondaryRenderer(
                        renderer,
                        eventHandler,
                        videoRendererEventListener,
                        audioRendererEventListener,
                        textRendererOutput,
                        metadataRendererOutput
                    )
                }
            }

            ExoPlayer.Builder(context, syncedRenderers)
                .setMediaSourceFactory(mediaSourceFactory)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build(),
                    /* handleAudioFocus = */ true
                )
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_LOCAL)
                .build().also { built ->
                    handler.init(built)
                }
        } else {
            _assHandler = null
            val mediaSourceFactory = DefaultMediaSourceFactory(DefaultDataSource.Factory(context), baseExtractors)
            ExoPlayer.Builder(context, renderersFactory)
                .setMediaSourceFactory(mediaSourceFactory)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build(),
                    /* handleAudioFocus = */ true
                )
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_LOCAL)
                .build()
        }

        player.subtitleDelayMilliseconds = subtitleDelayMs
        player.addListener(playerListener)
        _exoPlayer = player
        session?.setPlayer(player)
        return player
    }

    private fun rebuildPreservingPlayback(
        useAss: Boolean,
        forceSoftwareVideo: Boolean,
        overrideItem: MediaItem? = null,
        overridePositionMs: Long? = null,
        forcePlayWhenReady: Boolean? = null
    ): ExoPlayer {
        val old = _exoPlayer
        val item: MediaItem? = overrideItem ?: old?.currentMediaItem
        val pos = (overridePositionMs ?: old?.currentPosition ?: 0L).coerceAtLeast(0L)
        val playWhenReady = forcePlayWhenReady ?: (old?.playWhenReady ?: true)
        val tracks = old?.trackSelectionParameters
        val speed = old?.playbackParameters?.speed ?: 1f

        persistProgressAsync()
        releaseInternal()
        val rebuilt = createAndBindPlayer(useAss = useAss, forceSoftwareVideo = forceSoftwareVideo)
        if (item != null) {
            rebuilt.setMediaItem(item, pos)
            tracks?.let { rebuilt.trackSelectionParameters = it }
            rebuilt.setPlaybackSpeed(speed)
            rebuilt.playWhenReady = playWhenReady
            rebuilt.prepare()
        }
        return rebuilt
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            playing.value = isPlaying
            periodicSaveJob?.cancel()
            if (isPlaying) {
                periodicSaveJob = scope.launch {
                    while (isActive) {
                        delay(5_000L)
                        persistProgressAsync()
                    }
                }
            } else {
                persistProgressAsync(triggerSync = true)
            }
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) persistProgressAsync()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                val first = readyMediaId == null
                readyMediaId = _exoPlayer?.currentMediaItem?.mediaId
                persistProgressAsync(recordHistory = first)
            } else if (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) {
                persistProgressAsync(recordHistory = true, triggerSync = true)
            }
        }
    }

    fun persistProgressAsync(recordHistory: Boolean = false, triggerSync: Boolean = false) {
        val fp = currentFingerprint ?: return
        val p = _exoPlayer ?: return
        // A failed load or an old item's callbacks must never overwrite a bookmark.
        if (readyMediaId != fp || p.currentMediaItem?.mediaId != fp || p.playerError != null) return
        val ended = p.playbackState == Player.STATE_ENDED
        val dur = p.duration.coerceAtLeast(0L)
        val pos = if (ended && dur > 0) dur else p.currentPosition.coerceAtLeast(0L)
        val point = pos to dur
        if (point == lastSaved && !recordHistory && !triggerSync) return
        lastSaved = point
        val previous = pendingSave
        pendingSave = scope.launch(Dispatchers.IO) {
            previous?.join()
            try {
                repository.savePlaybackProgress(fp, pos, dur, recordHistory, ended, triggerSync = triggerSync)
            } catch (e: Exception) {
                android.util.Log.e("Vela", "Progress save failed", e)
                scope.launch {
                    lastSaved = null
                    android.widget.Toast.makeText(context, "Couldn't save your place. Check free storage.", android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    fun persistProgressBlocking() {
        persistProgressAsync(triggerSync = true)
        // Recents dismissal is the only synchronous barrier. Never wait for launcher IPC.
        val last = pendingSave ?: return
        runBlocking { kotlinx.coroutines.withTimeoutOrNull(1_000L) { last.join() } }
    }

    private fun releaseInternal() {
        periodicSaveJob?.cancel()
        periodicSaveJob = null
        playing.value = false
        readyMediaId = null
        _exoPlayer?.removeListener(playerListener)
        runCatching { _exoPlayer?.release() }
        runCatching { _assHandler?.release() }
        _assHandler = null
        _exoPlayer = null
    }

    fun stopAndRelease() {
        persistProgressAsync(triggerSync = true)
        releaseInternal()
        currentFingerprint = null
    }
}

@OptIn(UnstableApi::class)
@AndroidEntryPoint
class VelaPlaybackService : MediaSessionService() {

    @Inject
    lateinit var playerManager: VelaPlayerManager

    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val sessionActivityIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            sessionActivityIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        mediaSession = MediaSession.Builder(this, playerManager.exoPlayer)
            .setSessionActivity(pendingIntent)
            .build()
        playerManager.session = mediaSession
        // The activity uses the player directly, so no controller bind registers this session.
        addSession(requireNotNull(mediaSession))
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        mediaSession?.player?.pause()
        playerManager.persistProgressBlocking()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        playerManager.session = null
        mediaSession?.release()
        if (playerManager.owner == null) playerManager.stopAndRelease()
        mediaSession = null
        super.onDestroy()
    }
}
