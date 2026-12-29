package dev.pinpoint

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

object Core {
    init {
        System.loadLibrary("pinbridge")
    }

    external fun request(input: String): String

    external fun mesh(w: Float, h: Float, p: Double, angle: Double, order: ShortArray): FloatArray

    fun parse(text: String) =
        JSONObject(request("parse\n$text")).also { require(it.getInt("schema") == 1) }
}

fun String.key() =
    MessageDigest.getInstance("SHA-256").digest(toByteArray()).joinToString("") {
        "%02x".format(it)
    }

fun safePath(path: String) =
    path.isNotBlank() &&
        !path.startsWith("/") &&
        !path.contains(':') &&
        !path.contains('\\') &&
        path.split('/').none { it == ".." || it.isEmpty() || '\u0000' in it }

fun JSONObject.str(field: String) = if (isNull(field)) "" else getString(field)

internal fun mediaKind(bytes: ByteArray, fallback: String): String {
    val data = bytes.toString(Charsets.ISO_8859_1)
    val xml = bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF").trimStart()
    val root = if (xml.startsWith("<?xml")) xml.substringAfter("?>", "").trimStart() else xml
    return when {
        data.startsWith("GIF8") -> "Gif"
        data.startsWith("OggS") ||
            data.startsWith("\u001aE\u00df\u00a3") ||
            data.startsWith("ftyp", 4) -> "Video"
        Regex("^<svg(?:\\s|/?>)").containsMatchIn(root) -> "Svg"
        else -> fallback
    }
}

class Slide(val json: JSONObject, external: Boolean, detected: String? = null) {
    val type = detected ?: json.str("background_type")
    val background = json.str("background")
    val asset = background.takeIf { type in listOf("Image", "Video", "Svg", "Gif") }
    val legacy = if (external) json.str("transition").removeSuffix(".json") + ".json" else null
    val notes = json.str("speaker_notes")
    val text = json.str("text")
}

class Deck(
    val id: String,
    val name: String,
    val source: String,
    val files: Map<String, Uri>,
    val offline: Boolean = false,
    val problems: Map<String, String> = emptyMap(),
    private val parsed: JSONObject = Core.parse(source),
    kinds: Map<String, String> = emptyMap(),
    val transitions: Map<String, String> = emptyMap(),
) {
    private val deck = parsed.getJSONObject("deck")
    val target = deck.getJSONObject("defaults").getDouble("duration") * 60
    val slides =
        deck
            .getJSONArray("slides")
            .let { a ->
                List(a.length()) {
                    val json = a.getJSONObject(it)
                    Slide(
                        json,
                        parsed.getJSONArray("external").getBoolean(it),
                        kinds[json.str("background")],
                    )
                }
            }
            .also { require(it.isNotEmpty()) { "Empty presentation" } }
    val refs =
        slides
            .flatMapIndexed { i, s -> listOfNotNull(s.asset, s.legacy).map { it to i } }
            .groupBy({ it.first }, { it.second })
    val missing
        get() = refs.keys - files.keys

    fun resolved(
        files: Map<String, Uri>,
        offline: Boolean,
        problems: Map<String, String>,
        kinds: Map<String, String> = emptyMap(),
        transitions: Map<String, String> = emptyMap(),
    ) = Deck(id, name, source, files, offline, problems, parsed, kinds, transitions)

    fun timed(times: DoubleArray): String {
        require(times.size == slides.size && times.all { it.isFinite() && it >= 0 })
        val output = Core.request(JSONArray(times.toList()).toString() + "\n" + source)
        val updated = Deck(id, name, output, files)
        require(
            updated.target == target &&
                updated.slides.size == slides.size &&
                slides.indices.all { i ->
                    val before = slides[i].json
                    val after = updated.slides[i].json
                    kotlin.math.abs(after.getDouble("duration") - times[i]) <= 0.000501 &&
                        before.keys().asSequence().all { key ->
                            key == "duration" ||
                                before.opt(key)?.toString() == after.opt(key)?.toString()
                        }
                }
        ) {
            "Timing changed slide content"
        }
        return output
    }
}

fun InputStream.bounded(limit: Int): String = use { stream ->
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = stream.read(buffer)
        if (n < 0) break
        require(out.size() + n <= limit) { "File too large" }
        out.write(buffer, 0, n)
    }
    out.toByteArray().decodeToString(throwOnInvalidSequence = true)
}

const val INTRO = "intro"

class Library(private val context: Context) {
    val prefs = context.getSharedPreferences("library", Context.MODE_PRIVATE)
    private val resolver = context.contentResolver

    fun recent() =
        JSONArray(prefs.getString("recent", "[]")).let { array ->
            List(array.length()) { array.getString(it) }
        }

    fun title(id: String) = prefs.getString("title$id", null) ?: "Introduction"

    fun thumbnail(id: String) = File(context.cacheDir, "thumb-" + id.key())

    fun forget(id: String) {
        thumbnail(id).delete()
        prefs.edit().putString("recent", JSONArray(recent() - id).toString()).apply()
    }

    fun folder(id: String) = prefs.getString("folder$id", null)?.let(Uri::parse)

    fun remember(uri: Uri) {
        require(uri.scheme == "content")
        runCatching {
            resolver.takePersistableUriPermission(
                uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
    }

    fun choices(tree: Uri) =
        DocumentFile.fromTreeUri(context, tree)
            ?.listFiles()
            ?.filter { it.name?.endsWith(".pin", true) == true }
            ?.map { it.name!! to it.uri }
            .orEmpty()

    fun repair(id: String, path: String, uri: Uri?) {
        prefs.edit().putString("repair$id\n$path", uri?.toString()).apply()
    }

    fun replacement(id: String, path: String) =
        prefs.getString("repair$id\n$path", null)?.let(Uri::parse)

    fun snapshot(id: String) = prefs.getString("copy$id", null)?.let { File(context.filesDir, it) }

    private fun file(root: File, path: String) = File(root, path.key())

    fun remove(id: String) {
        val old = snapshot(id)
        switchSnapshot(id, old, null)
        old?.deleteRecursively()
    }

    private fun switchSnapshot(id: String, old: File?, next: File?) {
        if (!prefs.edit().putString("copy$id", next?.name).commit()) {
            // commit updates the in-memory value even on a failed disk write.
            prefs.edit().putString("copy$id", old?.name).apply()
            error("Could not save offline library")
        }
    }

    fun saveOffline(deck: Deck) {
        require(deck.missing.isEmpty()) { "Resolve missing files first" }
        val dir = File(context.filesDir, java.util.UUID.randomUUID().toString())
        check(dir.mkdir())
        val old = snapshot(deck.id)
        try {
            File(dir, "source").writeText(deck.source)
            deck.refs.forEach { (path, uses) ->
                val uri = deck.files.getValue(path)
                requireNotNull(resolver.openInputStream(uri)).use { input ->
                    file(dir, path).outputStream().use { output -> check(input.copyTo(output) > 0) }
                }
                val issue =
                    checkAsset(Uri.fromFile(file(dir, path)), deck.slides[uses.first()], path)
                check(issue == null) { "$path · $issue" }
            }
            switchSnapshot(deck.id, old, dir)
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw e
        }
        old?.deleteRecursively()
    }

    fun checkAsset(
        uri: Uri,
        slide: Slide,
        path: String,
        onKind: (String) -> Unit = {},
        onTransition: (String) -> Unit = {},
    ): String? {
        return try {
            val kind =
                if (slide.legacy == path) null
                else {
                    val prefix = ByteArray(4096)
                    val length =
                        requireNotNull(resolver.openInputStream(uri)).use { input ->
                            var used = 0
                            while (used < prefix.size) {
                                val n = input.read(prefix, used, prefix.size - used)
                                if (n <= 0) break
                                used += n
                            }
                            used
                        }
                    mediaKind(prefix.copyOf(length), slide.json.str("background_type"))
                }
            when {
                slide.legacy == path -> {
                    val text = requireNotNull(resolver.openInputStream(uri)).bounded(1048576)
                    Core.request("legacy\n$text")
                    onTransition(text)
                }
                kind == "Svg" ->
                    requireNotNull(resolver.openInputStream(uri)).use {
                        com.caverock.androidsvg.SVG.getFromInputStream(it)
                    }
                kind == "Image" || kind == "Gif" -> {
                    val bounds =
                        android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    resolver.openInputStream(uri).use {
                        android.graphics.BitmapFactory.decodeStream(it, null, bounds)
                    }
                    if (bounds.outWidth <= 0) return "Unsupported or damaged image"
                }
                kind == "Video" -> {
                    val metadata = android.media.MediaMetadataRetriever()
                    try {
                        metadata.setDataSource(context, uri)
                        if (
                            metadata.extractMetadata(
                                android.media.MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO
                            ) != "yes"
                        )
                            return "No playable video"
                    } finally {
                        metadata.release()
                    }
                }
            }
            if (kind != null) onKind(kind)
            null
        } catch (_: SecurityException) {
            "Access denied"
        } catch (_: java.io.IOException) {
            "Unavailable · check access and try again"
        } catch (_: Exception) {
            "Unsupported or damaged file"
        }
    }

    fun open(id: String, tree: Uri? = folder(id), local: Boolean = snapshot(id) != null): Deck {
        val copy = if (local) snapshot(id) else null
        val directories = mutableMapOf<Uri, Map<String?, List<DocumentFile>>>()
        val root = tree?.takeIf { copy == null }?.let { DocumentFile.fromTreeUri(context, it) }
        val name =
            when {
                id == INTRO -> "Introduction"
                copy != null -> title(id)
                else ->
                    DocumentFile.fromSingleUri(context, Uri.parse(id))?.name ?: "Presentation.pin"
            }
        val source =
            when {
                copy != null -> File(copy, "source").readText()
                id == INTRO ->
                    context.assets.open("introduction/introduction.pin").bounded(16777216)
                else -> requireNotNull(resolver.openInputStream(Uri.parse(id))).bounded(16777216)
            }
        val deck = Deck(id, name, source, emptyMap())
        val files = mutableMapOf<String, Uri>()
        val problems = mutableMapOf<String, String>()
        val kinds = mutableMapOf<String, String>()
        val transitions = mutableMapOf<String, String>()
        var remaining = 4 * 1024 * 1024
        for (path in deck.refs.keys) {
            if (!safePath(path) && copy == null && replacement(id, path) == null) continue
            val original =
                runCatching {
                        when {
                            copy != null -> Uri.fromFile(file(copy, path))
                            !safePath(path) -> null
                            id == INTRO -> {
                                val asset = file(context.cacheDir, path)
                                if (!asset.exists())
                                    context.assets.open("introduction/$path").use { input ->
                                        asset.outputStream().use { input.copyTo(it) }
                                    }
                                Uri.fromFile(asset)
                            }
                            else ->
                                path
                                    .split('/')
                                    .filter { it != "." }
                                    .fold(root) { dir, p ->
                                        dir?.let {
                                            directories
                                                .getOrPut(it.uri) {
                                                    it.listFiles().groupBy { child -> child.name }
                                                }[p]
                                                ?.singleOrNull()
                                        }
                                    }
                                    ?.uri
                        }
                    }
                    .getOrNull()
            val candidates =
                if (copy == null) listOfNotNull(original, replacement(id, path))
                else listOfNotNull(original)
            val slide = deck.slides[deck.refs.getValue(path).first()]
            for (uri in candidates) {
                val issue =
                    checkAsset(uri, slide, path, { kinds[path] = it }) { text ->
                        if (text.length <= remaining) {
                            transitions[path] = text
                            remaining -= text.length
                        }
                    }
                if (issue == null) {
                    files[path] = uri
                    problems.remove(path)
                    break
                }
                problems[path] = issue
            }
        }
        prefs
            .edit()
            .putString("title$id", name)
            .putString("folder$id", tree?.toString())
            .putString("recent", JSONArray((listOf(id) + recent()).distinct()).toString())
            .putLong("date$id", System.currentTimeMillis())
            .putInt("missing$id", (deck.refs.keys - files.keys).size)
            .apply()
        val ready = deck.resolved(files, copy != null, problems, kinds, transitions)
        runCatching { writeThumbnail(context, ready, thumbnail(id)) }
        return ready
    }
}

internal fun Uri.sameDocument(other: Uri): Boolean {
    if (this == other) return true
    if (authority != other.authority) return false
    return runCatching {
            android.provider.DocumentsContract.getDocumentId(this) ==
                android.provider.DocumentsContract.getDocumentId(other)
        }
        .getOrDefault(false)
}
