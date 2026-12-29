package dev.pinpoint

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import org.json.JSONArray
import org.json.JSONObject

internal enum class Plane {
    Actor,
    Background,
    Shading,
    Text,
}

// Parse once off the drawing thread. Interpolate the desktop samples at the
// display's refresh rate, including on long transitions and high-refresh screens.
internal class Track(private val values: FloatArray, private val relative: Boolean = false) {
    fun offset(t: Float, axis: Int, extent: Float) = at(t, axis) * if (relative) extent else 1f

    fun at(time: Float, property: Int = 0): Float {
        val offset = time.coerceIn(0f, 1f) * (SAMPLES - 1)
        val i = offset.toInt()
        val base = property * SAMPLES + i
        val a = values[base]
        return if (i == SAMPLES - 1) a else a + (values[base + 1] - a) * (offset - i)
    }

    companion object {
        const val SAMPLES = 61
    }
}

internal data class PageMotion(
    val layers: Map<Plane, Track> = emptyMap(),
    val curl: Track? = null,
    val angled: Boolean = false,
)

internal data class Transition(
    val ms: Int,
    val previousAbove: Boolean = false,
    val previous: PageMotion = PageMotion(),
    val current: PageMotion = PageMotion(),
    val dissolve: Boolean = false,
) {
    companion object {
        // The common case needs just one GPU alpha, without allocating frame tables.
        fun simple(a: Slide, b: Slide): Transition? {
            fun Slide.linearFade() =
                json.str("transition") == "fade" &&
                    json.str("transition_layer") in listOf("Default", "All") &&
                    json.str("transition_mode") == "Both" &&
                    json.str("transition_easing") == "linear"
            fun Slide.duration() = json.getInt("transition_duration_ms").takeIf { it > 0 } ?: 800
            return if (a.linearFade() && b.linearFade())
                Transition(maxOf(a.duration(), b.duration()), dissolve = true)
            else null
        }

        fun sample(
            a: Slide,
            b: Slide,
            back: Boolean,
            outgoing: String = "",
            incoming: String = "",
        ): Transition {
            val request = JSONArray().put(a.json).put(b.json).put(back).put(outgoing).put(incoming)
            val data = JSONObject(Core.request("motion\n$request"))
            val ms = data.getInt("ms")
            if (ms == 0) return Transition(0)
            val curls = data.getJSONArray("curls")
            val frames = data.getJSONArray("frames")
            fun page(side: Int): PageMotion {
                if (curls.length() > 0) {
                    val periods =
                        FloatArray(Track.SAMPLES) {
                            curls.getJSONArray(it).getDouble(side).toFloat()
                        }
                    return PageMotion(
                        curl = if (periods.any { it != 0f }) Track(periods) else null,
                        angled = curls.getJSONArray(0).getDouble(side + 2) != 0.0,
                    )
                }
                val layers = mutableMapOf<Plane, Track>()
                val identity = floatArrayOf(0f, 0f, 1f, 1f, 0f, 0f, 0f, 1f)
                for (plane in Plane.entries) {
                    val samples = FloatArray(Track.SAMPLES * identity.size)
                    var changed = false
                    for (i in 0 until Track.SAMPLES) {
                        val values =
                            frames.getJSONArray(i).getJSONArray(side).getJSONArray(plane.ordinal)
                        for (k in identity.indices) {
                            val value = values.getDouble(k).toFloat()
                            samples[k * Track.SAMPLES + i] = value
                            if (value != identity[k]) changed = true
                        }
                    }
                    if (changed)
                        layers[plane] = Track(samples, (if (side == 0) a else b).legacy == null)
                }
                return PageMotion(layers)
            }
            return Transition(ms, data.getBoolean("above"), page(0), page(1))
        }
    }
}

internal fun Modifier.layer(track: Track?, time: () -> Float): Modifier =
    if (track == null) this
    else
        graphicsLayer {
            val t = time()
            translationX = track.offset(t, 0, size.width)
            translationY = track.offset(t, 1, size.height)
            scaleX = track.at(t, 2)
            scaleY = track.at(t, 3)
            rotationZ = track.at(t, 4)
            rotationX = track.at(t, 5)
            rotationY = track.at(t, 6)
            if (rotationX != 0f || rotationY != 0f)
                cameraDistance = 2f * maxOf(size.width, size.height).coerceAtLeast(1f) / density
            alpha = track.at(t, 7).coerceIn(0f, 1f)
        }
