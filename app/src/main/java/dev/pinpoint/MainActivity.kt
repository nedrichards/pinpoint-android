package dev.pinpoint

import android.app.Presentation
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.view.*
import androidx.activity.*
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.view.*
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity(), DisplayManager.DisplayListener {
    private val session by viewModels<Session>()
    private val displays
        get() = getSystemService(DisplayManager::class.java)

    private var audience: Presentation? = null
    private val files =
        registerForActivityResult(OpenDocument()) { u ->
            if (u != null) {
                session.library.remember(u)
                session.open(u.toString())
            }
        }
    private val folders =
        registerForActivityResult(OpenDocumentTree()) { u ->
            if (u != null)
                with(session) {
                    library.remember(u)
                    tree = u
                    val d = deck
                    if (mode == Mode.Review && d != null) open(d.id, u, false, true)
                    else
                        work({ library.choices(u) }) { list ->
                            when (list.size) {
                                0 -> message = "Choose the folder containing the .pin file."
                                1 -> open(list.first().second.toString(), u, false)
                                else -> choices = list
                            }
                        }
                }
        }
    private val replace =
        registerForActivityResult(OpenDocument()) { u ->
            if (u != null) {
                session.library.remember(u)
                val s = session
                val d = s.deck ?: return@registerForActivityResult
                val path = s.path
                s.work({
                    s.library.checkAsset(u, d.slides[d.refs.getValue(path).first()], path)
                }) { error ->
                    if (error == null) s.candidate = u else s.message = error
                }
            }
        }
    private var cameraAllowed by mutableStateOf(false)

    override fun onResume() {
        super.onResume()
        cameraAllowed =
            checkSelfPermission(android.Manifest.permission.CAMERA) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    private val camera =
        registerForActivityResult(RequestPermission()) { ok ->
            if (!ok) session.message = "Camera unavailable. The stage colour will be used."
            else cameraAllowed = true
        }
    private val save =
        registerForActivityResult(CreateDocument("text/plain")) { u ->
            val d = session.deck
            if (u != null && d != null)
                session.work({
                    check(
                        u.scheme == "content" &&
                            !u.sameDocument(android.net.Uri.parse(d.id)) &&
                            d.files.values.none { u.sameDocument(it) }
                    ) {
                        "Choose a new file"
                    }
                    val output = d.timed(session.timing.seconds())
                    requireNotNull(contentResolver.openOutputStream(u, "wt")).use {
                        it.write(output.toByteArray())
                    }
                }) {
                    session.message = "Timed copy saved"
                }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (session.deck == null) {
            val id =
                if (savedInstanceState == null)
                    intent.data
                        ?.takeIf { it.scheme == "content" }
                        ?.also(session.library::remember)
                        ?.toString()
                else session.state.get<String>("id")
            if (id != null) session.open(id)
        }
        setContent {
            MaterialTheme(
                colorScheme =
                    when {
                        android.os.Build.VERSION.SDK_INT >= 31 && isSystemInDarkTheme() ->
                            dynamicDarkColorScheme(this)
                        android.os.Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(this)
                        isSystemInDarkTheme() -> darkColorScheme()
                        else -> lightColorScheme()
                    }
            ) {
                Surface(Modifier.fillMaxSize().onPreviewKeyEvent { navigate(it.nativeKeyEvent) }) {
                    App(session)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        displays.registerDisplayListener(this, null)
        updateDisplay()
    }

    override fun onStop() {
        displays.unregisterDisplayListener(this)
        closeDisplay()
        if (session.active && !session.paused && !isChangingConfigurations) session.pause()
        super.onStop()
    }

    private fun closeDisplay() {
        session.external = false
        audience?.dismiss()
        audience = null
    }

    override fun onDisplayAdded(displayId: Int) = updateDisplay()

    override fun onDisplayChanged(displayId: Int) = updateDisplay()

    override fun onDisplayRemoved(displayId: Int) = updateDisplay()

    private fun updateDisplay() {
        val output =
            displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).firstOrNull()
        if (session.mode != Mode.Present || output == null) {
            closeDisplay()
            return
        }
        if (audience?.display?.displayId == output.displayId) return
        closeDisplay()
        val dialog = Presentation(this, output)
        val view = ComposeView(dialog.context)
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
        view.setContent {
            session.deck?.let {
                Stage(it, session.index, Modifier.fillMaxSize(), true, session.paused)
            }
        }
        dialog.setContentView(view)
        dialog.setOnDismissListener {
            view.disposeComposition()
            if (audience === dialog) {
                session.external = false
                audience = null
            }
        }
        try {
            dialog.show()
            audience = dialog
            session.external = true
        } catch (_: WindowManager.InvalidDisplayException) {
            view.disposeComposition()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        navigate(event) || super.onKeyDown(keyCode, event)

    private fun navigate(event: KeyEvent): Boolean {
        if (session.active && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_PAGE_DOWN,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_MEDIA_NEXT -> session.move(1)
                KeyEvent.KEYCODE_PAGE_UP,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> session.move(-1)
                KeyEvent.KEYCODE_ESCAPE -> session.exit()
                else -> return false
            }
            return true
        }
        return false
    }

    @Composable
    private fun App(s: Session) =
        with(s) {
            val d = deck
            val stageOnly = mode == Mode.Present && !external || mode == Mode.Rehearse && full
            LaunchedEffect(mode) { updateDisplay() }
            LaunchedEffect(active, stageOnly) {
                if (active) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                val bars = WindowCompat.getInsetsController(window, window.decorView)
                bars.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (stageOnly) bars.hide(WindowInsetsCompat.Type.systemBars())
                else bars.show(WindowInsetsCompat.Type.systemBars())
            }
            fun back() {
                when {
                    busy -> Unit
                    active && full -> full = false
                    active -> exit()
                    mode != Mode.Preview -> mode = Mode.Preview
                    else -> {
                        deck = null
                        state.remove<String>("id")
                    }
                }
            }
            BackHandler(d != null || busy) { back() }
            if (d != null && active) {
                Live(s, d, stageOnly)
            } else
                BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
                    val wide = maxWidth >= 780.dp
                    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.Center) {
                        if (mode == Mode.Preview && (d == null || wide)) {
                            Column(
                                if (wide && d != null) Modifier.width(392.dp).padding(16.dp)
                                else Modifier.widthIn(max = 600.dp).fillMaxSize().padding(16.dp)
                            ) {
                                Text("Pinpoint", style = MaterialTheme.typography.headlineLarge)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button({ files.launch(arrayOf("*/*")) }) { Text("Open file") }
                                    FilledTonalButton({ folders.launch(null) }) {
                                        Text("Open folder")
                                    }
                                }
                                Text(
                                    "Recent presentations",
                                    Modifier.padding(vertical = 16.dp),
                                    style = MaterialTheme.typography.titleLarge,
                                )
                                LazyColumn(Modifier.weight(1f)) {
                                    if (recents.isEmpty())
                                        item { Text("Open a .pin file or try the introduction.") }
                                    items(recents, key = { it }) { id ->
                                        val missing = library.prefs.getInt("missing$id", 0)
                                        val lastOpened = library.prefs.getLong("date$id", 0)
                                        val date =
                                            android.text.format.DateUtils.getRelativeTimeSpanString(
                                                lastOpened
                                            )
                                        var menu by remember { mutableStateOf(false) }
                                        ListItem(
                                            content = { Text(library.title(id)) },
                                            leadingContent = {
                                                val image by
                                                    produceState<android.graphics.Bitmap?>(
                                                        null,
                                                        id,
                                                        lastOpened,
                                                    ) {
                                                        value =
                                                            withContext(Dispatchers.IO) {
                                                                android.graphics.BitmapFactory
                                                                    .decodeFile(
                                                                        library.thumbnail(id).path
                                                                    )
                                                            }
                                                    }
                                                image?.let {
                                                    Image(
                                                        it.asImageBitmap(),
                                                        null,
                                                        Modifier.width(if (wide) 104.dp else 84.dp)
                                                            .aspectRatio(16f / 9),
                                                    )
                                                }
                                            },
                                            supportingContent = {
                                                Text(
                                                    "$date · " +
                                                        when {
                                                            missing > 0 -> "$missing missing"
                                                            library.snapshot(id) != null ->
                                                                "Available offline"
                                                            else -> "Open preview"
                                                        }
                                                )
                                            },
                                            trailingContent = {
                                                Box {
                                                    ActionIcon(
                                                        R.drawable.more_vert,
                                                        "More options for ${library.title(id)}",
                                                    ) {
                                                        menu = true
                                                    }
                                                    DropdownMenu(menu, { menu = false }) {
                                                        DropdownMenuItem(
                                                            { Text("Remove from recents") },
                                                            {
                                                                menu = false
                                                                library.forget(id)
                                                                recents = library.recent()
                                                                if (id == d?.id) back()
                                                            },
                                                        )
                                                        if (library.snapshot(id) != null)
                                                            DropdownMenuItem(
                                                                { Text("Remove offline copy") },
                                                                {
                                                                    menu = false
                                                                    work({ library.remove(id) }) {
                                                                        if (d?.id == id) back()
                                                                        recents = library.recent()
                                                                        message =
                                                                            "Offline copy removed"
                                                                    }
                                                                },
                                                            )
                                                    }
                                                }
                                            },
                                            modifier = Modifier.clickable { open(id) },
                                        )
                                    }
                                }
                                TextButton({ open(INTRO) }) { Text("Open introduction") }
                            }
                        }
                        if (d != null)
                            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    ActionIcon(R.drawable.arrow_back, "Back") { back() }
                                    Text(
                                        d.name,
                                        style = MaterialTheme.typography.titleLarge,
                                        maxLines = 1,
                                    )
                                }
                                when (mode) {
                                    Mode.Review ->
                                        Review(
                                            s,
                                            d,
                                            { folders.launch(null) },
                                            { replace.launch(arrayOf("*/*")) },
                                        )
                                    Mode.Summary ->
                                        Summary(s, d) {
                                            save.launch(d.name.removeSuffix(".pin") + "-timed.pin")
                                        }
                                    else ->
                                        DeckPreview(
                                            s,
                                            d,
                                            cameraNeeded =
                                                d.slides.any { it.type == "Camera" } &&
                                                    !cameraAllowed,
                                            requestCamera = {
                                                camera.launch(android.Manifest.permission.CAMERA)
                                            },
                                        )
                                }
                            }
                    }
                }
            if (busy) androidx.compose.ui.window.Dialog({}) { CircularProgressIndicator() }
            if (choices.isNotEmpty())
                AlertDialog(
                    onDismissRequest = { choices = emptyList() },
                    title = { Text("Choose a presentation") },
                    text = {
                        LazyColumn {
                            items(choices) { (name, uri) ->
                                TextButton({
                                    choices = emptyList()
                                    open(uri.toString(), tree, false)
                                }) {
                                    Text(name)
                                }
                            }
                        }
                    },
                    confirmButton = { TextButton({ choices = emptyList() }) { Text("Cancel") } },
                )
            message?.let {
                AlertDialog(
                    onDismissRequest = { message = null },
                    text = { Text(it) },
                    confirmButton = { TextButton({ message = null }) { Text("OK") } },
                )
            }
        }
}

private fun clock(seconds: Long) =
    String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60)

@Composable
private fun Review(s: Session, d: Deck, folder: () -> Unit, choose: () -> Unit) =
    with(s) {
        fun reload() {
            open(d.id, offline = false, review = true)
        }
        LazyColumn {
            item {
                Text("Media check", style = MaterialTheme.typography.headlineSmall)
                Button(folder) { Text("Open local folder") }
                TextButton({ reload() }) { Text("Check again") }
                if (d.refs.isEmpty()) Text("No external files")
            }
            items(d.refs.keys.toList()) { p ->
                val used = d.refs.getValue(p)
                val repaired = library.replacement(d.id, p) != null
                HorizontalDivider()
                Text(p, style = MaterialTheme.typography.titleMedium)
                Text(
                    (if (used.size == 1) "Slide " else "Slides ") +
                        used.joinToString { (it + 1).toString() }
                )
                Text(
                    when {
                        !safePath(p) && p in d.missing -> "Outside the presentation folder"
                        p in d.missing -> d.problems[p] ?: "Missing or inaccessible"
                        repaired && library.replacement(d.id, p) == d.files[p] ->
                            "Using replacement"
                        else -> "Available"
                    }
                )
                if (p in d.missing && !d.offline)
                    TextButton({
                        path = p
                        choose()
                    }) {
                        Text("Choose replacement")
                    }
                if (repaired)
                    TextButton({
                        library.repair(d.id, p, null)
                        reload()
                    }) {
                        Text("Remove replacement")
                    }
            }
        }
        candidate?.let { u ->
            val slides = d.refs.getValue(path)
            AlertDialog(
                onDismissRequest = { candidate = null },
                title = { Text("Replace $path?") },
                text = {
                    Column {
                        if (d.slides[slides.first()].asset == path)
                            Stage(
                                d,
                                slides.first(),
                                Modifier.fillMaxWidth()
                                    .heightIn(max = 240.dp)
                                    .aspectRatio(audienceRatio()),
                                preview = true,
                                live = true,
                                override = u,
                            )
                        else Text("Use selected transition file")
                        Text(
                            "For slides " +
                                slides.joinToString { (it + 1).toString() } +
                                ". Only on this device. The original stays unchanged."
                        )
                    }
                },
                confirmButton = {
                    TextButton({
                        library.repair(d.id, path, u)
                        candidate = null
                        reload()
                    }) {
                        Text("Use replacement")
                    }
                },
                dismissButton = { TextButton({ candidate = null }) { Text("Cancel") } },
            )
        }
    }

@Composable
private fun Summary(s: Session, d: Deck, save: () -> Unit) {
    val times = s.timing.seconds()
    Text(
        "Rehearsal · " + clock(times.sum().toLong()),
        style = MaterialTheme.typography.headlineMedium,
    )
    Text(
        "Save beside the original to keep relative links. Local replacements won’t travel with the copy."
    )
    Button(save) { Text("Save timed copy") }
    LazyColumn {
        items(times.size) { i ->
            ListItem(
                content = { Text("Slide ${i+1}") },
                trailingContent = { Text(clock(times[i].toLong())) },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActionIcon(
    @androidx.annotation.DrawableRes icon: Int,
    label: String,
    enabled: Boolean = true,
    action: () -> Unit,
) {
    TooltipBox(
        positionProvider =
            TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        IconButton(onClick = action, enabled = enabled) {
            Icon(painterResource(icon), contentDescription = label)
        }
    }
}

@Composable
private fun Navigation(s: Session) =
    with(s) {
        val last = index == deck!!.slides.lastIndex
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ActionIcon(R.drawable.previous_slide, "Previous slide", index > 0) { move(-1) }
            ActionIcon(
                if (paused) R.drawable.resume else R.drawable.pause,
                if (paused) "Resume" else "Pause",
            ) {
                pause()
            }
            if (mode == Mode.Rehearse && last) Button({ exit() }) { Text("Finish") }
            else ActionIcon(R.drawable.next_slide, "Next slide", !last) { move(1) }
        }
    }

@Composable
private fun Live(s: Session, d: Deck, only: Boolean) =
    with(s) {
        val ratio = audienceRatio()
        val gesture =
            Modifier.pointerInput(only) {
                    detectTapGestures { position ->
                        val fraction = position.x / size.width
                        when {
                            fraction < 1f / 3 -> move(-1)
                            fraction > 2f / 3 -> move(1)
                            only -> controls = !controls
                        }
                    }
                }
                .pointerInput(Unit) {
                    var distance = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { distance = 0f },
                        onDragEnd = {
                            if (kotlin.math.abs(distance) > 56.dp.toPx())
                                move(if (distance < 0) 1 else -1)
                        },
                    ) { _, x ->
                        distance += x
                    }
                }
        if (only) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                Stage(
                    d,
                    index,
                    Modifier.fillMaxSize()
                        .then(gesture)
                        .semantics(mergeDescendants = true) {
                            customActions = buildList {
                                if (index > 0)
                                    add(
                                        CustomAccessibilityAction("Previous slide") {
                                            move(-1)
                                            true
                                        }
                                    )
                                if (index < d.slides.lastIndex || mode == Mode.Rehearse)
                                    add(
                                        CustomAccessibilityAction(
                                            if (index == d.slides.lastIndex) "Finish rehearsal"
                                            else "Next slide"
                                        ) {
                                            move(1)
                                            true
                                        }
                                    )
                            }
                            onClick("Toggle controls") {
                                controls = !controls
                                true
                            }
                        },
                    true,
                    paused,
                )
                if (controls || paused)
                    Surface(Modifier.align(Alignment.BottomCenter).safeDrawingPadding()) {
                        Column {
                            Navigation(s)
                            Row {
                                if (mode == Mode.Rehearse)
                                    TextButton({ full = false }) { Text("Speaker notes") }
                                TextButton({ exit() }) { Text("End") }
                            }
                        }
                    }
            }
        } else
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(8.dp)) {
                var seconds by remember { mutableLongStateOf(0L) }
                LaunchedEffect(timing) {
                    while (true) {
                        seconds = timing.elapsed() / 1000
                        delay(250)
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TextButton({ exit() }) { Text("End") }
                    Text(
                        clock(seconds) + " / " + clock(d.target.toLong()),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (!external) ActionIcon(R.drawable.fullscreen, "Full screen") { full = true }
                }
                BoxWithConstraints(Modifier.weight(1f)) {
                    val wide = maxWidth > 600.dp || maxHeight < 320.dp
                    @Composable
                    fun Notes(mod: Modifier) {
                        Column(mod.verticalScroll(rememberScrollState())) {
                            Text(
                                "Slide ${index+1} of ${d.slides.size}",
                                style = MaterialTheme.typography.labelLarge,
                            )
                            Text(
                                d.slides[index].notes.ifBlank { "No speaker notes" },
                                style = MaterialTheme.typography.titleLarge,
                            )
                        }
                    }
                    key(index) {
                        if (wide)
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Column(Modifier.weight(1.3f)) {
                                    Stage(
                                        d,
                                        index,
                                        Modifier.weight(2f, fill = false)
                                            .align(Alignment.CenterHorizontally)
                                            .aspectRatio(ratio)
                                            .then(gesture),
                                        !external,
                                        paused,
                                        preview = true,
                                    )
                                    if (
                                        index < d.slides.lastIndex &&
                                            this@BoxWithConstraints.maxHeight > 340.dp
                                    ) {
                                        Text("Up next")
                                        Stage(
                                            d,
                                            index + 1,
                                            Modifier.weight(1f, fill = false).aspectRatio(ratio),
                                        )
                                    }
                                }
                                Notes(Modifier.weight(1f))
                            }
                        else
                            Column {
                                Stage(
                                    d,
                                    index,
                                    Modifier.weight(1f)
                                        .align(Alignment.CenterHorizontally)
                                        .aspectRatio(ratio)
                                        .then(gesture),
                                    !external,
                                    paused,
                                    preview = true,
                                )
                                Notes(Modifier.weight(1f).padding(12.dp))
                            }
                    }
                }
                Navigation(s)
            }
    }

@Composable
private fun audienceRatio(): Float {
    val size = LocalWindowInfo.current.containerSize
    return size.width.coerceAtLeast(1).toFloat() / size.height.coerceAtLeast(1)
}

@Composable
private fun DeckPreview(s: Session, d: Deck, cameraNeeded: Boolean, requestCamera: () -> Unit) =
    with(s) {
        val ratio = audienceRatio()
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val compact = maxHeight < 400.dp
            val stageHeight = maxHeight * (if (compact) .58f else .71f)
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                // Reserve the primary actions before measuring the slide and its details.
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Stage(d, 0, Modifier.heightIn(max = stageHeight).aspectRatio(ratio))
                    Text(
                        "${d.slides.size} slides · ${clock(d.target.toLong())}",
                        Modifier.padding(top = 10.dp),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (d.offline)
                        Text("Available offline", style = MaterialTheme.typography.bodyMedium)
                    if (d.missing.isNotEmpty())
                        Text(
                            if (d.missing.size == 1) "1 file needs attention"
                            else "${d.missing.size} files need attention",
                            color = MaterialTheme.colorScheme.error,
                        )
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        if (d.refs.isNotEmpty())
                            TextButton({ mode = Mode.Review }) {
                                Text(if (d.missing.isEmpty()) "Review media" else "Review files")
                            }
                        if (d.offline)
                            TextButton({ open(d.id, offline = false) }) { Text("Open original") }
                        else
                            TextButton(
                                { work({ library.saveOffline(d) }) { open(d.id) } },
                                enabled = d.missing.isEmpty(),
                            ) {
                                Text(
                                    if (library.snapshot(d.id) != null) "Refresh offline copy"
                                    else "Make available offline"
                                )
                            }
                        if (cameraNeeded) TextButton(requestCamera) { Text("Allow camera access") }
                    }
                    if (d.slides.any { it.json.str("command").isNotBlank() })
                        Text(
                            "Desktop commands are disabled.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                }
                Row(
                    Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button({ start(Mode.Rehearse) }, Modifier.weight(1f)) { Text("Rehearse") }
                    FilledTonalButton({ start(Mode.Present) }, Modifier.weight(1f)) {
                        Text("Present")
                    }
                }
            }
        }
    }
