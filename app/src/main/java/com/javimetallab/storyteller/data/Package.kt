package com.javimetallab.storyteller.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * A book in one file, to send by message: the ".storyteller" package. A flat ZIP with manifest.json (format and
 * version, title, chapters, listening place), the EPUB, each chapter's audio and its subtitles. The desktop app
 * writes and reads the same thing (st_share.py); the format is in its docs/share-format.md, and each side's tests
 * open a sample written by the other. No Android in here: the unit tests cover it on the JVM.
 */
object Package {
    const val FORMAT = "storyteller"
    const val VERSION = 1
    const val EXTENSION = ".storyteller"
    const val MIME = "application/octet-stream"

    /** What messaging apps usually take: WhatsApp and Telegram up to 2 GB, email about 25 MB. */
    const val MESSENGER_LIMIT = 2_000_000_000L
    const val MAIL_LIMIT = 25_000_000L

    private const val MAX_ENTRIES = 20_000
    private const val MAX_MANIFEST = 4L * 1024 * 1024
    private const val MAX_JSON = 64L * 1024 * 1024
    var maxTotal = 8L * 1024 * 1024 * 1024                // 8 GB unpacked; a test lowers it

    private val AUDIO_EXT = listOf("mp3", "m4a", "mp4", "aac", "ogg", "oga", "opus", "flac", "wav", "wma", "webm")
    private val NAME = Regex("(?:source\\.epub|cap\\d{2,4}\\.(?:json|" + AUDIO_EXT.joinToString("|") + "))")
    private val BASE = Regex("cap\\d{2,4}")

    /** Why a package can't be written or opened. [code]: not_zip, not_package, newer, bad_manifest, bad_name,
     *  missing, too_big, nothing. */
    class Error(val code: String, val detail: String = "") : IOException(if (detail.isEmpty()) code else "$code: $detail")

    class Cancelled : IOException("cancelled")

    data class Contents(val epub: Long?, val pkg: Long?)

    private class Item(val entry: JSONObject, val audio: File, val frames: Long, val cues: JSONObject)

    fun sizeWarning(size: Long?): String? = when {
        size == null -> null
        size > MESSENGER_LIMIT -> "messenger"
        size > MAIL_LIMIT -> "mail"
        else -> null
    }

    /** A file name for the title: without what Windows or Android won't take in a name. */
    fun safeFileName(title: String, ext: String): String {
        val name = title.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1f]+"), " ").replace(Regex("\\s+"), " ")
            .trim(' ', '.').take(120).trim(' ', '.')
        return name.ifEmpty { "book" } + ext
    }

    private fun json(f: File): JSONObject? = try {
        JSONObject(f.readText(Charsets.UTF_8))
    } catch (_: Exception) {
        null
    }

    private fun state(book: File) = json(File(book, "gen_state.json")) ?: JSONObject()

    /** What is narrated in the book, in order: each chapter with its audio and, if it is half done, where to cut it. */
    private fun items(book: File): List<Item> {
        val st = state(book)
        val imported = st.optString("kind") == "import"
        val index = try {
            Library.readIndex(book)
        } catch (_: IOException) {
            null
        } ?: return emptyList()
        val out = ArrayList<Item>()
        for (i in 0 until index.length()) {
            val e = index.optJSONObject(i) ?: continue
            val base = e.optString("base")
            if (!BASE.matches(base) || !e.has("id")) continue
            val cues = json(File(book, "$base.json")) ?: continue
            val ch = Parse.chapter(e, imported)
            val audio = File(book, ch.file)
            if (!audio.isFile || audio.extension.lowercase() !in AUDIO_EXT) continue
            if (!ch.done && !imported) {
                if (ch.n <= 0) continue
                val arr = cues.optJSONArray("cues")
                if (arr != null && arr.length() > ch.n) {        // with no audio behind them, they don't go
                    val cut = JSONArray()
                    for (k in 0 until ch.n) cut.put(arr.get(k))
                    cues.put("cues", cut)
                }
                val frames = if (audio.extension.equals("wav", true) && ch.frames > 0 && ch.sr > 0) ch.frames else 0L
                out += Item(e, audio, frames, cues)
            } else {
                out += Item(e, audio, 0, cues)
            }
        }
        return out.sortedBy { it.entry.optInt("id") }
    }

    /** What can be shared: the EPUB's size, and the package's (null if nothing is narrated). */
    fun contents(book: File): Contents {
        val epub = File(book, "source.epub").takeIf { it.isFile }?.length()
        val list = items(book)
        if (list.isEmpty()) return Contents(epub, null)
        val size = list.sumOf { audioSize(it) + File(book, it.entry.optString("base") + ".json").length() }
        return Contents(epub, size + (epub ?: 0) + 4096)
    }

    private fun audioSize(it: Item) = if (it.frames > 0) wavCut(it.audio, it.frames).third + 44 else it.audio.length()

    /** (where the data starts, channels, bytes per sample, rate, bytes of data on disk) of a PCM WAV. */
    private class WavLayout(val start: Long, val channels: Int, val bytes: Int, val rate: Int, val data: Long) {
        val frames get() = data / (channels * bytes)
    }

    private fun wavLayout(f: File): WavLayout {
        RandomAccessFile(f, "r").use { raf ->
            val head = ByteArray(minOf(65536L, raf.length()).toInt())
            raf.readFully(head)
            val b = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
            if (head.size >= 12 && String(head, 0, 4, Charsets.US_ASCII) == "RIFF" && String(head, 8, 4, Charsets.US_ASCII) == "WAVE") {
                var pos = 12
                var ch = 0
                var bps = 0
                var sr = 0
                // Not trusting the sizes in the header: while a chapter is narrated they aren't up to date.
                while (pos + 8 <= head.size) {
                    val id = String(head, pos, 4, Charsets.US_ASCII)
                    val size = b.getInt(pos + 4).toLong() and 0xffffffffL
                    if (id == "fmt " && pos + 24 <= head.size) {
                        ch = b.getShort(pos + 10).toInt()
                        sr = b.getInt(pos + 12)
                        bps = b.getShort(pos + 22) / 8
                    } else if (id == "data") {
                        if (ch <= 0 || bps <= 0 || sr <= 0) break
                        val start = pos + 8L
                        val data = (raf.length() - start).let { it - it % (ch * bps) }
                        return WavLayout(start, ch, bps, sr, data)
                    }
                    pos += 8 + size.toInt() + (size and 1).toInt()
                }
            }
        }
        throw Error("bad_manifest", "${f.name}: not a WAV")
    }

    /** (new header, where the data starts, bytes of data) to keep [frames] samples of a WAV. */
    private fun wavCut(f: File, frames: Long): Triple<ByteArray, Long, Long> {
        val w = wavLayout(f)
        val data = minOf(frames, w.frames) * w.channels * w.bytes
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt((36 + data).toInt()).put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(w.channels.toShort())
        h.putInt(w.rate).putInt(w.rate * w.channels * w.bytes).putShort((w.channels * w.bytes).toShort())
        h.putShort((w.bytes * 8).toShort())
        h.put("data".toByteArray()).putInt(data.toInt())
        return Triple(h.array(), w.start, data)
    }

    private fun copy(input: InputStream, out: OutputStream, limit: Long?, step: (Int) -> Unit) {
        val buf = ByteArray(256 * 1024)
        var left = limit
        while (left == null || left > 0) {
            val want = if (left == null) buf.size else minOf(buf.size.toLong(), left).toInt()
            val n = input.read(buf, 0, want)
            if (n < 0) break
            out.write(buf, 0, n)
            step(n)
            if (left != null) left -= n
        }
    }

    private fun now(): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())

    /**
     * Writes the package of [book] to [out], through a temporary file: cancelled or failed, [out] isn't left half
     * written. [placeBase]/[placeMs] is where it is being listened to. Returns the manifest written.
     */
    fun write(
        book: File, title: String, placeBase: String?, placeMs: Long, app: String, out: File,
        progress: (Long, Long) -> Unit = { _, _ -> }, cancelled: () -> Boolean = { false },
    ): JSONObject {
        val list = items(book)
        if (list.isEmpty()) throw Error("nothing")
        val st = state(book)
        val imported = st.optString("kind") == "import"
        val epub = File(book, "source.epub").takeIf { it.isFile }
        val chapters = JSONArray()
        for (it in list) {
            val e = it.entry
            val base = e.optString("base")
            val c = JSONObject().put("id", e.optInt("id")).put("base", base)
                .put("title", e.optString("title").ifEmpty { it.cues.optString("title") })
                .put("n", e.optInt("n")).put("duration", e.optDouble("duration", it.cues.optDouble("duration", 0.0)))
                .put("done", e.optBoolean("done", true))
                .put("audio", base + "." + it.audio.extension.lowercase()).put("cues", "$base.json")
            if (it.frames > 0) c.put("sr", e.optInt("sr")).put("frames", it.frames)
            chapters.put(c)
        }
        val m = JSONObject()
            .put("format", FORMAT).put("version", VERSION).put("app", app).put("created", now())
            .put("title", title).put("kind", if (imported) "import" else "narrate")
            .put("complete", st.optBoolean("complete", true))
            .put("total", st.optInt("total", list.size).takeIf { it > 0 } ?: list.size)
            .put("epub", if (epub != null) "source.epub" else JSONObject.NULL)
            .put("chapters", chapters)
        if (st.has("sentences")) m.put("sentences", st.optInt("sentences"))
        if (imported) m.put("covered", st.optDouble("covered", 0.0)).put("dur", st.optDouble("dur", 0.0))
        val lang = st.optString("language")
        if (lang.isNotEmpty() && lang != "auto") m.put("language", lang)
        val place = placeBase?.takeIf { b -> list.any { it.entry.optString("base") == b } }
        m.put("position", if (place != null) JSONObject().put("base", place).put("pos", placeMs.coerceAtLeast(0)) else JSONObject.NULL)

        val total = list.sumOf { audioSize(it) } + (epub?.length() ?: 0)
        var done = 0L
        val step = { n: Int ->
            if (cancelled()) throw Cancelled()
            done += n
            progress(done, total)
        }
        val tmp = File(out.path + ".part")
        try {
            ZipOutputStream(tmp.outputStream().buffered(1 shl 16)).use { z ->
                fun text(name: String, body: String) {
                    z.setLevel(Deflater.DEFAULT_COMPRESSION)
                    z.putNextEntry(ZipEntry(name))
                    z.write(body.toByteArray(Charsets.UTF_8))
                    z.closeEntry()
                }
                text("manifest.json", m.toString(1))
                // Audio and EPUB are compressed already: stored as they are, without spending the battery.
                if (epub != null) {
                    z.setLevel(Deflater.NO_COMPRESSION)
                    z.putNextEntry(ZipEntry("source.epub"))
                    epub.inputStream().use { copy(it, z, null, step) }
                    z.closeEntry()
                }
                for ((k, it) in list.withIndex()) {
                    val c = chapters.getJSONObject(k)
                    z.setLevel(Deflater.NO_COMPRESSION)
                    z.putNextEntry(ZipEntry(c.getString("audio")))
                    if (it.frames > 0) {
                        val (head, start, size) = wavCut(it.audio, it.frames)
                        z.write(head)
                        step(head.size)
                        it.audio.inputStream().use { input ->
                            var skip = start
                            while (skip > 0) skip -= input.skip(skip).coerceAtLeast(1)
                            copy(input, z, size, step)
                        }
                    } else {
                        it.audio.inputStream().use { copy(it, z, null, step) }
                    }
                    z.closeEntry()
                    text(c.getString("cues"), it.cues.toString())
                    if (cancelled()) throw Cancelled()
                }
            }
            out.delete()
            if (!tmp.renameTo(out)) throw IOException("rename ${out.name}")
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
        return m
    }

    /** Copies the book's EPUB to [out], also through a temporary file. */
    fun writeEpub(book: File, out: File, progress: (Long, Long) -> Unit = { _, _ -> }, cancelled: () -> Boolean = { false }) {
        val src = File(book, "source.epub").takeIf { it.isFile } ?: throw Error("nothing")
        val tmp = File(out.path + ".part")
        var done = 0L
        try {
            src.inputStream().use { i ->
                tmp.outputStream().use { o ->
                    copy(i, o, null) { n ->
                        if (cancelled()) throw Cancelled()
                        done += n
                        progress(done, src.length())
                    }
                }
            }
            out.delete()
            if (!tmp.renameTo(out)) throw IOException("rename ${out.name}")
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
    }

    /** "package", "epub" or null, by what is inside (not the name: messaging apps change it). */
    fun sniff(f: File): String? = try {
        ZipFile(f).use { z ->
            val manifest = z.getEntry("manifest.json")
            when {
                manifest != null -> {
                    if (manifest.size > MAX_MANIFEST) {
                        null
                    } else {
                        val m = runCatching { JSONObject(z.getInputStream(manifest).readBytes().toString(Charsets.UTF_8)) }.getOrNull()
                        if (m?.optString("format") == FORMAT) "package" else null
                    }
                }
                z.getEntry("mimetype")?.let { e ->
                    String(z.getInputStream(e).use { s -> ByteArray(64).let { b -> b.copyOf(maxOf(0, s.read(b))) } }, Charsets.US_ASCII)
                        .trim() == "application/epub+zip"
                } == true -> "epub"
                z.entries().asSequence().any { it.name.endsWith(".opf") } -> "epub"
                else -> null
            }
        }
    } catch (_: Exception) {
        null
    }

    /** Opens and checks a package. Returns its manifest; throws [Error] if it isn't valid. */
    fun read(f: File): JSONObject = open(f).first

    private fun open(f: File): Pair<JSONObject, Map<String, ZipEntry>> {
        val z = try {
            ZipFile(f)
        } catch (e: Exception) {
            throw Error("not_zip", e.message.orEmpty())
        }
        z.use {
            val byName = HashMap<String, ZipEntry>()
            var count = 0
            for (e in z.entries().asSequence()) {
                if (++count > MAX_ENTRIES) throw Error("too_big", "$count entries")
                val n = e.name
                // Flat: no folders, no absolute paths, no "..", only the format's names.
                if (e.isDirectory || '/' in n || '\\' in n || ".." in n || ':' in n || n.startsWith(".")) throw Error("bad_name", n)
                if (n != "manifest.json" && !NAME.matches(n)) throw Error("bad_name", n)
                if (byName.put(n, e) != null) throw Error("bad_name", n)
            }
            val me = byName["manifest.json"] ?: throw Error("not_package")
            if (me.size > MAX_MANIFEST) throw Error("too_big", "manifest.json")
            val m = try {
                JSONObject(readCapped(z, me, MAX_MANIFEST).toString(Charsets.UTF_8))
            } catch (e: Error) {
                throw e
            } catch (e: Exception) {
                throw Error("bad_manifest", e.message.orEmpty())
            }
            if (m.optString("format") != FORMAT) throw Error("not_package")
            val version = when (val v = m.opt("version")) {
                is Number -> v.toInt()
                else -> throw Error("bad_manifest", "version")
            }
            if (version > VERSION) throw Error("newer", version.toString())
            if (version < 1) throw Error("bad_manifest", "version")
            if (byName.values.sumOf { it.size.coerceAtLeast(0) } > maxTotal) throw Error("too_big")
            if (m.optString("title").isBlank()) throw Error("bad_manifest", "title")
            val kind = m.optString("kind", "narrate")
            if (kind != "narrate" && kind != "import") throw Error("bad_manifest", "kind")
            val chapters = m.optJSONArray("chapters") ?: throw Error("bad_manifest", "chapters")
            val ids = HashSet<Int>()
            val bases = HashSet<String>()
            for (i in 0 until chapters.length()) {
                val c = chapters.optJSONObject(i) ?: throw Error("bad_manifest", "chapter")
                val base = c.opt("base") as? String
                if (base == null || !BASE.matches(base) || !bases.add(base)) throw Error("bad_manifest", "base $base")
                val id = (c.opt("id") as? Number)?.toInt() ?: throw Error("bad_manifest", "$base: id")
                if (id !in 1..9999 || !ids.add(id)) throw Error("bad_manifest", "$base: id")
                for (key in listOf("audio", "cues")) {
                    val name = c.opt(key) as? String
                    if (name == null || !NAME.matches(name) || !name.startsWith("$base.")) throw Error("bad_name", "$base: $name")
                    if (name !in byName) throw Error("missing", name)
                }
                if (!c.getString("cues").endsWith(".json") || c.getString("audio").endsWith(".json")) throw Error("bad_name", base)
                if (byName.getValue(c.getString("cues")).size > MAX_JSON) throw Error("too_big", c.getString("cues"))
            }
            if (!m.isNull("epub") && m.has("epub")) {
                if (m.optString("epub") != "source.epub" || "source.epub" !in byName) throw Error("missing", "source.epub")
            }
            if (kind == "import" && chapters.length() != 1) throw Error("bad_manifest", "import")
            return m to byName
        }
    }

    /** An entry's bytes, without trusting the size it declares. */
    private fun readCapped(z: ZipFile, e: ZipEntry, cap: Long): ByteArray {
        val limit = if (e.size >= 0) minOf(e.size, cap) else cap
        val out = java.io.ByteArrayOutputStream()
        z.getInputStream(e).use { input ->
            val buf = ByteArray(64 * 1024)
            var got = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                got += n
                if (got > limit) throw Error("too_big", e.name)
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray()
    }

    private fun extract(z: ZipFile, e: ZipEntry, dest: File, step: (Int) -> Unit) {
        val limit = if (e.size >= 0) minOf(e.size, maxTotal) else maxTotal
        var got = 0L
        z.getInputStream(e).use { input ->
            dest.outputStream().use { out ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    got += n
                    if (got > limit) throw Error("too_big", e.name)
                    out.write(buf, 0, n)
                    step(n)
                }
            }
        }
    }

    /** What [install] leaves for the caller to do: where to start listening (a chapter's base and ms). */
    data class Installed(val title: String, val placeBase: String?, val placeMs: Long, val placeIndex: Int)

    /**
     * Fills [book], a new empty folder, with what the package brings: chapters (audio as it comes: the player
     * takes MP3, AAC and WAV), subtitles, EPUB and state. The index goes last, so the book only shows in the
     * library when it is whole; cancelled or failed, the caller deletes the folder.
     */
    fun install(
        f: File, book: File, title: String,
        progress: (Long, Long) -> Unit = { _, _ -> }, cancelled: () -> Boolean = { false },
    ): Installed {
        val (m, byName) = open(f)
        val imported = m.optString("kind") == "import"
        val total = byName.values.sumOf { it.size.coerceAtLeast(0) }.coerceAtLeast(1)
        var done = 0L
        val step = { n: Int ->
            if (cancelled()) throw Cancelled()
            done += n
            progress(minOf(done, total), total)
        }
        book.mkdirs()
        val src = m.getJSONArray("chapters")
        val chapters = (0 until src.length()).map { src.getJSONObject(it) }.sortedBy { it.optInt("id") }
        val index = JSONArray()
        try {
            ZipFile(f).use { z ->
                if (!m.isNull("epub") && m.has("epub")) extract(z, byName.getValue("source.epub"), File(book, "source.epub"), step)
                for (c in chapters) {
                    val base = c.getString("base")
                    val raw = readCapped(z, byName.getValue(c.getString("cues")), MAX_JSON)
                    val cues = try {
                        JSONObject(raw.toString(Charsets.UTF_8)).also { if (it.has("cues")) it.getJSONArray("cues") }
                    } catch (e: Exception) {
                        throw Error("bad_manifest", "${c.getString("cues")}: ${e.message}")
                    }
                    step(raw.size)
                    val audioName = c.getString("audio")
                    extract(z, byName.getValue(audioName), File(book, audioName), step)
                    val doneCh = c.optBoolean("done", true)
                    val title0 = c.optString("title").ifEmpty { cues.optString("title") }
                    val e = JSONObject().put("id", c.optInt("id")).put("base", base).put("title", title0)
                        .put("n", c.optInt("n", cues.optJSONArray("cues")?.length() ?: 0))
                        .put("duration", c.optDouble("duration", cues.optDouble("duration", 0.0)))
                        .put("done", doneCh).put("file", audioName)
                    if (!doneCh && !imported) {
                        // Half done: narrating resumes from the WAV cut at frames; anything else starts the chapter over.
                        val w = if (audioName.endsWith(".wav")) runCatching { wavLayout(File(book, audioName)) }.getOrNull() else null
                        if (w != null) {
                            val frames = c.optLong("frames").takeIf { it > 0 }?.coerceAtMost(w.frames) ?: w.frames
                            e.put("sr", w.rate).put("frames", frames)
                        } else {
                            e.put("sr", 0).put("frames", 0)
                        }
                    } else {
                        e.put("frames", 0)
                    }
                    if (!cues.has("title")) cues.put("title", title0)
                    if (!cues.has("duration")) cues.put("duration", e.optDouble("duration"))
                    Library.writeAtomic(File(book, "$base.json"), cues.toString())
                    index.put(e)
                }
            }
        } catch (e: ZipException) {
            throw Error("not_zip", e.message.orEmpty())
        }
        // Where it came from: the app that shared it.
        Library.writeAtomic(File(book, Library.ORIGIN), JSONObject().put("package", m.optString("app")).toString())
        Library.writeAtomic(File(book, "title.txt"), title)
        val complete = m.optBoolean("complete", true)
        val state = if (imported) {
            JSONObject().put("total", 1).put("complete", complete).put("kind", "import")
                .put("covered", m.optDouble("covered", 0.0)).put("dur", m.optDouble("dur", 0.0))
                .put("language", m.optString("language").ifEmpty { "auto" })
        } else {
            JSONObject().put("total", maxOf(m.optInt("total"), index.length())).put("complete", complete)
                .also { s -> if (m.has("sentences")) s.put("sentences", m.optInt("sentences")) }
        }
        Library.writeAtomic(File(book, "gen_state.json"), state.toString())
        Library.writeAtomic(File(book, "manifest.json"), index.toString())
        val pos = m.optJSONObject("position")
        val placeBase = pos?.optString("base")?.takeIf { b -> (0 until index.length()).any { index.getJSONObject(it).optString("base") == b } }
        val placeIndex = (0 until index.length()).firstOrNull { index.getJSONObject(it).optString("base") == placeBase } ?: -1
        return Installed(title, placeBase, if (placeBase != null) pos.optLong("pos").coerceAtLeast(0) else 0, placeIndex)
    }

    /** "Title (2)", "Title (3)"…: the first that no book has. */
    fun copyTitle(title: String, taken: Collection<String>): String {
        val lower = taken.map { it.trim().lowercase() }.toSet()
        var n = 2
        while ("$title ($n)".lowercase() in lower) n++
        return "$title ($n)"
    }

    fun sameTitle(title: String, taken: Collection<String>) = taken.any { it.trim().equals(title.trim(), ignoreCase = true) }
}
