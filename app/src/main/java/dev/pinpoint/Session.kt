package dev.pinpoint

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.lifecycle.*
import kotlinx.coroutines.*

enum class Mode {
    Preview,
    Review,
    Rehearse,
    Present,
    Summary,
}

class Timing(size: Int, private val now: () -> Long) {
    private val ticks = LongArray(size)
    private var start = now()
    var index = 0
        private set

    var paused = false
        private set

    fun record(next: Int = index, pause: Boolean = paused) {
        val time = now()
        if (!paused) ticks[index] += time - start
        start = time
        index = next
        paused = pause
    }

    fun elapsed() = ticks.sum() + (if (paused) 0L else now() - start)

    fun seconds() = DoubleArray(ticks.size) { ticks[it] / 1000.0 }
}

class Session(app: Application, val state: SavedStateHandle) : AndroidViewModel(app) {
    val library = Library(app)
    var deck by mutableStateOf<Deck?>(null)
    var mode by mutableStateOf(Mode.Preview)
    var index by mutableIntStateOf(0)
    var paused by mutableStateOf(false)
    var timing = Timing(1, SystemClock::elapsedRealtime)
    var busy by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    var recents by mutableStateOf(library.recent())
    var choices by mutableStateOf(listOf<Pair<String, Uri>>())
    var tree: Uri? = null
    var path by mutableStateOf("")
    var candidate by mutableStateOf<Pair<Uri, String?>?>(null)
    var controls by mutableStateOf(false)
    var full by mutableStateOf(false)
    var external by mutableStateOf(false)
    val active
        get() = mode == Mode.Rehearse || mode == Mode.Present

    fun <T> work(block: () -> T, done: (T) -> Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { block() }
                busy = false
                done(result)
            } catch (e: CancellationException) {
                busy = false
                throw e
            } catch (e: Exception) {
                busy = false
                message = e.message ?: "Could not access presentation"
            }
        }
    }

    fun open(
        id: String,
        folder: Uri? = library.folder(id),
        offline: Boolean = library.snapshot(id) != null,
        review: Boolean = false,
    ) {
        work({ library.open(id, folder, offline) }) {
            deck = it
            state["id"] = id
            recents = library.recent()
            mode = if (review) Mode.Review else Mode.Preview
            index = 0
            candidate = null
        }
    }

    fun start(which: Mode) {
        timing = Timing(deck!!.slides.size, SystemClock::elapsedRealtime)
        mode = which
        index = 0
        paused = false
        controls = false
        full = false
    }

    fun pause() {
        paused = !paused
        timing.record(pause = paused)
    }

    fun exit() {
        if (mode == Mode.Rehearse) {
            timing.record(pause = true)
            mode = Mode.Summary
        } else mode = Mode.Preview
        full = false
        controls = false
    }

    fun move(delta: Int) {
        val count = deck?.slides?.size ?: return
        val next = index + delta
        if (next in 0 until count) {
            timing.record(next)
            index = next
            controls = false
        } else if (next == count && mode == Mode.Rehearse) exit()
    }
}
