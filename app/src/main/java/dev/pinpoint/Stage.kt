package dev.pinpoint

import android.graphics.*
import android.net.Uri
import android.text.*
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.caverock.androidsvg.SVG
import kotlin.math.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.*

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

    fun draw(canvas: Canvas, w: Float, h: Float, pixelScale: Float) {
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
        canvas.drawRect(
            x - pad,
            y - pad,
            x + tw + pad,
            y + th + pad,
            Paint().apply {
                color = color(j.str("shading_color"))
                alpha = (255 * j.getDouble("shading_opacity")).toInt().coerceIn(0, 255)
            },
        )
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(scale, scale)
        layout.draw(canvas)
        canvas.restore()
    }
}

@Composable
private fun CameraFeed(s: Slide) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = remember {
        PreviewView(ctx).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
    }
    AndroidView({ view }, Modifier.fillMaxSize())
    DisposableEffect(owner, s) {
        val future = ProcessCameraProvider.getInstance(ctx)
        var preview: Preview? = null
        var provider: ProcessCameraProvider? = null
        var active = true
        future.addListener(
            {
                if (active)
                    runCatching {
                        val p = future.get()
                        provider = p
                        val back = CameraSelector.DEFAULT_BACK_CAMERA
                        val selector =
                            if (p.hasCamera(back)) back else CameraSelector.DEFAULT_FRONT_CAMERA
                        fun bind(builder: Preview.Builder) {
                            val useCase = builder.build()
                            useCase.setSurfaceProvider(view.surfaceProvider)
                            p.bindToLifecycle(owner, selector, useCase)
                            preview = useCase
                        }
                        val resolution = s.json.getJSONObject("camera_resolution")
                        val width = resolution.getInt("width")
                        val height = resolution.getInt("height")
                        val fps = s.json.getInt("camera_framerate")
                        try {
                            val builder = Preview.Builder()
                            if (width > 0 && height > 0)
                                builder.setResolutionSelector(
                                    ResolutionSelector.Builder()
                                        .setResolutionStrategy(
                                            ResolutionStrategy(
                                                android.util.Size(width, height),
                                                ResolutionStrategy
                                                    .FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                                            )
                                        )
                                        .build()
                                )
                            if (fps > 0) builder.setTargetFrameRate(android.util.Range(fps, fps))
                            bind(builder)
                        } catch (_: IllegalArgumentException) {
                            bind(Preview.Builder())
                        }
                    }
            },
            ctx.mainExecutor,
        )
        onDispose {
            active = false
            preview?.let { provider?.unbind(it) }
        }
    }
}

@Composable
private fun slideBitmap(type: String, uri: Uri): State<Result<Bitmap>?> {
    val ctx = LocalContext.current
    return produceState<Result<Bitmap>?>(null, uri, type) {
        value =
            withContext(Dispatchers.IO) {
                runCatching {
                    if (type == "Svg") {
                        val svg =
                            ctx.contentResolver.openInputStream(uri)!!.use {
                                SVG.getFromInputStream(it)
                            }
                        val ratio = svg.documentAspectRatio.takeIf { it > 0 } ?: 1f
                        val w = min(2048f, 2048f * ratio).toInt().coerceAtLeast(1)
                        val h = (w / ratio).toInt().coerceIn(1, 2048)
                        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                            svg.renderToCanvas(Canvas(it))
                        }
                    } else
                        ImageDecoder.decodeBitmap(
                            ImageDecoder.createSource(ctx.contentResolver, uri)
                        ) { decoder, info, _ ->
                            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                            decoder.setTargetSampleSize(
                                ceil(max(info.size.width, info.size.height) / 2560.0)
                                    .toInt()
                                    .coerceAtLeast(1)
                            )
                        }
                }
            }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun Media(s: Slide, uri: Uri?, bitmap: Bitmap?, live: Boolean, paused: Boolean) {
    val ctx = LocalContext.current
    val scale = s.json.str("background_scale")
    if (
        s.type == "Camera" &&
            !paused &&
            live &&
            ctx.checkSelfPermission(android.Manifest.permission.CAMERA) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
    )
        CameraFeed(s)
    if (uri == null) return
    if (s.type == "Video") {
        if (!live) return
        val player =
            remember(uri) {
                ExoPlayer.Builder(ctx).build().apply {
                    setMediaItem(MediaItem.fromUri(uri))
                    prepare()
                }
            }
        DisposableEffect(player) { onDispose { player.release() } }
        AndroidView(
            {
                (android.view.LayoutInflater.from(it).inflate(R.layout.video, null) as PlayerView)
                    .apply {
                        useController = false
                        resizeMode =
                            when (scale) {
                                "Fill" -> 4
                                "Stretch" -> 3
                                else -> 0
                            }
                    }
            },
            Modifier.fillMaxSize(),
            update = {
                it.player = player
                player.playWhenReady = !paused
            },
        )
        return
    }
    bitmap?.let {
        val pos = s.json.str("background_position")
        val align = Alignment { image, stage, _ -> androidImageOffset(pos, image, stage) }
        Image(
            it.asImageBitmap(),
            null,
            Modifier.fillMaxSize(),
            alignment = align,
            contentScale =
                when (scale) {
                    "Fill" -> ContentScale.Crop
                    "Stretch" -> ContentScale.FillBounds
                    "Unscaled" -> ContentScale.Inside
                    else -> ContentScale.Fit
                },
        )
    }
}

private fun Modifier.layer(state: JSONObject?) =
    if (state == null) this
    else
        graphicsLayer {
            translationX = state.getDouble("x").toFloat() * size.width / 1024
            translationY = state.getDouble("y").toFloat() * size.height / 1024
            rotationX = state.getDouble("angle_x").toFloat()
            rotationY = state.getDouble("angle_y").toFloat()
            rotationZ = state.getDouble("angle").toFloat()
            scaleX = state.getDouble("scale_x").toFloat()
            scaleY = state.getDouble("scale_y").toFloat()
            alpha = state.getDouble("opacity").toFloat().coerceIn(0f, 1f)
        }

private fun Slide.plainFade() =
    json.str("transition") == "fade" &&
        json.str("transition_layer") in listOf("Default", "All") &&
        json.str("transition_mode") == "Both" &&
        json.str("transition_easing") == "linear"

private fun Slide.fadeDuration() = json.getInt("transition_duration_ms").takeIf { it > 0 } ?: 800

internal fun Slide.turnsPage(incoming: Boolean, backwards: Boolean): Boolean {
    if (json.str("transition_mode") == (if (incoming) "Out" else "In")) return false
    return when (json.str("transition")) {
        "page-curl-both" -> true
        "page-curl" -> incoming == backwards
        else -> false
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
    val ctx = LocalContext.current
    val window = LocalWindowInfo.current.containerSize
    // A second advance interrupts the current transition. Settle directly on
    // the latest request instead of rewinding to the last completed slide.
    var settled by remember(d) { mutableIntStateOf(index) }
    var running by remember(d) { mutableStateOf(false) }
    val old = remember(d, index, live) { if (live && !running) settled else index }
    val progress = remember(d, index, live) { Animatable(if (old == index) 1f else 0f) }
    val turnOut = old != index && d.slides[old].turnsPage(false, index < old)
    val turnIn = old != index && d.slides[index].turnsPage(true, index < old)
    val pageTurn = turnOut || turnIn
    var frames by remember(d, index, live) { mutableStateOf<List<JSONArray>>(emptyList()) }
    val fade =
        remember(d, index, live) {
            old != index && d.slides[old].plainFade() && d.slides[index].plainFade()
        }
    // Keep the decoded image attached to the asset across slide changes. Two
    // pages sharing a background must never fade through a placeholder.
    fun imageKey(i: Int): Pair<Uri, String>? {
        val slide = d.slides[i]
        if (slide.type != "Image" && slide.type != "Svg") return null
        return (override ?: d.files[slide.asset])?.let { it to slide.type }
    }
    val current = imageKey(index)
    val transitioning by remember(progress) { derivedStateOf { progress.value < 1f } }
    val previous = if (transitioning) imageKey(old) else null
    val images = mutableMapOf<Pair<Uri, String>, State<Result<Bitmap>?>>()
    for (asset in listOfNotNull(current, previous).distinct()) {
        images[asset] = key(d, asset) { slideBitmap(asset.second, asset.first) }
    }
    val incomingImage = images[current]
    LaunchedEffect(d, index, live) {
        running = old != index
        if (fade) {
            // A failed decode is ready too: show the stage colour. Bound the
            // wait so a stalled provider cannot hold up a live presentation.
            if (incomingImage != null && incomingImage.value == null)
                withTimeoutOrNull(500L) {
                    snapshotFlow { incomingImage.value }.first { it != null }
                }
            // Keep the bottom slide opaque. Fading both layers reveals the
            // black stage halfway through, even for two identical backgrounds.
            val duration = maxOf(d.slides[old].fadeDuration(), d.slides[index].fadeDuration())
            progress.animateTo(1f, tween(duration, easing = LinearEasing))
        } else if (pageTurn) {
            // A page curl uses the mesh for the entire transition. Its other
            // page stays still, so no JSON layer samples are needed.
            val duration =
                listOfNotNull(old.takeIf { turnOut }, index.takeIf { turnIn }).maxOf { i ->
                    val j = d.slides[i].json
                    j.getInt("transition_duration_ms").takeIf { it > 0 }
                        ?: if (j.str("transition") == "page-curl") 2000 else 1000
                }
            progress.animateTo(1f, tween(duration, easing = LinearEasing))
        } else if (old != index) {
            val motion =
                withContext(Dispatchers.Default) {
                    listOf(index, old).map { i ->
                        val s = d.slides[i]
                        val legacy =
                            runCatching {
                                    s.legacy
                                        ?.let { d.files[it] }
                                        ?.let {
                                            ctx.contentResolver
                                                .openInputStream(it)
                                                ?.bounded(1048576)
                                        }
                                }
                                .getOrNull()
                                .orEmpty()
                        JSONObject(
                            Core.request(
                                "motion\n" +
                                    JSONArray()
                                        .put(s.json)
                                        .put(i == index)
                                        .put(index < old)
                                        .put(legacy)
                            )
                        )
                    }
                }
            frames = motion.map { it.getJSONArray("frames") }
            progress.animateTo(1f, tween(motion.maxOf { it.getInt("ms") }, easing = LinearEasing))
        }
        settled = index
        running = false
    }
    Box(modifier.clipToBounds().background(androidx.compose.ui.graphics.Color.Black)) {
        val step by
            remember(progress) {
                derivedStateOf {
                    if ((pageTurn || fade) && progress.value < 1f) 0
                    else (progress.value * 60).toInt()
                }
            }
        val preparing = step < 60 && !fade && !pageTurn && frames.isEmpty()
        // The turning page must be on top of the stationary page in either direction.
        val curling = turnOut && (!turnIn || old < index)
        val layers =
            when {
                step >= 60 || index == old -> listOf(index)
                curling -> listOf(index, old)
                else -> listOf(old, index)
            }
        for (i in layers) key(i) {
            val s = d.slides[i]
            val uri = override ?: d.files[s.asset]
            val bitmap = images[if (i == index) current else previous]?.value?.getOrNull()
            val caption = remember(s) { Caption(s) }
            val state =
                if (step < 60 && !s.json.str("transition").startsWith("page-curl"))
                    frames.getOrNull(if (i == index) 0 else 1)?.getJSONObject(step)
                else null
            val base = color(if (s.type == "Color") s.background else s.json.str("stage_color"))
            val transition = s.json.str("transition")
            val turn = step < 60 && (if (i == index) turnIn else turnOut)
            Box(
                Modifier.fillMaxSize()
                    // Mount the incoming image early, but never show it at
                    // full opacity while the native frames are being prepared.
                    .graphicsLayer {
                        alpha =
                            when {
                                i != index -> 1f
                                preparing -> 0f
                                fade -> progress.value
                                else -> 1f
                            }
                    }
                    .curl(turn, bitmap, transition == "page-curl-both") {
                        if (i == index) 1.0 - progress.value else progress.value.toDouble()
                    }
                    .layer(state?.getJSONObject("actor"))
                    .background(androidx.compose.ui.graphics.Color(base))
                    .semantics {
                        if (i == index)
                            contentDescription =
                                listOf(
                                        caption.body.toString().replace('\u00a0', ' '),
                                        s.json.str("visual_description"),
                                    )
                                    .filter { it.isNotBlank() }
                                    .joinToString(". ")
                    }
            ) {
                Box(Modifier.fillMaxSize().layer(state?.getJSONObject("background"))) {
                    Media(s, uri, bitmap, live && i == (if (preparing) old else index), paused)
                }
                Canvas(Modifier.fillMaxSize().layer(state?.getJSONObject("foreground"))) {
                    val scale =
                        if (preview)
                            minOf(
                                size.width / window.width.coerceAtLeast(1),
                                size.height / window.height.coerceAtLeast(1),
                            )
                        else 1f
                    drawIntoCanvas { caption.draw(it.nativeCanvas, size.width, size.height, scale) }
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
    canvas.drawColor(color(if (s.type == "Color") s.background else s.json.str("stage_color")))
    if (s.type == "Image")
        d.files[s.asset]?.let { uri ->
            val bitmap =
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) {
                    decoder,
                    info,
                    _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetSampleSize(
                        ceil(max(info.size.width, info.size.height) / 640.0)
                            .toInt()
                            .coerceAtLeast(1)
                    )
                }
            val target = RectF(0f, 0f, 320f, 180f)
            val matrix =
                Matrix().apply {
                    setRectToRect(
                        RectF(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat()),
                        target,
                        Matrix.ScaleToFit.CENTER,
                    )
                }
            canvas.drawBitmap(bitmap, matrix, null)
        }
    Caption(s)
        .draw(canvas, 320f, 180f, 320f / ctx.resources.displayMetrics.widthPixels.coerceAtLeast(1))
    file.outputStream().use { thumbnail.compress(Bitmap.CompressFormat.PNG, 100, it) }
}

// Match pinpoint_core::render::background_rect, including oversized fill crops.
internal fun androidImageOffset(position: String, image: IntSize, stage: IntSize) =
    IntOffset(
        when {
            position.endsWith("Left") -> (stage.width * .05f).roundToInt()
            position.endsWith("Right") -> (stage.width * .95f).roundToInt() - image.width
            else -> (stage.width - image.width) / 2
        },
        when {
            position.startsWith("Top") -> (stage.height * .05f).roundToInt()
            position.startsWith("Bottom") -> (stage.height * .95f).roundToInt() - image.height
            else -> (stage.height - image.height) / 2
        },
    )
