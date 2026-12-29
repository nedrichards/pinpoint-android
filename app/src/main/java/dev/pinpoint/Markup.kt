package dev.pinpoint

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.*
import android.util.Xml
import java.io.StringReader
import org.xmlpull.v1.XmlPullParser

/** Pango uses XML whitespace inside tags and preserves whitespace in text nodes. */
internal fun slideText(source: String, markup: Boolean): CharSequence {
    if (!markup || ('<' !in source && '&' !in source)) return source
    val result = SpannableStringBuilder()
    val open = ArrayDeque<Pair<Int, List<Any>>>()
    val parser = Xml.newPullParser()
    return try {
        parser.setInput(StringReader("<markup>$source</markup>"))
        while (true) {
            when (parser.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.TEXT -> result.append(parser.text)
                XmlPullParser.START_TAG -> open.addLast(result.length to parser.styles())
                XmlPullParser.END_TAG -> {
                    val (start, styles) = open.removeLast()
                    if (result.length > start)
                        for (span in styles) result.setSpan(
                            span,
                            start,
                            result.length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                }
            }
        }
        result
    } catch (_: org.xmlpull.v1.XmlPullParserException) {
        source
    } catch (_: java.io.IOException) {
        source
    }
}

private fun XmlPullParser.styles(): List<Any> = buildList {
    when (name) {
        "b" -> add(StyleSpan(Typeface.BOLD))
        "i" -> add(StyleSpan(Typeface.ITALIC))
        "s" -> add(StrikethroughSpan())
        "u" -> add(UnderlineSpan())
        "tt" -> add(TypefaceSpan("monospace"))
        "big" -> add(RelativeSizeSpan(1.2f))
        "small" -> add(RelativeSizeSpan(1 / 1.2f))
        "sup",
        "sub" -> {
            add(if (name == "sup") SuperscriptSpan() else SubscriptSpan())
            add(RelativeSizeSpan(1 / 1.2f))
        }
        "span" ->
            for (i in 0 until attributeCount) {
                val value = getAttributeValue(i)
                when (getAttributeName(i)) {
                    "color",
                    "foreground",
                    "fgcolor" -> slideColor(value)?.let { add(ForegroundColorSpan(it)) }
                    "background",
                    "bgcolor" -> slideColor(value)?.let { add(BackgroundColorSpan(it)) }
                    "family",
                    "font_family",
                    "face" -> add(TypefaceSpan(value))
                    "weight" ->
                        weightOf(value)?.let { w ->
                            add(
                                FontSpan {
                                    typeface =
                                        Typeface.create(typeface, w, typeface?.isItalic == true)
                                }
                            )
                        }
                    "letter_spacing",
                    "rise" -> {
                        val spacing = getAttributeName(i) == "letter_spacing"
                        value.toIntOrNull()?.let {
                            val px = (it * POINT / 1024f).coerceIn(-4096f, 4096f)
                            add(
                                FontSpan {
                                    if (spacing) letterSpacing = px / textSize.coerceAtLeast(1f)
                                    else baselineShift -= px.toInt()
                                }
                            )
                        }
                    }
                    "alpha",
                    "fgalpha" -> {
                        val unit = if (value.endsWith("%")) 100f else 65535f
                        value
                            .removeSuffix("%")
                            .toFloatOrNull()
                            ?.takeIf { it in 0f..unit }
                            ?.let { v -> add(FontSpan { alpha = (255 * v / unit).toInt() }) }
                    }
                    "style" ->
                        if (value == "italic" || value == "oblique") add(StyleSpan(Typeface.ITALIC))
                    "underline" -> if (value != "none") add(UnderlineSpan())
                    "strikethrough" -> if (value == "true") add(StrikethroughSpan())
                    "size",
                    "font_size" ->
                        when (value) {
                            "xx-large" -> add(RelativeSizeSpan(1.728f))
                            "x-large" -> add(RelativeSizeSpan(1.44f))
                            "large",
                            "larger" -> add(RelativeSizeSpan(1.2f))
                            "small",
                            "smaller" -> add(RelativeSizeSpan(1 / 1.2f))
                            "x-small" -> add(RelativeSizeSpan(1 / 1.44f))
                            "xx-small" -> add(RelativeSizeSpan(1 / 1.728f))
                            else -> {
                                val amount =
                                    value.removeSuffix("%").removeSuffix("pt").toFloatOrNull()
                                        ?: continue
                                if (value.endsWith("%")) {
                                    if (amount in 1f..1000f) add(RelativeSizeSpan(amount / 100f))
                                } else {
                                    val px =
                                        amount * POINT / if (value.endsWith("pt")) 1f else 1024f
                                    if (px in 1f..4096f) add(FontSpan { textSize = px })
                                }
                            }
                        }
                }
            }
    }
}
