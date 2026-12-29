package dev.pinpoint

import android.graphics.*
import android.net.Uri
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import com.caverock.androidsvg.SVG
import kotlin.math.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Decoding is bounded independently of layout. In particular, Unscaled uses
// source pixels, even when the raster was downsampled or an SVG was enlarged.
internal class BackgroundImage(
    val pixels: Bitmap,
    val intrinsic: IntSize = IntSize(pixels.width, pixels.height),
)

// Held only by the stage that owns the active Android view. Freeze its last
// visible frame before removing the view, including for software page curls.
internal class LiveFrame {
    var capture: (() -> BackgroundImage?)? = null

    fun freeze(): BackgroundImage? = runCatching { capture?.invoke() }.getOrNull()
}

@Composable
private fun CameraFeed(s: Slide, frame: LiveFrame) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = remember {
        PreviewView(ctx).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
    }
    var dimensions by remember(s) { mutableStateOf<IntSize?>(null) }
    AndroidView({ view }, Modifier.mediaPlacement(s, dimensions, dimensions != null, true))
    DisposableEffect(owner, s) {
        frame.capture = {
            view.bitmap?.let { BackgroundImage(it, dimensions ?: IntSize(it.width, it.height)) }
        }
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
                            useCase.resolutionInfo?.let { info ->
                                val crop = info.cropRect
                                dimensions =
                                    if (info.rotationDegrees % 180 == 0)
                                        IntSize(crop.width(), crop.height())
                                    else IntSize(crop.height(), crop.width())
                            }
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
            frame.capture = null
            active = false
            preview?.let { provider?.unbind(it) }
        }
    }
}

internal fun decodeBackground(
    ctx: android.content.Context,
    type: String,
    uri: Uri,
    limit: Int,
): BackgroundImage {
    if (type == "Video") {
        val reader = android.media.MediaMetadataRetriever()
        try {
            reader.setDataSource(ctx, uri)
            val bound = min(limit, 1280)
            val pixels =
                requireNotNull(
                    reader.getScaledFrameAtTime(
                        0,
                        android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        bound,
                        bound,
                    )
                )
            val originalWidth =
                reader
                    .extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    ?.toIntOrNull()
            val originalHeight =
                reader
                    .extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    ?.toIntOrNull()
            val scale = max(originalWidth ?: 0, originalHeight ?: 0).coerceAtLeast(1)
            val natural =
                if (scale <= bound) IntSize(pixels.width, pixels.height)
                else
                    backgroundSize(
                        "Fit",
                        IntSize(pixels.width, pixels.height),
                        IntSize(scale, scale),
                    )
            return BackgroundImage(pixels, natural)
        } finally {
            reader.release()
        }
    }
    if (type == "Svg") {
        val svg = ctx.contentResolver.openInputStream(uri)!!.use { SVG.getFromInputStream(it) }
        val ratio = svg.documentAspectRatio.takeIf { it > 0 } ?: 1f
        val bound = min(2048, limit).toFloat()
        val w = min(bound, bound * ratio).toInt().coerceAtLeast(1)
        val h = (w / ratio).toInt().coerceIn(1, bound.toInt())
        val pixels =
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                svg.renderToCanvas(Canvas(it))
            }
        val natural =
            if (svg.documentWidth > 0 && svg.documentHeight > 0)
                IntSize(
                    svg.documentWidth.roundToInt().coerceAtLeast(1),
                    svg.documentHeight.roundToInt().coerceAtLeast(1),
                )
            else IntSize(w, h)
        return BackgroundImage(pixels, natural)
    }
    var original = IntSize.Zero
    val pixels =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) {
            decoder,
            info,
            _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            original = IntSize(info.size.width, info.size.height)
            val size = backgroundSize("Unscaled", original, IntSize(limit, limit))
            decoder.setTargetSize(size.width, size.height)
        }
    return BackgroundImage(pixels, original)
}

@Composable
internal fun slideBitmap(type: String, uri: Uri): State<Result<BackgroundImage>?> {
    val ctx = LocalContext.current
    return produceState<Result<BackgroundImage>?>(null, uri, type) {
        value =
            withContext(Dispatchers.IO) { runCatching { decodeBackground(ctx, type, uri, 2560) } }
    }
}

internal fun backgroundSize(scale: String, image: IntSize, stage: IntSize): IntSize {
    if (image.width <= 0 || image.height <= 0 || stage.width <= 0 || stage.height <= 0)
        return IntSize.Zero
    if (scale == "Stretch") return stage
    val x = stage.width.toFloat() / image.width
    val y = stage.height.toFloat() / image.height
    val factor =
        when (scale) {
            "Fill" -> max(x, y)
            "Unscaled" -> minOf(1f, x, y)
            else -> min(x, y)
        }
    return IntSize(
        (image.width * factor).roundToInt().coerceAtLeast(1),
        (image.height * factor).roundToInt().coerceAtLeast(1),
    )
}

internal fun drawBackground(
    canvas: Canvas,
    s: Slide,
    image: BackgroundImage,
    stage: IntSize,
    paint: Paint,
) {
    val size = backgroundSize(s.json.str("background_scale"), image.intrinsic, stage)
    val pos = androidImageOffset(s.json.str("background_position"), size, stage)
    canvas.drawBitmap(
        image.pixels,
        null,
        Rect(pos.x, pos.y, pos.x + size.width, pos.y + size.height),
        paint,
    )
}

@Composable
private fun Video(s: Slide, uri: Uri, paused: Boolean, frame: LiveFrame) {
    val ctx = LocalContext.current
    val texture = remember(uri) { android.view.TextureView(ctx) }
    var dimensions by remember(uri) { mutableStateOf<IntSize?>(null) }
    var ready by remember(uri) { mutableStateOf(false) }
    val player = remember(uri) { ExoPlayer.Builder(ctx).build() }
    DisposableEffect(player) {
        player.addListener(
            object : androidx.media3.common.Player.Listener {
                override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                    if (videoSize.width > 0 && videoSize.height > 0)
                        dimensions =
                            IntSize(
                                (videoSize.width * videoSize.pixelWidthHeightRatio)
                                    .roundToInt()
                                    .coerceAtLeast(1),
                                videoSize.height,
                            )
                }

                override fun onRenderedFirstFrame() {
                    ready = true
                }

                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    ready = false
                }
            }
        )
        frame.capture = {
            dimensions
                ?.takeIf { ready && texture.isAvailable }
                ?.let {
                    val size = backgroundSize("Unscaled", it, IntSize(1920, 1920))
                    texture.getBitmap(size.width, size.height)?.let { pixels ->
                        BackgroundImage(pixels, it)
                    }
                }
        }
        player.repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE
        player.setVideoTextureView(texture)
        player.setMediaItem(MediaItem.fromUri(uri))
        player.prepare()
        onDispose {
            frame.capture = null
            player.clearVideoTextureView(texture)
            player.release()
        }
    }
    SideEffect { player.playWhenReady = !paused }
    AndroidView({ texture }, Modifier.mediaPlacement(s, dimensions, ready))
}

// CameraX crops into the view, so give it a surface with the feed's aspect
// ratio. A TextureView already stretches its raw video to the view bounds.
private fun Modifier.mediaPlacement(
    s: Slide,
    dimensions: IntSize?,
    ready: Boolean,
    camera: Boolean = false,
) = layout { measurable, constraints ->
    val stage = IntSize(constraints.maxWidth, constraints.maxHeight)
    val source = dimensions ?: stage
    val size = backgroundSize(s.json.str("background_scale"), source, stage)
    val offset = androidImageOffset(s.json.str("background_position"), size, stage)
    val buffer = if (camera) backgroundSize("Unscaled", source, IntSize(2048, 2048)) else stage
    val child =
        measurable.measure(androidx.compose.ui.unit.Constraints.fixed(buffer.width, buffer.height))
    layout(stage.width, stage.height) {
        child.placeWithLayer(offset.x, offset.y) {
            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
            scaleX = size.width.toFloat() / buffer.width.coerceAtLeast(1)
            scaleY = size.height.toFloat() / buffer.height.coerceAtLeast(1)
            alpha = if (ready) 1f else 0f
        }
    }
}

internal fun animatedGif(ctx: android.content.Context, uri: Uri) =
    ImageDecoder.decodeDrawable(ImageDecoder.createSource(ctx.contentResolver, uri)) {
        decoder,
        info,
        _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val size =
            backgroundSize(
                "Unscaled",
                IntSize(info.size.width, info.size.height),
                IntSize(1920, 1920),
            )
        decoder.setTargetSize(size.width, size.height)
    } as? android.graphics.drawable.AnimatedImageDrawable

@Composable
private fun drawGif(
    s: Slide,
    uri: Uri,
    poster: BackgroundImage,
    paused: Boolean,
    frame: LiveFrame,
): Boolean {
    val ctx = LocalContext.current
    val animation by
        produceState<android.graphics.drawable.AnimatedImageDrawable?>(null, uri) {
            value =
                withContext(Dispatchers.IO) { runCatching { animatedGif(ctx, uri) }.getOrNull() }
        }
    val drawable = animation ?: return false
    AndroidView(
        {
            android.widget.ImageView(it).apply {
                scaleType = android.widget.ImageView.ScaleType.FIT_XY
            }
        },
        Modifier.mediaPlacement(s, poster.intrinsic, true),
        update = { it.setImageDrawable(drawable) },
    )
    DisposableEffect(drawable, paused) {
        drawable.repeatCount = android.graphics.drawable.AnimatedImageDrawable.REPEAT_INFINITE
        if (!paused) drawable.start()
        frame.capture = {
            val pixels =
                androidx.core.graphics.createBitmap(
                    drawable.intrinsicWidth,
                    drawable.intrinsicHeight,
                )
            val bounds = drawable.copyBounds()
            try {
                drawable.setBounds(0, 0, pixels.width, pixels.height)
                drawable.draw(Canvas(pixels))
            } finally {
                drawable.bounds = bounds
            }
            BackgroundImage(pixels, poster.intrinsic)
        }
        onDispose {
            frame.capture = null
            drawable.stop()
        }
    }
    return true
}

@Composable
internal fun Media(
    s: Slide,
    uri: Uri?,
    bitmap: BackgroundImage?,
    live: Boolean,
    paused: Boolean,
    frame: LiveFrame,
    reveal: () -> Float,
) {
    val ctx = LocalContext.current
    if (
        s.type == "Camera" &&
            !paused &&
            live &&
            ctx.checkSelfPermission(android.Manifest.permission.CAMERA) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
    )
        CameraFeed(s, frame)
    if (
        s.type == "Gif" &&
            live &&
            uri != null &&
            bitmap != null &&
            key(uri) { drawGif(s, uri, bitmap, paused, frame) }
    )
        return
    // A static frame survives player teardown, previews and software curl capture.
    if (bitmap != null) {
        val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
        Canvas(Modifier.fillMaxSize()) {
            paint.alpha = (255 * reveal()).roundToInt()
            drawIntoCanvas {
                drawBackground(
                    it.nativeCanvas,
                    s,
                    bitmap,
                    IntSize(size.width.toInt(), size.height.toInt()),
                    paint,
                )
            }
        }
    }
    if (s.type == "Video" && live && uri != null) key(uri) { Video(s, uri, paused, frame) }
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
