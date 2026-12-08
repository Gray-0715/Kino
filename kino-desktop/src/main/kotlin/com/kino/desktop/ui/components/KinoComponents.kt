package com.kino.desktop.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.PointerMatcher
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.onClick
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.zIndex
import com.kino.desktop.ui.theme.KinoCrimson
import com.kino.desktop.ui.theme.KinoCrimsonDeep
import com.kino.desktop.ui.theme.KinoCrimsonHover
import com.kino.desktop.ui.theme.KinoMotion
import com.kino.desktop.ui.theme.KinoRedGlow
import com.kino.desktop.ui.theme.LocalReducedMotion
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Byte-budgeted LRU image cache with bounded off-UI decoding, Skia downscaling,
 * and in-flight deduplication so large Windows libraries scroll smoothly at 60+ fps.
 */
@OptIn(ExperimentalCoroutinesApi::class)
private object ImageMemoryCache {
    private const val MAX_CACHE_BYTES = 96L * 1024L * 1024L // 96 MB decoded bitmap budget
    private val decodeDispatcher = Dispatchers.IO.limitedParallelism(4)

    private data class CachedEntry(
        val lastModifiedMs: Long,
        val bitmap: ImageBitmap,
        val approxBytes: Long
    )

    private val lock = Any()
    private var currentBytes = 0L
    private val lru = object : LinkedHashMap<String, CachedEntry>(128, 0.75f, true) {}
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<ImageBitmap?>>()

    fun peek(path: String, maxDimensionPx: Int): ImageBitmap? {
        val key = "$path@$maxDimensionPx"
        return synchronized(lock) { lru[key]?.bitmap }
    }

    suspend fun load(path: String, maxDimensionPx: Int): ImageBitmap? {
        val key = "$path@$maxDimensionPx"
        val existing = inFlight[key]
        if (existing != null) return existing.await()

        val deferred = CompletableDeferred<ImageBitmap?>()
        val prev = inFlight.putIfAbsent(key, deferred)
        if (prev != null) return prev.await()

        try {
            val result = withContext(decodeDispatcher) {
                val f = File(path)
                if (!f.isFile) return@withContext null
                val mtime = f.lastModified()
                val cached = synchronized(lock) { lru[key] }
                if (cached != null && cached.lastModifiedMs == mtime) {
                    return@withContext cached.bitmap
                }
                val bmp = decodeScaledBitmap(f, maxDimensionPx) ?: return@withContext null
                val approxBytes = bmp.width.toLong() * bmp.height.toLong() * 4L
                synchronized(lock) {
                    val replaced = lru.put(key, CachedEntry(mtime, bmp, approxBytes))
                    if (replaced != null) currentBytes -= replaced.approxBytes
                    currentBytes += approxBytes
                    val it = lru.entries.iterator()
                    while (currentBytes > MAX_CACHE_BYTES && it.hasNext()) {
                        val eldest = it.next()
                        if (eldest.key == key) break
                        currentBytes -= eldest.value.approxBytes
                        it.remove()
                    }
                }
                bmp
            }
            deferred.complete(result)
            return result
        } catch (_: Throwable) {
            deferred.complete(null)
            return null
        } finally {
            inFlight.remove(key, deferred)
        }
    }

    private fun decodeScaledBitmap(file: File, maxDimensionPx: Int): ImageBitmap? = runCatching {
        val bytes = file.readBytes()
        if (bytes.isEmpty()) return null
        SkiaImage.makeFromEncoded(bytes).use { src ->
            val maxSide = maxOf(src.width, src.height)
            if (maxSide <= maxDimensionPx || maxDimensionPx <= 0) {
                return src.toComposeImageBitmap()
            }
            val scale = maxDimensionPx.toFloat() / maxSide.toFloat()
            val targetW = (src.width * scale).toInt().coerceAtLeast(1)
            val targetH = (src.height * scale).toInt().coerceAtLeast(1)
            Surface.makeRasterN32Premul(targetW, targetH).use { surface ->
                Paint().use { paint ->
                    surface.canvas.drawImageRect(
                        src,
                        Rect.makeWH(src.width.toFloat(), src.height.toFloat()),
                        Rect.makeWH(targetW.toFloat(), targetH.toFloat()),
                        SamplingMode.MITCHELL,
                        paint,
                        true
                    )
                }
                surface.makeImageSnapshot().use { scaled ->
                    scaled.toComposeImageBitmap()
                }
            }
        }
    }.getOrNull()
}

@Composable
fun KinoMediaImage(
    path: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    showPlaceholderIcon: Boolean = true,
    maxDimensionPx: Int = 640
) {
    val reducedMotion = LocalReducedMotion.current
    var bitmap by remember(path, maxDimensionPx) {
        mutableStateOf(if (path.isNullOrBlank()) null else ImageMemoryCache.peek(path, maxDimensionPx))
    }
    var isDecoding by remember(path, maxDimensionPx) {
        mutableStateOf(!path.isNullOrBlank() && bitmap == null)
    }

    LaunchedEffect(path, maxDimensionPx) {
        if (path.isNullOrBlank()) {
            bitmap = null
            isDecoding = false
            return@LaunchedEffect
        }
        val loaded = ImageMemoryCache.load(path, maxDimensionPx)
        bitmap = loaded
        isDecoding = false
    }

    val imageAlpha by animateFloatAsState(
        targetValue = if (bitmap != null) 1f else 0f,
        animationSpec = if (reducedMotion) tween(0) else tween(KinoMotion.DEFAULT_MS, easing = FastOutSlowInEasing),
        label = "media_image_alpha"
    )

    Box(
        modifier = modifier.background(
            Brush.linearGradient(colors = listOf(Color(0xFF1A1A22), Color(0xFF0E0E14)))
        ),
        contentAlignment = Alignment.Center
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = contentDescription,
                contentScale = contentScale,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = imageAlpha }
            )
        } else if (isDecoding) {
            ShimmerBox(modifier = Modifier.fillMaxSize(), shape = RoundedCornerShape(0.dp))
        } else if (showPlaceholderIcon) {
            Icon(
                imageVector = Icons.Rounded.Movie,
                contentDescription = null,
                tint = Color(0xFF3E4152),
                modifier = Modifier.size(32.dp)
            )
        }
    }
}

@Composable
fun KinoPrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(14.dp),
    contentPadding: PaddingValues = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
    content: @Composable RowScope.() -> Unit
) {
    val reducedMotion = LocalReducedMotion.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val pressed by interactionSource.collectIsPressedAsState()
    val focused by interactionSource.collectIsFocusedAsState()

    val glowElevation by animateDpAsState(
        targetValue = when {
            !enabled || reducedMotion -> 0.dp
            pressed -> 4.dp
            hovered || focused -> 16.dp
            else -> 10.dp
        },
        animationSpec = if (reducedMotion) tween(0) else tween(KinoMotion.FAST_MS),
        label = "primary_btn_glow"
    )
    val topColor = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant
        pressed -> KinoCrimsonDeep
        hovered -> KinoCrimsonHover
        else -> KinoCrimsonHover
    }
    val bottomColor = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant
        pressed -> KinoCrimsonDeep
        hovered -> KinoCrimson
        else -> KinoCrimson
    }

    Box(
        modifier = modifier
            .heightIn(min = 44.dp)
            .shadow(
                elevation = glowElevation,
                shape = shape,
                ambientColor = KinoRedGlow,
                spotColor = KinoRedGlow
            )
            .clip(shape)
            .background(Brush.verticalGradient(colors = listOf(topColor, bottomColor)))
            .border(
                width = if (focused || hovered) 1.dp else 0.5.dp,
                color = if (enabled) Color.White.copy(alpha = if (focused) 0.55f else 0.16f) else Color.Transparent,
                shape = shape
            )
            .hoverable(interactionSource, enabled = enabled)
            .combinedClickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            )
            .padding(contentPadding),
        contentAlignment = Alignment.Center
    ) {
        CompositionLocalProvider(LocalContentColor provides if (enabled) Color.White else MaterialTheme.colorScheme.onSurfaceVariant) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                content = content
            )
        }
    }
}

@Composable
fun AnimatedProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    height: Dp = 4.dp,
    trackColor: Color = Color.White.copy(alpha = 0.22f),
    fillColor: Color = MaterialTheme.colorScheme.primary
) {
    val reducedMotion = LocalReducedMotion.current
    val clamped = progress.coerceIn(0f, 1f)
    val animated by animateFloatAsState(
        targetValue = clamped,
        animationSpec = if (reducedMotion) tween(0) else spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "progress_bar"
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(CircleShape)
            .background(trackColor)
    ) {
        if (animated > 0.005f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(animated)
                    .height(height)
                    .shadow(elevation = 6.dp, shape = CircleShape, ambientColor = KinoRedGlow, spotColor = KinoRedGlow)
                    .clip(CircleShape)
                    .background(fillColor)
            )
        }
    }
}

/**
 * Full-width interactive row card (episode rows, downloads, folders) with subtle surface
 * brightening + soft red border/glow on hover and ZERO scaling so rows never stick out past list edges.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun InteractiveRowCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onContextAction: (() -> Unit)? = null,
    shape: Shape = RoundedCornerShape(16.dp),
    isHighlighted: Boolean = false,
    content: @Composable () -> Unit
) {
    val reducedMotion = LocalReducedMotion.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()
    val active = hovered || focused

    val borderColor by animateColorAsState(
        targetValue = when {
            active -> KinoCrimson.copy(alpha = 0.85f)
            isHighlighted -> MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
            else -> MaterialTheme.colorScheme.outlineVariant
        },
        animationSpec = if (reducedMotion) tween(0) else tween(KinoMotion.FAST_MS),
        label = "row_border"
    )
    val hoverOverlay by animateColorAsState(
        targetValue = when {
            active -> Color.White.copy(alpha = 0.045f)
            isHighlighted -> KinoCrimson.copy(alpha = 0.09f)
            else -> Color.Transparent
        },
        animationSpec = if (reducedMotion) tween(0) else tween(KinoMotion.FAST_MS),
        label = "row_hover_bg"
    )
    val glowElevation by animateDpAsState(
        targetValue = if (active && !reducedMotion) 10.dp else 0.dp,
        animationSpec = if (reducedMotion) tween(0) else tween(KinoMotion.FAST_MS),
        label = "row_glow"
    )

    var baseModifier = modifier
        .shadow(
            elevation = glowElevation,
            shape = shape,
            ambientColor = KinoRedGlow,
            spotColor = KinoRedGlow
        )
        .clip(shape)
        .background(MaterialTheme.colorScheme.surface)
        .background(hoverOverlay)
        .border(if (active || isHighlighted) 1.5.dp else 1.dp, borderColor, shape)
        .hoverable(interactionSource)
        .combinedClickable(
            interactionSource = interactionSource,
            indication = null,
            role = Role.Button,
            onClick = onClick,
            onLongClick = onContextAction
        )

    if (onContextAction != null) {
        baseModifier = baseModifier.onClick(
            matcher = PointerMatcher.mouse(PointerButton.Secondary),
            onClick = onContextAction
        )
    }

    Box(modifier = baseModifier) {
        content()
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PressScaleCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onContextAction: (() -> Unit)? = null,
    shape: Shape = RoundedCornerShape(16.dp),
    hoverScale: Float = 1.04f,
    content: @Composable () -> Unit
) {
    val reducedMotion = LocalReducedMotion.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()
    val highlighted = hovered || focused

    val scale by animateFloatAsState(
        targetValue = when {
            reducedMotion -> 1f
            pressed -> 0.975f
            highlighted -> hoverScale
            else -> 1f
        },
        animationSpec = if (reducedMotion) tween(0) else tween(KinoMotion.DEFAULT_MS, easing = FastOutSlowInEasing),
        label = "card_press_scale"
    )
    val glowBorder by animateColorAsState(
        targetValue = if (highlighted) KinoRedGlow else Color.Transparent,
        animationSpec = if (reducedMotion) tween(0) else tween(KinoMotion.DEFAULT_MS),
        label = "card_glow_border"
    )
    val glowElevation by animateDpAsState(
        targetValue = if (highlighted && !reducedMotion) 14.dp else 0.dp,
        animationSpec = if (reducedMotion) tween(0) else tween(KinoMotion.DEFAULT_MS),
        label = "card_glow_elevation"
    )

    var baseModifier = modifier
        .zIndex(if (highlighted) 1f else 0f)
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .shadow(
            elevation = glowElevation,
            shape = shape,
            ambientColor = KinoRedGlow,
            spotColor = KinoRedGlow
        )
        .border(1.5.dp, glowBorder, shape)
        .clip(shape)
        .hoverable(interactionSource)
        .combinedClickable(
            interactionSource = interactionSource,
            indication = null,
            role = Role.Button,
            onClick = onClick,
            onLongClick = onContextAction
        )

    if (onContextAction != null) {
        baseModifier = baseModifier.onClick(
            matcher = PointerMatcher.mouse(PointerButton.Secondary),
            onClick = onContextAction
        )
    }

    Box(modifier = baseModifier) {
        content()
    }
}

@Composable
fun NewBadge(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary
    ) {
        Text(
            text = "New",
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
        )
    }
}

@Composable
fun ShimmerBox(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(16.dp)
) {
    val reducedMotion = LocalReducedMotion.current
    val baseColor = MaterialTheme.colorScheme.surfaceVariant
    val highlightColor = MaterialTheme.colorScheme.surfaceContainerHighest
    if (reducedMotion) {
        Box(modifier = modifier.clip(shape).background(baseColor))
        return
    }
    val transition = rememberInfiniteTransition(label = "shimmer")
    val offset by transition.animateFloat(
        initialValue = -300f,
        targetValue = 900f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "shimmer_x"
    )
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(baseColor, highlightColor, baseColor),
                    start = Offset(offset, 0f),
                    end = Offset(offset + 260f, 180f)
                )
            )
    )
}

@Composable
fun HomeSkeletonLoader(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        ShimmerBox(modifier = Modifier.fillMaxWidth().height(320.dp), shape = RoundedCornerShape(24.dp))
        ShimmerBox(modifier = Modifier.width(180.dp).height(22.dp), shape = RoundedCornerShape(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            repeat(5) {
                ShimmerBox(modifier = Modifier.width(172.dp).height(228.dp), shape = RoundedCornerShape(16.dp))
            }
        }
    }
}

@Composable
fun KinoEmptyState(
    icon: ImageVector,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.size(72.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(34.dp)
                )
            }
        }
        Spacer(Modifier.height(20.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(24.dp))
            Button(
                onClick = onAction,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(actionLabel)
            }
        }
    }
}

@Composable
fun EditMediaMetadataDialog(
    initialTitle: String,
    initialSeason: Int?,
    initialEpisode: Int?,
    initialEpisodeTitle: String?,
    initialIsMovie: Boolean,
    fileName: String,
    onDismiss: () -> Unit,
    onSave: (title: String, season: Int?, episode: Int?, episodeTitle: String?, isMovie: Boolean) -> Unit
) {
    var title by remember { mutableStateOf(initialTitle) }
    var isMovie by remember { mutableStateOf(initialIsMovie) }
    var seasonText by remember { mutableStateOf(initialSeason?.toString() ?: "1") }
    var episodeText by remember { mutableStateOf(initialEpisode?.toString() ?: "1") }
    var epTitle by remember { mutableStateOf(initialEpisodeTitle ?: "") }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.widthIn(min = 380.dp, max = 500.dp).fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text("Edit details", style = MaterialTheme.typography.headlineSmall)
                Text(
                    text = fileName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2
                )

                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(if (isMovie) "Movie title" else "Series name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Mark as movie", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Places this video on the Movies shelf",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = isMovie, onCheckedChange = { isMovie = it })
                }

                if (!isMovie) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        OutlinedTextField(
                            value = seasonText,
                            onValueChange = { seasonText = it.filter { ch -> ch.isDigit() }.take(2) },
                            label = { Text("Season") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = episodeText,
                            onValueChange = { episodeText = it.filter { ch -> ch.isDigit() }.take(3) },
                            label = { Text("Episode") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    OutlinedTextField(
                        value = epTitle,
                        onValueChange = { epTitle = it },
                        label = { Text("Episode title (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) { Text("Cancel") }
                    Button(
                        onClick = {
                            onSave(
                                title.trim().ifEmpty { initialTitle },
                                if (isMovie) null else seasonText.toIntOrNull() ?: 1,
                                if (isMovie) null else episodeText.toIntOrNull() ?: 1,
                                if (isMovie) null else epTitle.trim().takeIf { it.isNotEmpty() },
                                isMovie
                            )
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) { Text("Save changes") }
                }
            }
        }
    }
}
