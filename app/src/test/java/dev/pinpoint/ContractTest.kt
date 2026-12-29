package dev.pinpoint

import java.io.File
import org.json.*
import org.junit.Assert.*
import org.junit.Test

class ContractTest {
    @Test
    fun conformance() {
        val deck = read("../native/tests/fixtures/conformance.pin")
        assertEquals(150.0, deck.target, 0.0)
        val (a, b) = deck.slides
        assertEquals("#112233", a.json.str("stage_color"))
        assertEquals(0.0, a.json.getDouble("duration"), 0.0)
        assertEquals(1.25, b.json.getDouble("duration"), 0.0)
        val stage = androidx.compose.ui.unit.IntSize(1600, 900)
        val image =
            backgroundSize(
                b.json.str("background_scale"),
                androidx.compose.ui.unit.IntSize(800, 600),
                stage,
            )
        assertEquals(androidx.compose.ui.unit.IntSize(1200, 900), image)
        assertEquals(200, androidImageOffset(b.json.str("background_position"), image, stage).x)
        val legacy = File("../native/tests/fixtures/legacy-transition.json").readText()
        val motion = Transition.sample(b, a, false, legacy)
        for (width in listOf(400f, 1600f)) {
            assertEquals(
                -256f,
                motion.previous.layers.getValue(Plane.Actor).offset(.5f, 0, width),
                .001f,
            )
            assertEquals(
                -width / 2,
                motion.current.layers.getValue(Plane.Actor).offset(.5f, 0, width),
                .001f,
            )
        }
    }

    @Test
    fun fontsAndMedia() {
        assertEquals(SlideFont("Sans", 600, true, 16f), slideFont("Sans Semi-Bold Oblique 12"))
        assertEquals(SlideFont("Font 2", 300, false, 12f), slideFont("Font 2 Light 12px"))
        val dir = File("../native/tests/fixtures/media-formats")
        for ((file, kind) in
            mapOf(
                "pinpoint-animated.gif" to "Gif",
                "pinpoint-vp8-vorbis.webm" to "Video",
                "pinpoint-h264-high.mp4" to "Video",
                "pinpoint-theora-vorbis.ogv" to "Video",
            )) {
            assertEquals(
                kind,
                mediaKind(File(dir, file).inputStream().use { it.readNBytes(64) }, "Image"),
            )
        }
        assertEquals("Svg", mediaKind("<?xml version='1.0'?> <svg/>".toByteArray(), "Image"))
        assertEquals("Image", mediaKind("<svgx/>".toByteArray(), "Image"))
    }

    private fun read(file: String) = Deck("test", "Test", File(file).readText(), emptyMap())

    private fun slide(settings: String) =
        Deck("test", "Test", "-- $settings\nA", emptyMap()).slides.single()

    @Test
    fun pageCurlUsesTheCorrectSideInBothDirections() {
        val single = slide("[transition=page-curl]")
        val both = slide("[transition=page-curl-both] [transition-easing=ease-in-quad]")
        val disabled = slide("[transition=page-curl-both] [transition-mode=in]")
        for (back in listOf(false, true)) {
            val simple = Transition.sample(single, single, back)
            assertEquals(!back, simple.previous.curl != null)
            assertEquals(back, simple.current.curl != null)
            assertEquals(!back, simple.previousAbove)
            val paired = Transition.sample(both, both, back)
            assertEquals(.25f, paired.previous.curl!!.at(.5f), .001f)
            assertEquals(.75f, paired.current.curl!!.at(.5f), .001f)
            assertTrue(paired.current.angled)
            assertNull(Transition.sample(disabled, both, back).previous.curl)
        }
    }

    @Test
    fun oneSidedTransitionsRespectVisibilityAndLegacyModes() {
        val legacy = File("../native/tests/fixtures/legacy-transition.json").readText()
        for (name in listOf("fade", "slide-left", "legacy-transition")) {
            val out = slide("[transition=$name] [transition-mode=out]")
            val inside = slide("[transition=$name] [transition-mode=in]")
            for (back in listOf(false, true)) {
                val leaving = Transition.sample(out, out, back, legacy, legacy)
                assertTrue(leaving.previousAbove)
                assertTrue(leaving.current.layers.isEmpty())
                assertTrue(leaving.previous.layers.isNotEmpty())
                val entering = Transition.sample(inside, inside, back, legacy, legacy)
                assertFalse(entering.previousAbove)
                assertTrue(entering.previous.layers.isEmpty())
                assertTrue(entering.current.layers.isNotEmpty())
                assertEquals(0, Transition.sample(inside, out, back, legacy, legacy).ms)
            }
        }
    }

    @Test
    fun shadingBackgroundAndTextAreSeparate() {
        val text = slide("[transition=text-slide-left]")
        val layers = Transition.sample(text, text, false).current.layers
        assertEquals(.5f, layers.getValue(Plane.Shading).at(.5f, 7), .001f)
        assertEquals(1f, layers.getValue(Plane.Text).at(.5f, 7), .001f)
        assertEquals(.5f, layers.getValue(Plane.Background).at(.5f, 7), .001f)
        val fade = slide("[transition=fade] [transition-easing=ease-in-quad]")
        val eased = Transition.sample(fade, fade, false)
        assertTrue(eased.previous.layers.isEmpty())
        assertEquals(.25f, eased.current.layers.getValue(Plane.Actor).at(.5f, 7), .001f)
    }

    @Test
    fun scalesMatchDesktop() {
        val image = androidx.compose.ui.unit.IntSize(400, 200)
        val stage = androidx.compose.ui.unit.IntSize(800, 600)
        assertEquals(image, backgroundSize("Unscaled", image, stage))
        assertEquals(stage, backgroundSize("Stretch", image, stage))
        assertEquals(
            androidx.compose.ui.unit.IntSize(1200, 600),
            backgroundSize("Fill", image, stage),
        )
        assertEquals(
            androidx.compose.ui.unit.IntSize(800, 400),
            backgroundSize("Fit", image, stage),
        )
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
        for ((a, b) in d.slides.zipWithNext()) {
            assertTrue(Transition.sample(a, b, false).ms >= 0)
            assertTrue(Transition.sample(b, a, true).ms >= 0)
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
