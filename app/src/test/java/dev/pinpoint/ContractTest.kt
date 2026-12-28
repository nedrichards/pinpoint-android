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
}
