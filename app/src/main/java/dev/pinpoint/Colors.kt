package dev.pinpoint

import kotlin.math.roundToInt

// GTK uses CSS RGBA order. Android drawing APIs take packed ARGB.
internal fun slideColor(input: String): Int? {
    val value = input.trim().lowercase()
    if (value.startsWith('#')) {
        val hex =
            when (value.length) {
                4,
                5 -> value.drop(1).map { "$it$it" }.joinToString("")
                7,
                9 -> value.drop(1)
                else -> return null
            }
        if (!hex.all { it in "0123456789abcdef" }) return null
        val packed = hex.toLong(16).toInt()
        return if (hex.length == 6) packed or 0xff000000.toInt() else Integer.rotateRight(packed, 8)
    }
    if ((value.startsWith("rgb(") || value.startsWith("rgba(")) && value.endsWith(')')) {
        val fields = value.substringAfter('(').dropLast(1).split(',', limit = 5)
        if (fields.size != (if (value.startsWith("rgba")) 4 else 3)) return null
        var argb = 0xff000000.toInt()
        for ((i, raw) in fields.withIndex()) {
            val part = raw.trim()
            val number =
                part.removeSuffix("%").toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
            val range = if (part.endsWith('%')) 100.0 else if (i == 3) 1.0 else 255.0
            val byte = ((number / range).coerceIn(0.0, 1.0) * 255).roundToInt()
            argb =
                if (i == 3) (argb and 0xffffff) or (byte shl 24)
                else argb or (byte shl (16 - i * 8))
        }
        return argb
    }
    return when (value) {
        "transparent" -> 0
        "green" -> 0xff008000.toInt()
        "grey",
        "gray" -> 0xff808080.toInt()
        "orange" -> 0xffffa500.toInt()
        "purple" -> 0xff800080.toInt()
        "pink" -> 0xffffc0cb.toInt()
        "brown" -> 0xffa52a2a.toInt()
        else -> runCatching { android.graphics.Color.parseColor(value) }.getOrNull()
    }
}
