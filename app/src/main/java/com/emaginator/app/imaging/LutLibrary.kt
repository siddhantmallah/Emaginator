package com.emaginator.app.imaging

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** One LUT the user can pick: a built-in look or an imported `.cube` file. */
data class LutEntry(val id: String, val name: String, val input: LutInput, val builtIn: Boolean)

/**
 * Built-in looks plus the user's imported `.cube` files.
 *
 * Imported files live in `filesDir/luts/<key>.cube` with a `<key>.json` sidecar holding the display name and
 * input space; their ids are `user:<key>`. Built-in ids are `builtin:<key>`. Loaded cubes are kept in a
 * small in-memory LRU.
 */
object LutLibrary {
    private const val BUILTIN = "builtin:"
    private const val USER = "user:"
    private const val MAX_FILE_BYTES = 80L * 1024 * 1024
    /** Limits for .zip packs: how many LUTs, and how much unpacked data in total. */
    private const val MAX_ZIP_ENTRIES = 300
    private const val MAX_ZIP_BYTES = 400L * 1024 * 1024
    private const val CACHE_ENTRIES = 4
    /** About 32 MB of floats; a single 129³ cube is ~25 MB. */
    private const val CACHE_FLOATS = 8_000_000

    private val mutex = Mutex()
    private val cache = object : LinkedHashMap<String, CubeLut>(8, 0.75f, true) {}

    fun builtIns(): List<LutEntry> = CinemaLooks.all.map { LutEntry(BUILTIN + it.key, it.name, LutInput.Rec709, builtIn = true) }

    suspend fun list(context: Context): List<LutEntry> = withContext(Dispatchers.IO) {
        val user = dir(context).listFiles { f -> f.name.endsWith(".json") }.orEmpty().mapNotNull { f ->
            val key = f.name.removeSuffix(".json")
            if (!File(f.parentFile, "$key.cube").isFile) return@mapNotNull null
            readMeta(f)?.let { LutEntry(USER + key, it.first, it.second, builtIn = false) }
        }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        builtIns() + user
    }

    suspend fun load(context: Context, id: String): CubeLut? {
        cached(id)?.let { return it }
        val cube = withContext(Dispatchers.Default) {
            when {
                id.startsWith(BUILTIN) -> CinemaLooks.build(id.removePrefix(BUILTIN))
                id.startsWith(USER) -> {
                    val key = userKey(id) ?: return@withContext null
                    val file = File(dir(context), "$key.cube")
                    if (!file.isFile) return@withContext null
                    val name = readMeta(File(dir(context), "$key.json"))?.first ?: key
                    runCatching { CubeLut.parse(file.readText(), name) }.getOrNull()
                }
                else -> null
            }
        } ?: return null
        remember(id, cube)
        return cube
    }

    suspend fun applied(context: Context, id: String, amount: Float = 1f): AppliedLut? {
        val cube = load(context, id) ?: return null
        val entry = entry(context, id) ?: return null
        return AppliedLut(id, entry.name, entry.input, amount, cube)
    }

    /**
     * Copies a `.cube` file into the library.
     * @throws IllegalArgumentException with a user-readable message when the file isn't a usable 3D LUT.
     */
    suspend fun import(context: Context, uri: Uri, name: String? = null, input: LutInput? = null): LutEntry = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val fileName = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "LUT.cube"
        val bytes = try {
            resolver.openInputStream(uri)?.use { s ->
                val buf = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = s.read(chunk)
                    if (n < 0) break
                    total += n
                    if (total > MAX_FILE_BYTES) throw IllegalArgumentException("This file is too large for a LUT")
                    buf.write(chunk, 0, n)
                }
                buf.toByteArray()
            } ?: throw IllegalArgumentException("Couldn't open the file")
        } catch (e: IllegalArgumentException) { throw e } catch (e: Exception) {
            throw IllegalArgumentException("Couldn't read the file")
        }
        importBytes(context, bytes, fileName, name, input)
    }

    /**
     * Imports what the user picked: a single .cube, or a .zip pack (as LUT sites and camera makers
     * distribute them), in which case every .cube inside is imported. Returns what was added.
     */
    suspend fun importAny(context: Context, uri: Uri): List<LutEntry> = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val fileName = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "LUT"
        val head = ByteArray(4)
        val n = runCatching { resolver.openInputStream(uri)?.use { it.read(head) } }.getOrNull() ?: -1
        val isZip = n == 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() && head[2] == 3.toByte() && head[3] == 4.toByte()
        if (!isZip) return@withContext listOf(import(context, uri))
        val out = ArrayList<LutEntry>()
        var skipped = 0
        var total = 0L
        resolver.openInputStream(uri)?.use { raw ->
            java.util.zip.ZipInputStream(raw.buffered()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    val path = e.name.replace('\\', '/')
                    val leaf = path.substringAfterLast('/')
                    // Only real .cube files; skip macOS metadata and folders. Caps keep a hostile or
                    // broken archive from filling memory or storage.
                    if (e.isDirectory || path.startsWith("__MACOSX/") || leaf.startsWith("._") || !leaf.lowercase().endsWith(".cube")) continue
                    if (out.size >= MAX_ZIP_ENTRIES) { skipped++; continue }
                    val buf = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(64 * 1024)
                    var size = 0L
                    var tooBig = false
                    while (true) {
                        val r = zip.read(chunk)
                        if (r < 0) break
                        size += r; total += r
                        if (size > MAX_FILE_BYTES || total > MAX_ZIP_BYTES) { tooBig = true; break }
                        buf.write(chunk, 0, r)
                    }
                    if (tooBig) { skipped++; if (total > MAX_ZIP_BYTES) break else continue }
                    runCatching { importBytes(context, buf.toByteArray(), leaf, null, null) }
                        .onSuccess { out += it }
                        .onFailure { skipped++ }
                }
            }
        } ?: throw IllegalArgumentException("Couldn't open the file")
        if (out.isEmpty()) throw IllegalArgumentException(
            if (skipped > 0) "None of the LUTs in this zip could be read" else "This zip has no .cube LUTs in it"
        )
        out
    }

    private suspend fun importBytes(context: Context, bytes: ByteArray, fileName: String, name: String?, input: LutInput?): LutEntry {
        val text = String(bytes, Charsets.UTF_8)
        val base = baseName(fileName)
        val cube = withContext(Dispatchers.Default) { CubeLut.parse(text, base) }
        val finalName = name?.trim()?.takeIf { it.isNotEmpty() } ?: cube.title.ifBlank { base }
        val finalInput = input ?: guessInput(fileName, cube.title)
        val key = UUID.randomUUID().toString().replace("-", "")
        mutex.withLock {
            val d = dir(context)
            File(d, "$key.cube").writeBytes(bytes)
            writeMeta(File(d, "$key.json"), finalName, finalInput, fileName)
        }
        val id = USER + key
        remember(id, if (cube.title == finalName) cube else CubeLut(finalName, cube.size, cube.data, cube.domainMin, cube.domainMax))
        return LutEntry(id, finalName, finalInput, builtIn = false)
    }

    /** Changes an imported LUT's input space. Built-ins are fixed; calls on them are ignored. */
    suspend fun setInput(context: Context, id: String, input: LutInput) = updateMeta(context, id) { n, _ -> n to input }

    /** Renames an imported LUT. Built-ins are fixed; calls on them are ignored. */
    suspend fun rename(context: Context, id: String, name: String) {
        val n = name.trim()
        if (n.isEmpty()) return
        updateMeta(context, id) { _, i -> n to i }
    }

    /** Removes an imported LUT. Built-ins can't be deleted; calls on them are ignored. */
    suspend fun delete(context: Context, id: String) {
        val key = userKey(id) ?: return
        synchronized(cache) { cache.remove(id) }
        withContext(Dispatchers.IO) {
            mutex.withLock {
                File(dir(context), "$key.cube").delete()
                File(dir(context), "$key.json").delete()
            }
        }
    }

    /** Writes [cube] as `.cube` text to a Storage Access Framework [out] Uri. */
    suspend fun export(context: Context, cube: CubeLut, out: Uri) {
        val text = withContext(Dispatchers.Default) { cube.toCubeText() }
        withContext(Dispatchers.IO) {
            val stream = context.contentResolver.openOutputStream(out, "wt") ?: throw IllegalArgumentException("Couldn't write the file")
            stream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        }
    }

    /** Best guess at a LUT's input space from its file name and TITLE. */
    fun guessInput(fileName: String, title: String?): LutInput {
        val raw = (fileName + " " + (title ?: "")).lowercase()
        val flat = raw.filter { it in 'a'..'z' || it in '0'..'9' }
        val tokens = raw.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet()
        return when {
            "logc4" in flat || "awg4" in flat || "alexa35" in flat -> LutInput.LogC4
            "slog3" in flat || "sgamut3" in flat -> LutInput.SLog3
            "log3g10" in flat || "redwidegamut" in flat || "ipp2" in flat || "rwg" in tokens ||
                // The brand is written in capitals ("RED_FilmBias"); "Red Sunset" is just a colour.
                Regex("(^|[^A-Za-z])RED([^A-Za-z]|$)").containsMatchIn(fileName + " " + (title ?: "")) ||
                ("red" in tokens && ("log" in flat || "gamut" in flat)) -> LutInput.Log3G10
            "logc" in flat || "awg" in tokens || "awg3" in flat || "arriwidegamut" in flat || "alexa" in flat -> LutInput.LogC3
            else -> LutInput.Rec709
        }
    }

    // ---- internals ----

    private suspend fun entry(context: Context, id: String): LutEntry? {
        if (id.startsWith(BUILTIN)) return builtIns().firstOrNull { it.id == id }
        val key = userKey(id) ?: return null
        val meta = withContext(Dispatchers.IO) { readMeta(File(dir(context), "$key.json")) } ?: return null
        return LutEntry(id, meta.first, meta.second, builtIn = false)
    }

    private suspend fun updateMeta(context: Context, id: String, f: (String, LutInput) -> Pair<String, LutInput>) {
        val key = userKey(id) ?: return
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val file = File(dir(context), "$key.json")
                val json = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return@withLock
                val (name, input) = f(json.optString("name", key), parseInput(json.optString("input")))
                json.put("name", name).put("input", input.name)
                file.writeText(json.toString())
            }
        }
    }

    private fun dir(context: Context) = File(context.filesDir, "luts").apply { mkdirs() }

    /** The file key of a `user:` id, or null if it isn't one (or isn't a safe file name). */
    private fun userKey(id: String): String? =
        id.takeIf { it.startsWith(USER) }?.removePrefix(USER)?.takeIf { k -> k.isNotEmpty() && k.all { it.isLetterOrDigit() || it == '_' || it == '-' } }

    private fun readMeta(file: File): Pair<String, LutInput>? = runCatching {
        val j = JSONObject(file.readText())
        j.optString("name", file.nameWithoutExtension) to parseInput(j.optString("input"))
    }.getOrNull()

    private fun writeMeta(file: File, name: String, input: LutInput, fileName: String) {
        file.writeText(JSONObject().put("name", name).put("input", input.name).put("file", fileName).toString())
    }

    private fun parseInput(s: String?): LutInput = LutInput.entries.firstOrNull { it.name == s } ?: LutInput.Rec709

    internal fun baseName(fileName: String): String =
        fileName.substringAfterLast('/').let { if (it.contains('.')) it.substringBeforeLast('.') else it }.ifBlank { "LUT" }

    private fun cached(id: String): CubeLut? = synchronized(cache) { cache[id] }

    private fun remember(id: String, cube: CubeLut) = synchronized(cache) {
        cache[id] = cube
        var total = cache.values.sumOf { it.data.size.toLong() }
        val it = cache.entries.iterator()
        while (it.hasNext() && cache.size > 1 && (cache.size > CACHE_ENTRIES || total > CACHE_FLOATS)) {
            val e = it.next()
            if (e.key == id) continue
            total -= e.value.data.size
            it.remove()
        }
    }
}
