package com.vela.player.widget

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.MutableStateFlow
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.vela.player.MainActivity
import com.vela.player.R
import com.vela.player.data.repository.LibraryRepository
import com.vela.player.domain.model.ContinueWatchingCard
import com.vela.player.playback.DynamicShortcutUpdater
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class WidgetContinueState(
    val fingerprint: String,
    val title: String,
    val subtitle: String,
    val isUpNext: Boolean,
    val progressFraction: Float,
    val thumbnailPath: String?
)

@Singleton
class ContinueWatchingWidgetUpdater @Inject constructor(
    @ApplicationContext private val context: Context,
    private val json: Json
) {
    fun saveState(card: ContinueWatchingCard?): Boolean {
        val file = stateFile(context)
        return runCatching {
            if (card == null) {
                val existed = file.exists()
                if (existed) {
                    file.delete()
                    revision.value++
                }
                existed
            } else {
                val payload = WidgetContinueState(
                    fingerprint = card.fingerprint,
                    title = card.title,
                    subtitle = card.subtitleLine,
                    isUpNext = card.isUpNext,
                    progressFraction = card.progressFraction,
                    thumbnailPath = card.backdropPath
                )
                val encoded = json.encodeToString(payload)
                val current = if (file.exists()) runCatching { file.readText() }.getOrNull() else null
                if (current == encoded) {
                    false
                } else {
                    file.writeText(encoded)
                    revision.value++
                    true
                }
            }
        }.getOrDefault(false)
    }

    suspend fun updateAllWidgets() {
        runCatching {
            ContinueWatchingWidget().updateAll(context)
            ContinueWatchingSmallWidget().updateAll(context)
        }
    }

    suspend fun syncFromRepository(repository: LibraryRepository) {
        val hero = repository.getMostRecentContinueTarget()
        saveState(hero)
        updateAllWidgets()
    }

    companion object {
        internal val revision = MutableStateFlow(0L)
        private val widgetJson = Json { ignoreUnknownKeys = true }

        fun stateFile(context: Context): File = File(context.filesDir, "widget_continue_state.json")

        fun readState(context: Context): WidgetContinueState? {
            val file = stateFile(context)
            if (!file.exists()) return null
            return runCatching {
                widgetJson.decodeFromString<WidgetContinueState>(file.readText())
            }.getOrNull()
        }
    }
}

private fun widgetBitmap(path: String): android.graphics.Bitmap? = runCatching {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, opts)
    opts.inSampleSize = 1
    while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize > 480) opts.inSampleSize *= 2
    opts.inJustDecodeBounds = false
    BitmapFactory.decodeFile(path, opts)
}.getOrNull()

class ContinueWatchingWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            val revision = ContinueWatchingWidgetUpdater.revision.collectAsState().value
            val state = remember(revision) { ContinueWatchingWidgetUpdater.readState(context) }
            val bitmap = remember(state?.thumbnailPath) { state?.thumbnailPath?.let(::widgetBitmap) }
            LargeWidgetContent(context = context, state = state, bitmap = bitmap)
        }
    }
}

class ContinueWatchingSmallWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            val revision = ContinueWatchingWidgetUpdater.revision.collectAsState().value
            val state = remember(revision) { ContinueWatchingWidgetUpdater.readState(context) }
            val bitmap = remember(state?.thumbnailPath) { state?.thumbnailPath?.let(::widgetBitmap) }
            SmallWidgetContent(context = context, state = state, bitmap = bitmap)
        }
    }
}

@Composable
internal fun LargeWidgetContent(
    context: Context,
    state: WidgetContinueState?,
    bitmap: android.graphics.Bitmap?
) {
    val tapIntent = buildResumeIntent(context, state?.fingerprint)

    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .cornerRadius(22.dp)
            .background(Color(0xFF14141A))
            .clickable(actionStartActivity(tapIntent))
    ) {
        if (state == null) {
            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = GlanceModifier
                        .size(40.dp)
                        .cornerRadius(10.dp)
                        .background(Color.Black),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        provider = ImageProvider(R.drawable.ic_launcher_foreground),
                        contentDescription = "Kino",
                        contentScale = ContentScale.Fit,
                        modifier = GlanceModifier.size(36.dp)
                    )
                }
                Spacer(GlanceModifier.height(6.dp))
                Text(
                    text = "Kino",
                    style = TextStyle(
                        color = ColorProvider(Color(0xFFE50914)),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                )
                Spacer(GlanceModifier.height(4.dp))
                Text(
                    text = "Tap to open your library",
                    style = TextStyle(
                        color = ColorProvider(Color(0xFF98A1B5)),
                        fontSize = 13.sp
                    )
                )
            }
        } else {
            if (bitmap != null) {
                Image(
                    provider = ImageProvider(bitmap),
                    contentDescription = state.title,
                    contentScale = ContentScale.Crop,
                    modifier = GlanceModifier.fillMaxSize()
                )
            }
            // Dark translucent scrim for legible text
            Box(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(Color(0x9E0A0A0D))
            ) {}

            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .padding(16.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                Text(
                    text = state.title,
                    maxLines = 1,
                    style = TextStyle(
                        color = ColorProvider(Color.White),
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold
                    )
                )
                Spacer(GlanceModifier.height(2.dp))
                Text(
                    text = state.subtitle,
                    maxLines = 1,
                    style = TextStyle(
                        color = ColorProvider(Color(0xFFD0D5E0)),
                        fontSize = 12.sp
                    )
                )
                Spacer(GlanceModifier.height(10.dp))

                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = GlanceModifier
                            .cornerRadius(12.dp)
                            .background(Color(0xFFE50914))
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = if (state.isUpNext) "▶  Play" else "▶  Resume",
                            style = TextStyle(
                                color = ColorProvider(Color.White),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        )
                    }
                    if (!state.isUpNext && state.progressFraction > 0f) {
                        Spacer(GlanceModifier.width(12.dp))
                        val pct = (state.progressFraction * 100).toInt().coerceIn(1, 100)
                        Text(
                            text = "$pct%",
                            style = TextStyle(
                                color = ColorProvider(Color(0xFFCBD1DE)),
                                fontSize = 12.sp
                            )
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun SmallWidgetContent(
    context: Context,
    state: WidgetContinueState?,
    bitmap: android.graphics.Bitmap?
) {
    val tapIntent = buildResumeIntent(context, state?.fingerprint)

    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .cornerRadius(20.dp)
            .background(Color(0xFF14141A))
            .clickable(actionStartActivity(tapIntent))
    ) {
        if (bitmap != null) {
            Image(
                provider = ImageProvider(bitmap),
                contentDescription = state?.title ?: "Kino",
                contentScale = ContentScale.Crop,
                modifier = GlanceModifier.fillMaxSize()
            )
            Box(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(Color(0xA60A0A0D))
            ) {}
        }

        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .padding(12.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            Box(
                modifier = GlanceModifier
                    .size(32.dp)
                    .cornerRadius(16.dp)
                    .background(Color(0xFFE50914)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "▶",
                    style = TextStyle(
                        color = ColorProvider(Color.White),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                )
            }
            Spacer(GlanceModifier.height(8.dp))
            Text(
                text = state?.title ?: "Kino",
                maxLines = 1,
                style = TextStyle(
                    color = ColorProvider(Color.White),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
            )
            Text(
                text = state?.subtitle ?: "Open library",
                maxLines = 1,
                style = TextStyle(
                    color = ColorProvider(Color(0xFFBAC1D0)),
                    fontSize = 11.sp
                )
            )
        }
    }
}

private fun buildResumeIntent(context: Context, fingerprint: String?): Intent {
    return Intent(context, MainActivity::class.java).apply {
        action = if (fingerprint != null) ACTION_RESUME_WIDGET else Intent.ACTION_MAIN
        if (fingerprint != null) {
            putExtra(DynamicShortcutUpdater.EXTRA_FINGERPRINT, fingerprint)
        }
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
}

const val ACTION_RESUME_WIDGET = "com.vela.player.action.RESUME_WIDGET"

class ContinueWatchingWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ContinueWatchingWidget()
}

class ContinueWatchingSmallWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ContinueWatchingSmallWidget()
}
