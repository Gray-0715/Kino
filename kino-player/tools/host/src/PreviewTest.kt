package qa

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceRemoteViews
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import com.vela.player.data.local.VelaDatabase
import com.vela.player.data.local.entity.*
import com.vela.player.data.preferences.*
import com.vela.player.data.repository.*
import com.vela.player.data.scanner.*
import com.vela.player.data.tmdb.*
import com.vela.player.data.torrent.*
import com.vela.player.ui.downloads.*
import com.vela.player.ui.home.*
import com.vela.player.ui.library.*
import com.vela.player.ui.onboarding.*
import com.vela.player.ui.player.*
import com.vela.player.ui.series.*
import com.vela.player.ui.settings.*
import com.vela.player.ui.theme.*
import com.vela.player.widget.LargeWidgetContent
import com.vela.player.widget.SmallWidgetContent
import com.vela.player.widget.WidgetContinueState
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

@org.robolectric.annotation.Implements(android.os.Environment::class)
class LimitedStorage : org.robolectric.shadows.ShadowEnvironment() {
    companion object {
        @JvmStatic @org.robolectric.annotation.Implementation fun isExternalStorageManager() = false
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36], shadows = [LimitedStorage::class], qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PreviewTest {
    private val control = Robolectric.buildActivity(ComponentActivity::class.java).setup()
    private val activity = control.get()
    private val c = activity.applicationContext
    private val db = Room.inMemoryDatabaseBuilder(c, VelaDatabase::class.java).allowMainThreadQueries().build()
    private val prefs = UserPreferencesRepository(c)
    private val thumbs = ThumbnailGenerator(c)
    private val scanner = LibraryScanner(c, db, db.mediaDao(), db.seriesDao(), db.watchProgressDao(), db.mediaOverrideDao(), prefs, thumbs)
    private val repo = LibraryRepository(c, db.mediaDao(), db.seriesDao(), db.watchProgressDao(), db.seriesPreferencesDao(), db.mediaOverrideDao(), db.watchHistoryDao(), prefs, db, scanner, thumbs)
    private val syncManager = com.vela.player.data.sync.KinoSyncManager(c, db, prefs, Json { ignoreUnknownKeys = true })

    private fun saveBitmap(bitmap: Bitmap, name: String, large: Boolean = false) {
        val file = File(System.getProperty("vela.preview.dir"), name + (if (large) "-large" else "") + ".png")
        requireNotNull(file.parentFile).mkdirs()
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private fun render(
        name: String,
        large: Boolean = false,
        landscape: Boolean = false,
        captureDialog: Boolean = false,
        widthOverride: Int? = null,
        heightOverride: Int? = null,
        content: @Composable () -> Unit
    ) {
        val instance = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val act = instance.get()
        act.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, if (large) 2f else 1f)) {
                VelaTheme(themeMode = ThemeMode.OLED_DARK) { content() }
            }
        }
        val view = act.findViewById<View>(android.R.id.content)
        val w = widthOverride ?: if (landscape) 800 else 360
        val h = heightOverride ?: if (landscape) 360 else 800
        repeat(10) {
            Thread.sleep(50)
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(70))
            view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, w, h)
        }
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.BLACK)
        view.draw(Canvas(bitmap))
        if (captureDialog) {
            val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()?.window?.decorView
            if (dialog != null) {
                dialog.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                dialog.layout(0, 0, w, h)
                dialog.draw(Canvas(bitmap))
            }
        }
        saveBitmap(bitmap, name, large)
        instance.pause().stop().destroy()
    }

    @OptIn(ExperimentalGlanceRemoteViewsApi::class)
    private fun renderGlanceWidget(name: String, widthDp: Int, heightDp: Int, content: @Composable () -> Unit) {
        val remoteViews = runBlocking {
            GlanceRemoteViews().compose(c, DpSize(widthDp.dp, heightDp.dp)) { content() }.remoteViews
        }
        val host = FrameLayout(c)
        val applied = remoteViews.apply(c, host)
        host.addView(applied, FrameLayout.LayoutParams(widthDp, heightDp))
        host.measure(View.MeasureSpec.makeMeasureSpec(widthDp, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(heightDp, View.MeasureSpec.EXACTLY))
        host.layout(0, 0, widthDp, heightDp)
        val bitmap = Bitmap.createBitmap(widthDp, heightDp, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.BLACK)
        host.draw(Canvas(bitmap))
        saveBitmap(bitmap, name, large = false)
    }

    @Test
    fun screens() {
        val home = HomeViewModel(c, repo, scanner, syncManager)
        for (large in listOf(false, true)) {
            render("empty", large) { HomeScreen({}, {}, {}, viewModel = home) }
        }

        val now = System.currentTimeMillis()
        runBlocking {
            db.seriesDao().upsert(SeriesEntity("got", "Game of Thrones", year = 2011))
            db.mediaDao().upsertAll((1..10).map { i ->
                MediaItemEntity(
                    "ep$i", "file:///storage/emulated/0/Download/Game of Thrones/Game.of.Thrones.S01E%02d.mkv".format(i),
                    "/storage/emulated/0/Download/Game of Thrones/Game.of.Thrones.S01E%02d.mkv".format(i),
                    "Game.of.Thrones.S01E%02d.mkv".format(i), "/storage/emulated/0/Download/Game of Thrones",
                    1_500_000_000L, now, 3_600_000L,
                    isSeries = true, seriesId = "got", seriesTitle = "Game of Thrones",
                    season = 1, episode = i,
                    episodeTitle = if (i == 4) "Cripples, Bastards, and Broken Things" else null,
                    isNew = i > 4
                )
            })
            db.mediaDao().upsert(
                MediaItemEntity(
                    "mov1", "file:///storage/emulated/0/Movies/Interstellar.2014.2160p.HEVC.10bit.DTS.mkv",
                    "/storage/emulated/0/Movies/Interstellar.2014.2160p.HEVC.10bit.DTS.mkv",
                    "Interstellar.2014.2160p.HEVC.10bit.DTS.mkv", "/storage/emulated/0/Movies",
                    8_000_000_000L, now - 10_000L, 10_140_000L,
                    isSeries = false, seriesId = null, seriesTitle = "Interstellar", year = 2014
                )
            )
            db.watchProgressDao().upsert(WatchProgressEntity("ep4", 754_000L, 3_600_000L, lastWatchedAtMs = now))
            db.watchProgressDao().upsert(WatchProgressEntity("mov1", 4_120_000L, 10_140_000L, lastWatchedAtMs = now - 60_000L))
            db.watchHistoryDao().insert(WatchHistoryEntity(1, "ep4", "Game of Thrones", "S1 · E4 · Cripples, Bastards, and Broken Things", now, 754_000L, 3_600_000L, null))
            db.watchHistoryDao().insert(WatchHistoryEntity(2, "mov1", "Interstellar", "Movie", now - 3_600_000L, 4_120_000L, 10_140_000L, null))
        }

        val library = LibraryViewModel(repo)
        val series = SeriesDetailViewModel(SavedStateHandle(mapOf("seriesId" to "got")), repo)
        val backup = BackupManager(c, db.watchProgressDao(), db.seriesPreferencesDao(), db.mediaOverrideDao(), Json)
        val settings = SettingsViewModel(c, prefs, scanner, repo, backup, TmdbMetadataFetcher(c, db.seriesDao(), prefs, Json), syncManager)
        val sampleHistory = listOf(
            WatchHistoryEntity(1, "ep4", "Game of Thrones", "S1 · E4 · Cripples, Bastards, and Broken Things", now, 754_000L, 3_600_000L, null),
            WatchHistoryEntity(2, "mov1", "Interstellar", "Movie", now - 3_600_000L, 4_120_000L, 10_140_000L, null)
        )

        for (large in listOf(false, true)) {
            render("onboarding", large) { OnboardingScreen(prefs) {} }
            render("home", large) { HomeScreen({}, {}, {}, viewModel = home) }
            library.selectTab(LibraryTab.SERIES)
            render("library", large) { LibraryScreen({}, {}, viewModel = library) }
            library.selectTab(LibraryTab.FOLDERS)
            render("library-folders", large) { LibraryScreen({}, {}, viewModel = library) }
            render("series", large) { SeriesDetailScreen({}, { _, _ -> }, viewModel = series) }
            render("settings", large) { SettingsScreen({}, viewModel = settings) }
            render("watch-history", large) {
                Surface(color = MaterialTheme.colorScheme.surface) {
                    WatchHistorySheetContent(history = sampleHistory, onClear = {}, onPlay = {})
                }
            }
            render("subtitle-style", large) {
                Surface(color = MaterialTheme.colorScheme.surface) {
                    SubtitleStyleEditor(SubtitleStyleSettings(), {})
                }
            }
        }
        // Verify tablet-width layouts (840x1280)
        render("tablet-home", widthOverride = 840, heightOverride = 1280) { HomeScreen({}, {}, {}, viewModel = home) }
        library.selectTab(LibraryTab.SERIES)
        render("tablet-library", widthOverride = 840, heightOverride = 1280) { LibraryScreen({}, {}, viewModel = library) }
        render("tablet-settings", widthOverride = 840, heightOverride = 1280) { SettingsScreen({}, viewModel = settings) }

        // Glance Widgets (Large 4x2 and Small 2x2)
        val widgetState = WidgetContinueState(
            fingerprint = "ep4",
            title = "Game of Thrones",
            subtitle = "S1 · E4 · 47 min left",
            isUpNext = false,
            progressFraction = 0.21f,
            thumbnailPath = null
        )
        renderGlanceWidget("widget-large", 320, 152) { LargeWidgetContent(c, widgetState, null) }
        renderGlanceWidget("widget-small", 156, 156) { SmallWidgetContent(c, widgetState, null) }

        val manager = com.vela.player.playback.VelaPlayerManager(c, repo, com.vela.player.playback.DynamicShortcutUpdater(c), com.vela.player.widget.ContinueWatchingWidgetUpdater(c, Json))
        fun player() = PlayerViewModel(c, manager, repo, scanner, SavedStateHandle(), prefs)
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val field = PlayerViewModel::class.java.getDeclaredField("_uiState").apply { isAccessible = true }

        val controls = player()
        @Suppress("UNCHECKED_CAST")
        val fixture = field.get(controls) as kotlinx.coroutines.flow.MutableStateFlow<PlayerUiState>
        fixture.value = fixture.value.copy(
            isBuffering = false,
            titleHeader = "Game of Thrones · S1E4 · Cripples, Bastards, and Broken Things",
            durationMs = 3_600_000L,
            positionMs = 754_000L,
            subtitlesEnabled = true,
            subtitleTracks = listOf(
                TrackOption("sub_0", "English (Full) · ASS", "en", true),
                TrackOption("ext_sub_0", "Malay · SRT", "ms", false, isExternal = true)
            )
        )
        render("controls", large = false, landscape = false) { PlayerScreen(null, null, false, false, {}, {}, controls) }
        render("controls-landscape", large = false, landscape = true) { PlayerScreen(null, null, false, false, {}, {}, controls) }
        render("controls-landscape", large = true, landscape = true) { PlayerScreen(null, null, false, false, {}, {}, controls) }

        val errorVm = player()
        @Suppress("UNCHECKED_CAST")
        val errFlow = field.get(errorVm) as kotlinx.coroutines.flow.MutableStateFlow<PlayerUiState>
        val sampleEp = runBlocking { db.mediaDao().getByFingerprint("ep4") }
        errFlow.value = errFlow.value.copy(
            media = sampleEp,
            isBuffering = false,
            playbackError = "Hardware decoder could not play this stream. Try software decoding below."
        )
        render("missing", large = false) { PlayerScreen(null, null, false, false, {}, {}, errorVm) }
        render("missing", large = true) { PlayerScreen(null, null, false, false, {}, {}, errorVm) }

        val sampleSubTracks = listOf(
            TrackOption("sub_0", "English (Full) · ASS", "en", true),
            TrackOption("ext_sub_0", "Malay · SRT", "ms", false, isExternal = true)
        )
        for (large in listOf(false, true)) {
            render("tracks", large = large, captureDialog = true) {
                SubtitlesModalSheet(sampleSubTracks, true, 300L, true, SubtitleStyleSettings(), {}, {}, {}, {}, {}, {}, {}, {}, initialTab = 0)
            }
            render("subtitles-sync", large = large, captureDialog = true) {
                SubtitlesModalSheet(sampleSubTracks, true, 300L, true, SubtitleStyleSettings(), {}, {}, {}, {}, {}, {}, {}, {}, initialTab = 1)
            }
        }
        render("speed-sheet", large = true, captureDialog = true) {
            SpeedSheet(currentSpeed = 1.25f, onSetSpeed = {}, onDismiss = {})
        }
        render("more-sheet", large = true, captureDialog = true) {
            MorePlayerOptionsSheet(
                audioDelayMs = 150L,
                volumeBoostPercent = 140,
                isSoftwareDecoding = false,
                techInfo = VideoTechInfo("Interstellar.2014.mkv", "/Movies/Interstellar.2014.mkv", "3840×2160", "HEVC", "DTS · 6ch", "23.98 fps", "Hardware + FFmpeg fallback"),
                onAdjustAudioDelay = {},
                onSetVolumeBoost = {},
                onSwitchSoftwareDecoding = {},
                onDismiss = {}
            )
        }

        // Downloads screen (rendered last to avoid DataStore contention across @Test methods)
        org.robolectric.shadows.ShadowChoreographer.setPaused(false)
        val torrentEngine = AndroidTorrentEngine(c, prefs, Json { ignoreUnknownKeys = true })
        val downloadsVm = DownloadsViewModel(torrentEngine)
        render("downloads") {
            DownloadsScreen(
                incomingMagnetOrUri = null,
                onIncomingConsumed = {},
                onWatchFile = {},
                bottomBarPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                viewModel = downloadsVm
            )
        }
    }

    @Test
    fun adaptiveIcons() {
        val bg = androidx.core.content.ContextCompat.getDrawable(c, com.vela.player.R.drawable.ic_launcher_background)!!
        val fg = androidx.core.content.ContextCompat.getDrawable(c, com.vela.player.R.drawable.ic_launcher_foreground)!!
        val mono = androidx.core.content.ContextCompat.getDrawable(c, com.vela.player.R.drawable.ic_launcher_monochrome)!!
        val splash = androidx.core.content.ContextCompat.getDrawable(c, com.vela.player.R.drawable.ic_splash_logo)!!

        // 1. Full 108dp adaptive canvas (324x324) + safe-zone 66dp circle guide
        val fullSize = 324
        val fullBmp = Bitmap.createBitmap(fullSize, fullSize, Bitmap.Config.ARGB_8888)
        Canvas(fullBmp).apply {
            bg.setBounds(0, 0, fullSize, fullSize)
            bg.draw(this)
            fg.setBounds(0, 0, fullSize, fullSize)
            fg.draw(this)
            val guidePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                style = android.graphics.Paint.Style.STROKE
                strokeWidth = 2f
                color = android.graphics.Color.argb(120, 100, 220, 255)
            }
            // 66dp safe-zone circle inside 108dp canvas => radius = 33/108 * fullSize
            drawCircle(fullSize / 2f, fullSize / 2f, fullSize * (33f / 108f), guidePaint)
        }
        saveBitmap(fullBmp, "kino-icon-safezone")

        // 2. Samsung One UI squircle mask sheet: large (192px) + medium (96px) + small (54px) on dark wallpaper
        val sheet = Bitmap.createBitmap(420, 240, Bitmap.Config.ARGB_8888)
        val sheetCanvas = Canvas(sheet)
        sheetCanvas.drawColor(android.graphics.Color.parseColor("#181A22"))

        fun drawMaskedIcon(targetX: Float, targetY: Float, iconPx: Int) {
            // Adaptive launcher displays central 72dp of the 108dp canvas (1.5x zoom)
            val layerSize = (iconPx * 108f / 72f).toInt()
            val raw = Bitmap.createBitmap(layerSize, layerSize, Bitmap.Config.ARGB_8888)
            Canvas(raw).apply {
                bg.setBounds(0, 0, layerSize, layerSize)
                bg.draw(this)
                fg.setBounds(0, 0, layerSize, layerSize)
                fg.draw(this)
            }
            val cropOffset = (layerSize - iconPx) / 2
            val cropped = Bitmap.createBitmap(raw, cropOffset, cropOffset, iconPx, iconPx)

            val masked = Bitmap.createBitmap(iconPx, iconPx, Bitmap.Config.ARGB_8888)
            val mc = Canvas(masked)
            val path = android.graphics.Path()
            // One UI squircle approximation (rounded square with ~34% corner radius)
            val r = iconPx * 0.34f
            path.addRoundRect(0f, 0f, iconPx.toFloat(), iconPx.toFloat(), r, r, android.graphics.Path.Direction.CW)
            mc.clipPath(path)
            mc.drawBitmap(cropped, 0f, 0f, null)

            sheetCanvas.drawBitmap(masked, targetX, targetY, null)
        }

        drawMaskedIcon(24f, 24f, 192)
        drawMaskedIcon(240f, 24f, 96)
        drawMaskedIcon(240f, 144f, 54)
        drawMaskedIcon(318f, 144f, 44)
        saveBitmap(sheet, "kino-icon-oneui")

        // 3. Monochrome themed icon preview (Material You dark gold-tinted pill)
        val monoBmp = Bitmap.createBitmap(216, 216, Bitmap.Config.ARGB_8888)
        Canvas(monoBmp).apply {
            drawColor(android.graphics.Color.parseColor("#181A22"))
            val pillPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.parseColor("#2A1F0A")
            }
            drawCircle(108f, 108f, 92f, pillPaint)
            val layerSize = 276
            val off = (216 - layerSize) / 2
            mono.mutate().setTint(android.graphics.Color.parseColor("#F4B844"))
            mono.setBounds(off, off, off + layerSize, off + layerSize)
            mono.draw(this)
        }
        saveBitmap(monoBmp, "kino-icon-mono")

        // 4. Splash logo on #000000
        val splashBmp = Bitmap.createBitmap(216, 216, Bitmap.Config.ARGB_8888)
        Canvas(splashBmp).apply {
            drawColor(android.graphics.Color.BLACK)
            splash.setBounds(0, 0, 216, 216)
            splash.draw(this)
        }
        saveBitmap(splashBmp, "kino-splash-logo")
    }
}
