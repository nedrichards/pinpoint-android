package dev.pinpoint

import android.graphics.Typeface
import android.text.TextPaint
import android.text.style.MetricAffectingSpan

internal const val POINT = 96f / 72f

internal fun weightOf(value: String): Int? =
    when (value.lowercase().replace("-", "")) {
        "thin" -> 100
        "ultralight",
        "extralight" -> 200
        "light" -> 300
        "semilight" -> 350
        "book" -> 380
        "regular",
        "normal" -> 400
        "medium" -> 500
        "semibold",
        "demibold" -> 600
        "bold" -> 700
        "ultrabold",
        "extrabold" -> 800
        "black",
        "heavy" -> 900
        "ultraheavy" -> 1000
        else -> value.toIntOrNull()?.takeIf { it in 1..1000 }
    }

internal data class SlideFont(
    val family: String,
    val weight: Int,
    val italic: Boolean,
    val pixels: Float,
) {
    fun face(): Typeface {
        val base = Typeface.create(family, Typeface.NORMAL)
        val fallback =
            when {
                family.contains("mono", true) -> Typeface.MONOSPACE
                family.contains("serif", true) && !family.contains("sans", true) -> Typeface.SERIF
                else -> Typeface.SANS_SERIF
            }
        return Typeface.create(if (base == Typeface.DEFAULT) fallback else base, weight, italic)
    }
}

internal fun slideFont(description: String): SlideFont {
    val words = description.trim().split(Regex("\\s+")).toMutableList()
    val last = words.last()
    val size = last.removeSuffix("px").toFloatOrNull()?.takeIf { it.isFinite() && it > 0 }
    if (size != null) words.removeAt(words.lastIndex)
    val pixels = size?.let { if (last.endsWith("px")) it else it * POINT } ?: 60f
    var weight = 400
    var italic = false
    while (words.isNotEmpty()) {
        val word = words.last().lowercase()
        when {
            word == "italic" || word == "oblique" -> italic = true
            word.toIntOrNull() != null -> break
            else -> weight = weightOf(word) ?: break
        }
        words.removeAt(words.lastIndex)
    }
    val family = words.joinToString(" ").substringBefore(',').trim().ifEmpty { "sans-serif" }
    return SlideFont(family, weight, italic, pixels.coerceIn(1f, 4096f))
}

internal class FontSpan(private val change: TextPaint.() -> Unit) : MetricAffectingSpan() {
    override fun updateDrawState(tp: TextPaint) = tp.change()

    override fun updateMeasureState(tp: TextPaint) = tp.change()
}
