package dev.pinpoint

import java.io.File
import org.json.*
import org.junit.Assert.*
import org.junit.Test

class ContractTest {
    private fun read(file: String) = Deck("test", "Test", File(file).readText(), emptyMap())

    @Test
    fun pageCurlUsesTheCorrectSideInBothDirections() {
        fun slide(name: String, mode: String = "Both") =
            Slide(JSONObject().put("transition", name).put("transition_mode", mode), false)
        val single = slide("page-curl")
        val both = slide("page-curl-both")
        for (back in listOf(false, true)) {
            for (incoming in listOf(false, true)) {
                assertTrue(both.turnsPage(incoming, back))
                assertEquals(incoming == back, single.turnsPage(incoming, back))
                assertFalse(slide("fade").turnsPage(incoming, back))
                assertFalse(
                    slide("page-curl-both", if (incoming) "Out" else "In").turnsPage(incoming, back)
                )
            }
        }
    }

    @Test
    fun desktopFixture() {
        val d = read("../native/tests/fixtures/compatibility.pin")
        assertEquals(3, d.slides.size)
        assertEquals(2, d.slides[0].notes.lines().filter { it.isNotBlank() }.size)
        assertEquals("photo.JPG", d.slides[1].asset)
        assertTrue(d.slides.last().text.contains("-- this is text"))
        assertTrue(d.slides.last().json.str("command").isNotEmpty())
        assertEquals(720.0, d.target, 0.0)
    }

    @Test
    fun introduction() {
        val d = read("src/main/assets/introduction/introduction.pin")
        assertEquals(33, d.slides.size)
        assertEquals(listOf(2, 6, 21), d.refs["bowls.jpg"])
        val result = Deck("test", "Copy", d.timed(DoubleArray(33) { 12.0 }), emptyMap())
        assertEquals(d.target, result.target, 0.0)
        assertEquals(d.refs, result.refs)
        assertTrue(result.slides.all { it.json.getDouble("duration") == 12.0 })
        for (s in d.slides) {
            val motion =
                JSONObject(
                    Core.request("motion\n" + JSONArray().put(s.json).put(true).put(false).put(""))
                )
            assertEquals(61, motion.getJSONArray("frames").length())
        }
    }

    @Test
    fun paths() {
        assertTrue(safePath("assets/map.jpg"))
        for (p in
            listOf(
                "/etc/passwd",
                "../file",
                "sub/../file",
                "file:///x",
                "content://x",
                "",
            )) assertFalse(safePath(p))
    }

    @Test
    fun clock() {
        var time = 0L
        val t = Timing(2) { time }
        time = 8000
        t.record(1)
        time = 12000
        t.record(pause = true)
        time = 18000
        t.record(0, false)
        time = 22000
        t.record(pause = true)
        assertArrayEquals(doubleArrayOf(12.0, 4.0), t.seconds(), 0.0)
        assertEquals(16000L, t.elapsed())
    }

    @Test
    fun timingKeepsMetadataAndUnicode() {
        val source =
            "[duration=8]\n-- [top] [duration=3] [photo.jpg]\n東京 🎤\n#résumé\n-- [transition=spin]\nUnvisited\n"
        val d = Deck("test", "Unicode", source, emptyMap())
        val output = d.timed(doubleArrayOf(1.276, 0.0))
        assertTrue(output.contains("東京 🎤\n#résumé"))
        assertTrue(output.contains("[duration=1.276]"))
        assertTrue(output.contains("[duration=0]"))
        for (bad in listOf(-1.0, Double.NaN, Double.POSITIVE_INFINITY)) assertThrows(
            IllegalArgumentException::class.java
        ) {
            d.timed(doubleArrayOf(bad, 0.0))
        }
        assertThrows(IllegalArgumentException::class.java) { d.timed(doubleArrayOf(3.0)) }
    }

    @Test
    fun legacyValidationUsesDesktopGrammar() {
        val valid = File("../native/tests/fixtures/legacy-transition.json").readText()
        Core.request("legacy\n$valid")
        for (bad in listOf("[]", "[{}]", "{", "null")) assertThrows(
            IllegalArgumentException::class.java
        ) {
            Core.request("legacy\n$bad")
        }
    }

    @Test
    fun positionedImagesUseDesktopMargins() {
        val stage = androidx.compose.ui.unit.IntSize(1000, 600)
        val image = androidx.compose.ui.unit.IntSize(1200, 400)
        assertEquals(
            androidx.compose.ui.unit.IntOffset(-250, 170),
            androidImageOffset("BottomRight", image, stage),
        )
        assertEquals(
            androidx.compose.ui.unit.IntOffset(50, 30),
            androidImageOffset("TopLeft", image, stage),
        )
        assertEquals(
            androidx.compose.ui.unit.IntOffset(-100, 100),
            androidImageOffset("Center", image, stage),
        )
    }

    @Test
    fun inputMustBeBoundedUtf8() {
        assertThrows(IllegalArgumentException::class.java) { "xyz".byteInputStream().bounded(2) }
        assertThrows(java.nio.charset.CharacterCodingException::class.java) {
            byteArrayOf(-1).inputStream().bounded(1)
        }
    }

    @Test
    fun cssColors() {
        assertEquals(0x44112233, slideColor("#1234"))
        assertEquals(0x44112233, slideColor("#11223344"))
        assertEquals(0xff3584e4.toInt(), slideColor("rgb(53,132,228)"))
        assertEquals(0x80ff0000.toInt(), slideColor("rgba(100%,0%,0%,.5)"))
        assertNull(slideColor("rgb(NaN,0,0)"))
    }
}
