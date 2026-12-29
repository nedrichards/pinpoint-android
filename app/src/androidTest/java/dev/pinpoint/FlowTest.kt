package dev.pinpoint

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun click(text: String) = ui.onNodeWithText(text).performClick()

    private fun preview() {
        click("Open introduction")
        ui.waitUntil(30000) { ui.onAllNodesWithText("Rehearse").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun previewKeepsBothActionsVisible() {
        preview()
        ui.onNodeWithText("Rehearse").assertIsDisplayed()
        ui.onNodeWithText("Present").assertIsDisplayed()
        val stage =
            ui.onNodeWithContentDescription("Welcome to pinpoint", substring = true)
                .fetchSemanticsNode()
                .boundsInRoot
        val root =
            ui.onNode(isRoot() and hasAnyDescendant(hasText("Rehearse")))
                .fetchSemanticsNode()
                .boundsInRoot
        Assert.assertEquals(root.width / root.height, stage.width / stage.height, .03f)
        ui.onNodeWithContentDescription("Back").assertIsDisplayed().performClick()
        ui.onNodeWithText("Rehearse").assertDoesNotExist()
        ui.onNodeWithText("Open introduction").assertIsDisplayed()
        ui.onNodeWithContentDescription("More options for Introduction").performClick()
        ui.onNodeWithText("Remove from recents").assertIsDisplayed()
    }

    @Test
    fun multilineMarkupAndLiteralSource() {
        val slides = Library(ui.activity.application).open(INTRO, local = false).slides
        val styled = slideText(slides[19].text, true) as android.text.Spanned
        Assert.assertEquals("use pango markup for style", styled.toString())
        val underline =
            styled.getSpans(0, styled.length, android.text.style.UnderlineSpan::class.java).single()
        Assert.assertEquals(
            "ar",
            styled
                .subSequence(styled.getSpanStart(underline), styled.getSpanEnd(underline))
                .toString(),
        )
        Assert.assertEquals(slides[20].text, slideText(slides[20].text, false))
        Assert.assertEquals("A  B\n& C", slideText("A  B\n&amp; C", true).toString())
    }

    @Test
    fun animationAndFontMetrics() {
        val context = ui.activity.application
        val file = java.io.File.createTempFile("background", ".bin", context.cacheDir)
        try {
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
                .context
                .assets
                .open("pinpoint-animated.gif")
                .use { input -> file.outputStream().use { input.copyTo(it) } }
            val uri = android.net.Uri.fromFile(file)
            val slide = Deck("test", "test", "-- [unknown.bin]\nTitle", emptyMap()).slides.single()
            var kind = ""
            Assert.assertNull(Library(context).checkAsset(uri, slide, "unknown.bin", { kind = it }))
            Assert.assertEquals("Gif", kind)
            val poster = decodeBackground(context, kind, uri, 640)
            val animation = requireNotNull(animatedGif(context, uri))
            Assert.assertEquals(poster.intrinsic.width, animation.intrinsicWidth)
            ui.runOnIdle {
                animation.start()
                Assert.assertTrue(animation.isRunning)
                animation.stop()
                Assert.assertFalse(animation.isRunning)
            }
        } finally {
            file.delete()
        }
        val source = "<span size='12288' weight='600' rise='3072'>text</span>"
        val body = slideText(source, true) as android.text.Spanned
        val paint = android.text.TextPaint()
        body.getSpans(0, 4, FontSpan::class.java).forEach { it.updateMeasureState(paint) }
        Assert.assertEquals(16f, paint.textSize, .001f)
        Assert.assertEquals(600, paint.typeface.weight)
        Assert.assertEquals(-4, paint.baselineShift)
        Assert.assertEquals("<b>oops", slideText("<b>oops", true))
    }

    @Test
    fun rehearsal() {
        preview()
        ui.onNodeWithText("Rehearse").assertIsDisplayed().performClick()
        ui.onNodeWithContentDescription("Next slide").performClick()
        ui.onNodeWithContentDescription("Next slide").performClick()
        ui.onNodeWithText("Slide 3 of 33").assertExists()
        ui.onNodeWithContentDescription("Pause").performClick()
        ui.onNodeWithContentDescription("Resume").performClick()
        ui.onNodeWithContentDescription("Full screen").performClick()
        ui.onNodeWithContentDescription("Welcome to pinpoint", substring = true)
            .assertDoesNotExist()
        ui.onNodeWithContentDescription("It has a simple text source", substring = true)
            .performTouchInput { click() }
        click("Speaker notes")
        click("End")
        ui.onNodeWithText("Save timed copy").assertExists()
    }

    @Test
    fun keyboardNavigationWithHiddenControls() {
        preview()
        click("Present")
        ui.onNodeWithContentDescription("Welcome to pinpoint", substring = true).assertIsDisplayed()
        val input = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val session = ui.runOnIdle { ViewModelProvider(ui.activity)[Session::class.java] }
        ui.waitUntil(5000) { ui.activity.hasWindowFocus() }
        Assert.assertEquals(Mode.Present, session.mode)
        input.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_PAGE_DOWN)
        ui.waitUntil(3000) { session.index == 1 }
        input.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
        ui.waitUntil(3000) { session.index == 2 }
        input.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_LEFT)
        ui.waitUntil(3000) { session.index == 1 }
        ui.onNodeWithContentDescription("A tool for making", substring = true).assertExists()
        input.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_PAGE_UP)
        ui.waitUntil(3000) { session.index == 0 }
        ui.onNodeWithContentDescription("Welcome to pinpoint", substring = true).assertExists()
    }

    @Test
    fun swipe() {
        preview()
        ui.onNodeWithText("Present").assertIsDisplayed().performClick()
        val first = ui.onNodeWithContentDescription("Welcome to pinpoint", substring = true)
        first.performTouchInput { click() }
        first.assertExists()
        ui.onNodeWithContentDescription("Next slide").performClick()
        ui.onNodeWithContentDescription("A tool for making", substring = true).performTouchInput {
            swipeLeft()
        }
        ui.onNodeWithContentDescription("It has a simple text source", substring = true)
            .assertExists()
    }

    @Test
    fun sideTapsAndRapidAdvance() {
        preview()
        ui.onNodeWithText("Present").assertIsDisplayed().performClick()
        fun slide(text: String) = ui.onNodeWithContentDescription(text, substring = true)
        val first = slide("Welcome to pinpoint")
        val second = slide("A tool for making")
        val third = slide("It has a simple text source")
        first.performTouchInput { click(Offset(width * .15f, centerY)) }
        first.assertExists()
        first.performTouchInput { click(Offset(width * .85f, centerY)) }
        second.assertExists()
        ui.onNodeWithContentDescription("Next slide").assertDoesNotExist()
        second.performTouchInput { click(Offset(width * .15f, centerY)) }
        first.assertExists()
        ui.mainClock.autoAdvance = false
        try {
            first.performTouchInput { click(Offset(width * .85f, centerY)) }
            ui.mainClock.advanceTimeBy(180)
            second.assertExists()
            second.performTouchInput { click(Offset(width * .85f, centerY)) }
            ui.mainClock.advanceTimeBy(80)
            first.assertDoesNotExist()
            second.assertDoesNotExist()
            third.assertExists()
            ui.mainClock.advanceTimeBy(1200)
            third.assertExists()
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }

    @Test
    fun fadeMovesForwardWithoutFlashingTheDestinationOrDimming() {
        val session =
            ui.runOnIdle {
                ViewModelProvider(ui.activity)[Session::class.java].apply {
                    deck = Deck("fade", "Fade", "-- [red]\nStart\n-- [blue]\nEnd", emptyMap())
                    start(Mode.Present)
                }
            }
        ui.waitForIdle()
        ui.mainClock.autoAdvance = false
        try {
            ui.runOnIdle { session.move(1) }
            val samples =
                listOf(48L, 192L, 192L, 192L, 320L).map { elapsed ->
                    ui.mainClock.advanceTimeBy(elapsed)
                    val image = ui.onRoot().captureToImage()
                    image.toPixelMap()[image.width / 4, image.height / 4]
                }
            Assert.assertTrue(samples.toString(), samples.first().red > .85f)
            Assert.assertTrue(samples.toString(), samples.last().blue > .95f)
            Assert.assertTrue(
                samples.toString(),
                samples.zipWithNext().all { (a, b) -> a.blue <= b.blue },
            )
            Assert.assertTrue(samples.toString(), samples.all { it.red + it.blue >= .95f })
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }

    @Test
    fun offline() {
        val lib = Library(ui.activity.application)
        val original = lib.open(INTRO, local = false)
        Assert.assertTrue(original.missing.toString(), original.missing.isEmpty())
        lib.saveOffline(original)
        val cached = Library(ui.activity.application).open(INTRO)
        Assert.assertTrue(cached.offline)
        Assert.assertEquals(original.files.keys, cached.files.keys)
        lib.remove(INTRO)
        Assert.assertEquals(original.source, lib.open(INTRO).source)
    }

    @Test
    fun repairIsLocalAndReversible() {
        val app = ui.activity.application
        val lib = Library(app)
        val intro = lib.open(INTRO, local = false)
        val replacement = intro.files.getValue("bowls.jpg")
        val source = java.io.File.createTempFile("repair", ".pin", app.cacheDir)
        val id = android.net.Uri.fromFile(source).toString()
        try {
            source.writeText("-- [gone.jpg]\nOne\n-- [gone.jpg]\nTwo\n")
            val original = source.readText()
            Assert.assertEquals(setOf("gone.jpg"), lib.open(id).missing)
            lib.repair(id, "gone.jpg", replacement)
            val repaired = Library(app).open(id)
            Assert.assertEquals(listOf(0, 1), repaired.refs["gone.jpg"])
            Assert.assertEquals(replacement, repaired.files["gone.jpg"])
            Assert.assertNull(lib.replacement(INTRO, "gone.jpg"))
            lib.saveOffline(repaired)
            val previous = lib.snapshot(id)
            val corrupt =
                repaired.resolved(
                    mapOf("gone.jpg" to android.net.Uri.fromFile(source)),
                    false,
                    emptyMap(),
                )
            Assert.assertTrue(runCatching { lib.saveOffline(corrupt) }.isFailure)
            Assert.assertEquals(previous, lib.snapshot(id))
            lib.repair(id, "gone.jpg", null)
            Assert.assertTrue(lib.open(id).missing.isEmpty())
            lib.remove(id)
            Assert.assertEquals(setOf("gone.jpg"), lib.open(id).missing)
            Assert.assertEquals(original, source.readText())
        } finally {
            lib.remove(id)
            lib.repair(id, "gone.jpg", null)
            lib.forget(id)
            source.delete()
        }
    }

    @Test
    fun treeAliasCannotOverwriteSource() {
        val source = android.net.Uri.parse("content://docs/tree/home/document/home%2Ftalk.pin")
        Assert.assertTrue(
            source.sameDocument(android.net.Uri.parse("content://docs/document/home%2Ftalk.pin"))
        )
        Assert.assertFalse(
            source.sameDocument(android.net.Uri.parse("content://docs/document/home%2Fcopy.pin"))
        )
    }

    @Test
    fun pausedRehearsalSurvivesRecreation() {
        preview()
        click("Rehearse")
        ui.onNodeWithContentDescription("Pause").performClick()
        ui.onNodeWithContentDescription("Next slide").performClick()
        ui.activityRule.scenario.recreate()
        ui.onNodeWithContentDescription("Resume").assertIsDisplayed()
        ui.onNodeWithText("Slide 2 of 33").assertExists()
    }

    @Test
    fun outerFoldHidesTheInnerWinding() {
        fun bitmap() =
            android.graphics.Bitmap.createBitmap(640, 360, android.graphics.Bitmap.Config.ARGB_8888)
        val sheet = bitmap()
        sheet.eraseColor(android.graphics.Color.BLUE)
        val paint = android.graphics.Paint().apply { color = android.graphics.Color.RED }
        android.graphics.Canvas(sheet).drawRect(300f, 0f, 380f, 360f, paint)
        val frame = bitmap()
        val page = CurlPage()
        page.bind(sheet)
        page.draw(android.graphics.Canvas(frame), .7, false)
        // At 70% the red strip near source x=330 covers blue from x=520.
        for (x in 245..255) {
            val pixel = frame.getPixel(x, 180)
            Assert.assertTrue("Fold at $x", android.graphics.Color.red(pixel) > 200)
            Assert.assertEquals(0, android.graphics.Color.blue(pixel))
            Assert.assertEquals(255, android.graphics.Color.alpha(pixel))
        }
    }

    @Test
    fun angledCurlKeepsTheTrailingEdgeInsideTheRoll() {
        val sheet =
            android.graphics.Bitmap.createBitmap(640, 400, android.graphics.Bitmap.Config.ARGB_8888)
        sheet.eraseColor(android.graphics.Color.RED)
        val paint = android.graphics.Paint().apply { color = android.graphics.Color.BLUE }
        android.graphics.Canvas(sheet).drawRect(590f, 0f, 640f, 400f, paint)
        val frame =
            android.graphics.Bitmap.createBitmap(640, 400, android.graphics.Bitmap.Config.ARGB_8888)
        val page = CurlPage()
        page.bind(sheet)
        page.draw(android.graphics.Canvas(frame), .6, true)
        for (y in 100..300) {
            val middle = (312 - (y - 160) * .268).toInt()
            for (x in middle - 12..middle + 12) {
                val pixel = frame.getPixel(x, y)
                Assert.assertTrue("Hidden edge at $x,$y", android.graphics.Color.red(pixel) > 160)
                Assert.assertEquals(0, android.graphics.Color.blue(pixel))
            }
        }
    }

    @Test
    fun fadeReusesTheVisiblePhotoEvenIfTheProviderDisappears() {
        val photo = java.io.File.createTempFile("shared", ".png", ui.activity.cacheDir)
        try {
            val bitmap =
                android.graphics.Bitmap.createBitmap(
                    16,
                    16,
                    android.graphics.Bitmap.Config.ARGB_8888,
                )
            bitmap.eraseColor(android.graphics.Color.GREEN)
            photo.outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            val presentation =
                Deck(
                    "shared",
                    "Shared",
                    "[photo.png] [fill]\n--\nOne\n--\nTwo",
                    mapOf("photo.png" to android.net.Uri.fromFile(photo)),
                )
            val session =
                ui.runOnIdle {
                    ViewModelProvider(ui.activity)[Session::class.java].apply {
                        deck = presentation
                        start(Mode.Present)
                    }
                }
            fun green(): Float {
                val frame = ui.onRoot().captureToImage()
                return frame.toPixelMap()[frame.width / 4, frame.height / 4].green
            }
            ui.waitUntil(10000) { green() > .98f }
            Assert.assertTrue(photo.delete())
            ui.mainClock.autoAdvance = false
            ui.runOnIdle { session.move(1) }
            for (elapsed in listOf(112L, 320L, 448L)) {
                ui.mainClock.advanceTimeBy(elapsed)
                Assert.assertTrue("Shared background dimmed", green() > .98f)
            }
        } finally {
            ui.mainClock.autoAdvance = true
            photo.delete()
        }
    }

    private fun runTransition(
        source: String,
        sample: (androidx.compose.ui.graphics.Color) -> Unit,
    ) {
        val session =
            ui.runOnIdle {
                ViewModelProvider(ui.activity)[Session::class.java].apply {
                    deck = Deck("layers", "Layers", source, emptyMap())
                    start(Mode.Present)
                }
            }
        ui.waitForIdle()
        ui.mainClock.autoAdvance = false
        try {
            ui.runOnIdle { session.move(1) }
            // The planner runs off the main thread. Step virtual frames until
            // the first departure from solid red, then sample the midpoint.
            fun corner(): androidx.compose.ui.graphics.Color {
                val image = ui.onRoot().captureToImage()
                return image.toPixelMap()[image.width / 4, image.height / 4]
            }
            ui.waitUntil(15000) {
                ui.mainClock.advanceTimeBy(48)
                corner().red < .98f
            }
            ui.mainClock.advanceTimeBy(320)
            sample(corner())
            ui.mainClock.advanceTimeBy(1000)
            Assert.assertTrue(corner().blue > .98f)
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }

    @Test
    fun outgoingOnlyPageStaysOnTop() {
        runTransition("[transition=fade] [transition-mode=out]\n-- [red]\nOne\n-- [blue]\nTwo") {
            Assert.assertTrue(it.toString(), it.red in 0.25f..0.75f && it.blue in 0.25f..0.75f)
            Assert.assertTrue(it.red + it.blue > .98f)
        }
    }

    @Test
    fun solidBackgroundAnimatesAboveTheStageColour() {
        runTransition(
            "[stage-color=green] [transition-layer=background]\n-- [red]\nOne\n-- [blue]\nTwo"
        ) {
            Assert.assertTrue(
                it.toString(),
                (it.red < 0.02f) && (it.green > 0.1f) && it.blue in 0.25f..0.75f,
            )
        }
    }

    @Test
    fun rehearsingKeepsTheCurrentStageAliveAcrossAdvances() {
        val session =
            ui.runOnIdle {
                ViewModelProvider(ui.activity)[Session::class.java].apply {
                    deck =
                        Deck(
                            "rehearse",
                            "Rehearse",
                            "-- [red]\nFirst\n-- [blue]\nSecond",
                            emptyMap(),
                        )
                    start(Mode.Rehearse)
                }
            }
        ui.waitForIdle()
        ui.mainClock.autoAdvance = false
        try {
            ui.runOnIdle { session.move(1) }
            ui.mainClock.advanceTimeBy(416)
            val image = ui.onNodeWithContentDescription("Second").captureToImage()
            val sample = image.toPixelMap()[image.width / 4, image.height / 4]
            Assert.assertTrue(
                sample.toString(),
                sample.red in 0.25f..0.75f && sample.blue in 0.25f..0.75f,
            )
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }

    @Test
    fun videoAndSvgKeepTheirIntrinsicSizesForLayout() {
        val app = ui.activity.application
        val source = Library(app).open(INTRO, local = false)
        val video = decodeBackground(app, "Video", source.files.getValue("bunny.webm"), 256)
        Assert.assertTrue(video.pixels.width <= 256)
        Assert.assertTrue(video.intrinsic.width > video.pixels.width)
        val svg = java.io.File.createTempFile("small", ".svg", app.cacheDir)
        try {
            svg.writeText(
                """<svg xmlns="http://www.w3.org/2000/svg" width="80" height="40"><rect width="80" height="40" fill="red"/></svg>"""
            )
            val decoded = decodeBackground(app, "Svg", android.net.Uri.fromFile(svg), 512)
            Assert.assertEquals(androidx.compose.ui.unit.IntSize(80, 40), decoded.intrinsic)
            Assert.assertEquals(512, decoded.pixels.width)
        } finally {
            svg.delete()
        }
    }

    @Test
    fun curledSlideCapturesItsBackground() {
        val session =
            ui.runOnIdle {
                ViewModelProvider(ui.activity)[Session::class.java].apply {
                    deck =
                        Deck(
                            "curl",
                            "Curl",
                            "-- [red] [transition=page-curl]\nOne\n-- [blue]\nTwo",
                            emptyMap(),
                        )
                    start(Mode.Present)
                }
            }
        ui.waitForIdle()
        ui.mainClock.autoAdvance = false
        try {
            ui.runOnIdle { session.move(1) }
            ui.waitUntil(15000) {
                ui.mainClock.advanceTimeBy(112)
                val image = ui.onRoot().captureToImage()
                val pixels = image.toPixelMap()
                val y = image.height / 4
                val revealed = pixels[image.width * 9 / 10, y].blue > .9f
                if (revealed)
                    Assert.assertTrue(
                        "Page lost its background",
                        pixels[image.width / 10, y].red > .9f,
                    )
                revealed
            }
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }

    @Test
    fun videoViewIsReleasedWhenLeavingForACurl() {
        val intro = Library(ui.activity.application).open(INTRO, local = false)
        val session =
            ui.runOnIdle {
                ViewModelProvider(ui.activity)[Session::class.java].apply {
                    deck =
                        Deck(
                            "movie",
                            "Movie",
                            "-- [bunny.webm] [fill] [transition=page-curl]\nMovie\n-- [blue]\nAfter",
                            intro.files,
                        )
                    start(Mode.Present)
                }
            }
        fun texture(view: android.view.View): android.view.TextureView? {
            if (view is android.view.TextureView) return view
            if (view is android.view.ViewGroup)
                for (i in 0 until view.childCount) {
                    texture(view.getChildAt(i))?.let {
                        return it
                    }
                }
            return null
        }
        ui.waitUntil(20000) {
            ui.runOnUiThread { texture(ui.activity.window.decorView)?.isAvailable == true }
        }
        ui.runOnIdle { session.move(1) }
        ui.waitUntil(20000) { ui.runOnUiThread { texture(ui.activity.window.decorView) == null } }
        ui.onNodeWithContentDescription("After").assertIsDisplayed()
    }
}
