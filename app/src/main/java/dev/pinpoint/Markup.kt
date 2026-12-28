package dev.pinpoint

import android.graphics.Color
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
                    "fgcolor" ->
                        runCatching { Color.parseColor(value) }
                            .getOrNull()
                            ?.let { add(ForegroundColorSpan(it)) }
                    "background",
                    "bgcolor" ->
                        runCatching { Color.parseColor(value) }
                            .getOrNull()
                            ?.let { add(BackgroundColorSpan(it)) }
                    "family",
                    "font_family",
                    "face" -> add(TypefaceSpan(value))
                    "weight" ->
                        if (
                            value in listOf("bold", "heavy", "ultrabold") ||
                                (value.toIntOrNull() ?: 0) >= 600
                        )
                            add(StyleSpan(Typeface.BOLD))
                    "style" ->
                        if (value == "italic" || value == "oblique") add(StyleSpan(Typeface.ITALIC))
                    "underline" -> if (value != "none") add(UnderlineSpan())
                    "strikethrough" -> if (value == "true") add(StrikethroughSpan())
                    "size" ->
                        when (value) {
                            "large",
                            "larger" -> add(RelativeSizeSpan(1.2f))
                            "small",
                            "smaller" -> add(RelativeSizeSpan(1 / 1.2f))
                            else ->
                                if (value.endsWith("%"))
                                    value
                                        .dropLast(1)
                                        .toFloatOrNull()
                                        ?.takeIf { it in 1f..1000f }
                                        ?.let { add(RelativeSizeSpan(it / 100f)) }
                        }
                }
            }
    }
}
