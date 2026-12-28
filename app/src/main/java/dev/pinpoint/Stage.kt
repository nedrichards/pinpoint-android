package dev.pinpoint

import android.graphics.*
import android.net.Uri
import android.text.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntSize
import kotlin.math.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

private fun color(name: String, fallback: Int = Color.BLACK) = slideColor(name) ?: fallback

private class Caption(s: Slide) {
    val j = s.json
    val font = j.str("font")
    val paint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = color(j.str("text_color"), Color.WHITE)
            textSize =
                Regex("""[0-9]+(?:\.[0-9]+)?""")
                    .findAll(font)
                    .lastOrNull()
                    ?.value
                    ?.toFloatOrNull()
                    ?.coerceIn(1f, 512f) ?: 60f
            typeface =
                Typeface.create(
                    when {
                        font.contains("mono", true) -> "monospace"
                        font.startsWith("serif", true) -> "serif"
                        else -> "sans-serif"
                    },
                    (if (font.contains("bold", true)) 1 else 0) +
                        (if (font.contains("italic", true)) 2 else 0),
                )
        }
    val body = slideText(s.text, j.getBoolean("use_markup"))
    val layout =
        StaticLayout.Builder.obtain(
                body,
                0,
                body.length,
                paint,
                ceil(Layout.getDesiredWidth(body, paint)).toInt().coerceIn(1, 32768),
            )
            .setAlignment(
                when (j.str("text_align")) {
                    "Center" -> Layout.Alignment.ALIGN_CENTER
                    "Right" -> Layout.Alignment.ALIGN_OPPOSITE
                    else -> Layout.Alignment.ALIGN_NORMAL
                }
            )
            .setIncludePad(false)
            .build()

    fun draw(canvas: Canvas, w: Float, h: Float, pixelScale: Float, plane: Plane? = null) {
        if (body.isEmpty()) return
        // Only previews scale the audience pixels. Full-size text may shrink to fit.
        val scale = minOf(pixelScale, w * .8f / layout.width, h * .8f / layout.height)
        val tw = layout.width * scale
        val th = layout.height * scale
        val pos = j.str("text_position")
        val x =
            when {
                "Left" in pos -> w * .05f
                "Right" in pos -> w * .95f - tw
                else -> (w - tw) / 2
            }
        val y =
            when {
                "Top" in pos -> h * .05f
                "Bottom" in pos -> h * .95f - th
                else -> (h - th) / 2
            }
        val pad = w * .01f
        if (plane != Plane.Text)
            canvas.drawRect(
                x - pad,
                y - pad,
                x + tw + pad,
                y + th + pad,
                Paint().apply {
                    color = color(j.str("shading_color"))
                    alpha = (alpha * j.getDouble("shading_opacity")).toInt().coerceIn(0, 255)
                },
            )
        if (plane == Plane.Shading) return
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(scale, scale)
        layout.draw(canvas)
        canvas.restore()
    }
}

private class PreparedTransition(
    val motion: Transition,
    val previous: BackgroundImage?,
    val current: BackgroundImage?,
)

// Provider I/O belongs to a cancellable producer, not the animation coroutine.
// Even a provider that ignores cancellation cannot block slide navigation.
@Composable
private fun transitionFiles(d: Deck, from: Slide, to: Slide): State<Map<String, String>?>? {
    val paths = listOfNotNull(from.legacy, to.legacy).distinct().filter { it in d.files }
    if (paths.isEmpty()) return null
    val resolver = LocalContext.current.contentResolver
    return produceState<Map<String, String>?>(null, d, paths) {
        value =
            withContext(Dispatchers.IO) {
                paths.associateWith { path ->
                    runCatching {
                            resolver.openInputStream(d.files.getValue(path))?.bounded(1048576)
                        }
                        .getOrNull()
                        .orEmpty()
                }
            }
    }
}

@Composable
fun Stage(
    d: Deck,
    index: Int,
    modifier: Modifier,
    live: Boolean = false,
    paused: Boolean = false,
    override: Uri? = null,
    preview: Boolean = !live,
) {
    val window = LocalWindowInfo.current.containerSize
    // A second advance interrupts the current transition. Settle directly on
    // the latest request instead of rewinding to the last completed slide.
    var settled by remember(d) { mutableIntStateOf(index) }
    var running by remember(d) { mutableStateOf(false) }
    val old = remember(d, index, live) { if (live && !running) settled else index }
    val progress = remember(d, index, live) { Animatable(if (old == index) 1f else 0f) }
    val from = d.slides[old]
    val to = d.slides[index]
    val moving by remember(progress) { derivedStateOf { progress.value < 1f } }
    fun asset(i: Int): Pair<Uri, String>? {
        val s = d.slides[i]
        return (override ?: d.files[s.asset])?.let { it to s.type }
    }
    val current = asset(index)
    val previous = if (moving) asset(old) else null
    val images = mutableMapOf<Pair<Uri, String>, State<Result<BackgroundImage>?>>()
    for (id in listOfNotNull(current, previous).distinct()) {
        images[id] = key(d, id) { slideBitmap(id.second, id.first) }
    }
    val frame = remember(d) { LiveFrame() }
    val incoming = images[current]
    val outgoing = images[previous]
    val files = if (moving) key(progress) { transitionFiles(d, from, to) } else null
    var prepared by remember(progress) { mutableStateOf<PreparedTransition?>(null) }
    var late by remember(progress) { mutableStateOf(false) }
    // A transition owns its two immutable page inputs. A provider completing
    // late must never change a partially drawn page or invalidate a curled sheet.
    LaunchedEffect(progress) {
        running = old != index
        if (running) {
            fun ready() =
                (incoming == null || incoming.value != null) &&
                    (files == null || files.value != null)
            if (!ready()) withTimeoutOrNull(500L) { snapshotFlow { ready() }.first { it } }
            val custom = files?.value.orEmpty()
            val motion =
                Transition.simple(from, to)
                    ?: withContext(Dispatchers.Default) {
                        Transition.sample(
                            from,
                            to,
                            index < old,
                            custom[from.legacy].orEmpty(),
                            custom[to.legacy].orEmpty(),
                        )
                    }
            late = incoming != null && incoming.value == null
            prepared =
                PreparedTransition(
                    motion,
                    frame.freeze() ?: outgoing?.value?.getOrNull(),
                    incoming?.value?.getOrNull(),
                )
            if (motion.ms == 0) progress.snapTo(1f)
            else progress.animateTo(1f, tween(motion.ms, easing = LinearEasing))
            prepared = null
        }
        settled = index
        running = false
    }
    val pair = if (moving) prepared else null
    val motion = pair?.motion
    val preparing = moving && motion == null
    val layers =
        when {
            !moving -> listOf(index)
            motion?.previousAbove == true -> listOf(index, old)
            else -> listOf(old, index)
        }
    val time = remember(progress) { { progress.value } }
    Box(modifier.clipToBounds().background(androidx.compose.ui.graphics.Color.Black)) {
        for (i in layers) key(d, i) {
            val target = i == index
            val s = d.slides[i]
            val uri = override ?: d.files[s.asset]
            val bitmap =
                when {
                    pair != null -> if (target) pair.current else pair.previous
                    target -> incoming?.value?.getOrNull()
                    else -> outgoing?.value?.getOrNull()
                }
            val page = if (target) motion?.current else motion?.previous
            val caption = remember(s) { Caption(s) }
            val turn = page?.curl
            val base = color(s.json.str("stage_color"))
            Box(
                Modifier.fillMaxSize()
                    .graphicsLayer {
                        alpha =
                            when {
                                !target -> 1f
                                preparing -> 0f
                                motion?.dissolve == true -> time()
                                else -> 1f
                            }
                    }
                    .curl(turn != null, bitmap?.pixels, page?.angled == true) {
                        turn!!.at(time()).toDouble()
                    }
                    .layer(page?.layers?.get(Plane.Actor), time)
                    .background(androidx.compose.ui.graphics.Color(base))
                    .semantics {
                        if (target)
                            contentDescription =
                                listOf(
                                        caption.body.toString().replace('\u00a0', ' '),
                                        s.json.str("visual_description"),
                                    )
                                    .filter { it.isNotBlank() }
                                    .joinToString(". ")
                    }
            ) {
                val reveal = remember(progress, late) { Animatable(if (target && late) 0f else 1f) }
                if (late && !moving && bitmap != null) {
                    LaunchedEffect(bitmap) { reveal.animateTo(1f, tween(160)) }
                }
                Box(
                    Modifier.fillMaxSize()
                        .layer(page?.layers?.get(Plane.Background), time)
                        .clipToBounds()
                ) {
                    if (s.type == "Color")
                        Box(
                            Modifier.fillMaxSize()
                                .background(
                                    androidx.compose.ui.graphics.Color(color(s.background, base))
                                )
                        )
                    else
                        Media(
                            s,
                            uri,
                            bitmap,
                            live && (if (preparing) !target else target) && turn == null,
                            paused,
                            frame,
                        ) {
                            reveal.value
                        }
                }
                for (plane in listOf(Plane.Shading, Plane.Text)) {
                    Canvas(Modifier.fillMaxSize().layer(page?.layers?.get(plane), time)) {
                        val scale =
                            if (preview)
                                minOf(
                                    size.width / window.width.coerceAtLeast(1),
                                    size.height / window.height.coerceAtLeast(1),
                                )
                            else 1f
                        drawIntoCanvas {
                            caption.draw(it.nativeCanvas, size.width, size.height, scale, plane)
                        }
                    }
                }
            }
        }
    }
}

internal class CurlPage {
    var texture: Bitmap? = null
    val points = FloatArray(33 * 33 * 2)
    val colors = IntArray(33 * 33)
    val order = ShortArray(32 * 32 * 6)
    val uv = FloatArray(points.size)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    fun bind(bitmap: Bitmap) {
        texture = bitmap
        paint.shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        for (i in colors.indices) {
            uv[2 * i] = (i % 33) * bitmap.width / 32f
            uv[2 * i + 1] = (i / 33) * bitmap.height / 32f
        }
    }

    fun draw(canvas: Canvas, period: Double, both: Boolean) {
        val bitmap = checkNotNull(texture)
        val mesh =
            Core.mesh(
                bitmap.width.toFloat(),
                bitmap.height.toFloat(),
                period.coerceIn(0.0, 1.0),
                if (both) 15.0 else 0.0,
                order,
            )
        for (i in colors.indices) {
            points[2 * i] = mesh[3 * i]
            points[2 * i + 1] = mesh[3 * i + 1]
            val c = (mesh[3 * i + 2] * 255).toInt().coerceIn(0, 255)
            colors[i] = Color.rgb(c, c, c)
        }
        // A curled sheet overlaps itself. Preserve the core's back-to-front
        // triangle order so the hidden winding cannot cover the visible fold.
        canvas.drawVertices(
            Canvas.VertexMode.TRIANGLES,
            points.size,
            points,
            0,
            uv,
            0,
            colors,
            0,
            order,
            0,
            order.size,
            paint,
        )
    }
}

@Composable
private fun Modifier.curl(
    active: Boolean,
    image: Bitmap?,
    both: Boolean,
    period: () -> Double,
): Modifier {
    if (!active) return this
    val cache = remember(image) { CurlPage() }
    return drawWithContent {
        val width = size.width.toInt()
        val height = size.height.toInt()
        if (width <= 0 || height <= 0) return@drawWithContent
        val original = drawContext.canvas
        // Capture once. Keeping the pixels immutable lets HWUI reuse the GPU
        // texture across frames rather than uploading the whole page each time.
        cache.texture?.takeIf { it.width == width && it.height == height }
            ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                drawContext.canvas = androidx.compose.ui.graphics.Canvas(it.asImageBitmap())
                try {
                    drawContent()
                } finally {
                    drawContext.canvas = original
                }
                cache.bind(it)
            }
        cache.draw(original.nativeCanvas, period(), both)
    }
}

fun writeThumbnail(ctx: android.content.Context, d: Deck, file: java.io.File) {
    val s = d.slides.first()
    val thumbnail = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(thumbnail)
    val base = color(s.json.str("stage_color"))
    canvas.drawColor(base)
    if (s.type == "Color") canvas.drawColor(color(s.background, base))
    d.files[s.asset]?.let { uri ->
        runCatching { decodeBackground(ctx, s.type, uri, 640) }
            .getOrNull()
            ?.let { image ->
                drawBackground(canvas, s, image, IntSize(320, 180), Paint(Paint.FILTER_BITMAP_FLAG))
            }
    }
    Caption(s)
        .draw(canvas, 320f, 180f, 320f / ctx.resources.displayMetrics.widthPixels.coerceAtLeast(1))
    file.outputStream().use { thumbnail.compress(Bitmap.CompressFormat.PNG, 100, it) }
}
