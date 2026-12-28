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

    external fun mesh(w: Float, h: Float, p: Double, angle: Double): FloatArray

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

class Slide(val json: JSONObject, external: Boolean) {
    val type = json.str("background_type")
    val background = json.str("background")
    val asset = background.takeIf { type in listOf("Image", "Video", "Svg") }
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
) {
    val parsed = Core.parse(source)
    private val deck = parsed.getJSONObject("deck")
    val target = deck.getJSONObject("defaults").getDouble("duration") * 60
    val slides =
        deck
            .getJSONArray("slides")
            .let { a ->
                List(a.length()) {
                    Slide(a.getJSONObject(it), parsed.getJSONArray("external").getBoolean(it))
                }
            }
            .also { require(it.isNotEmpty()) { "Empty presentation" } }
    val refs =
        slides
            .flatMapIndexed { i, s -> listOfNotNull(s.asset, s.legacy).map { it to i } }
            .groupBy({ it.first }, { it.second })
    val missing
        get() = refs.keys - files.keys

    fun timed(times: DoubleArray): String {
        val output = Core.request(JSONArray(times.toList()).toString() + "\n" + source)
        val updated = Deck(id, name, output, files)
        require(updated.slides.map { it.text to it.notes } == slides.map { it.text to it.notes }) {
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
        List(JSONArray(prefs.getString("recent", "[]")).length()) {
            JSONArray(prefs.getString("recent", "[]")).getString(it)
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
        prefs.edit().remove("copy$id").commit()
        old?.deleteRecursively()
    }

    fun saveOffline(deck: Deck) {
        require(deck.missing.isEmpty()) { "Resolve missing files first" }
        val dir = File(context.filesDir, java.util.UUID.randomUUID().toString())
        check(dir.mkdir())
        val old = snapshot(deck.id)
        try {
            File(dir, "source").writeText(deck.source)
            deck.files.forEach { (path, uri) ->
                requireNotNull(resolver.openInputStream(uri)).use { input ->
                    file(dir, path).outputStream().use { output -> check(input.copyTo(output) > 0) }
                }
            }
            check(prefs.edit().putString("copy${deck.id}", dir.name).commit())
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw e
        }
        old?.deleteRecursively()
    }

    fun checkAsset(uri: Uri, slide: Slide, path: String): String? {
        return try {
            when {
                slide.legacy == path -> {
                    val text = requireNotNull(resolver.openInputStream(uri)).bounded(1048576)
                    JSONArray(text)
                }
                slide.type == "Svg" ->
                    requireNotNull(resolver.openInputStream(uri)).use {
                        com.caverock.androidsvg.SVG.getFromInputStream(it)
                    }
                slide.type == "Image" -> {
                    val bounds =
                        android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    resolver.openInputStream(uri).use {
                        android.graphics.BitmapFactory.decodeStream(it, null, bounds)
                    }
                    if (bounds.outWidth <= 0) return "Unsupported or damaged image"
                }
                slide.type == "Video" -> {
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
        val root = tree?.let { DocumentFile.fromTreeUri(context, it) }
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
        for (path in deck.refs.keys) {
            if (!safePath(path)) continue
            val original =
                runCatching {
                        when {
                            copy != null -> Uri.fromFile(file(copy, path))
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
                                    .fold(root) { dir, p -> dir?.findFile(p) }
                                    ?.uri
                        }
                    }
                    .getOrNull()
            val candidates =
                if (copy == null) listOfNotNull(original, replacement(id, path))
                else listOfNotNull(original)
            val slide = deck.slides[deck.refs.getValue(path).first()]
            for (uri in candidates) {
                val issue = checkAsset(uri, slide, path)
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
        val ready = Deck(id, name, source, files, copy != null, problems)
        runCatching { writeThumbnail(context, ready, thumbnail(id)) }
        return ready
    }
}
