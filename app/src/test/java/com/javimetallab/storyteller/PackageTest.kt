package com.javimetallab.storyteller

import com.javimetallab.storyteller.data.Library
import com.javimetallab.storyteller.data.Package
import com.javimetallab.storyteller.data.Parse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * The ".storyteller" package, both ways. share/libro-movil is a book as this phone leaves it (AAC in .m4a made by
 * ffmpeg, a chapter half done in WAV); share/escritorio.storyteller was written by the desktop app's code
 * (st_share.py, its test_compartir), so this side opens what the other one writes. writesSampleForDesktop leaves
 * build/share-samples/movil.storyteller, which goes to the desktop repo as tests/data/movil.storyteller.
 */
class PackageTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun resource(name: String) = File(javaClass.classLoader!!.getResource(name)!!.toURI())

    private fun mobileBook(): File {
        val d = tmp.newFolder("leyendas-del-movil")
        resource("share/libro-movil").copyRecursively(d, overwrite = true)
        return d
    }

    private fun names(f: File) = ZipFile(f).use { z -> z.entries().asSequence().map { it.name }.sorted().toList() }

    private fun entryBytes(f: File, name: String) = ZipFile(f).use { z -> z.getInputStream(z.getEntry(name)).readBytes() }

    private fun index(d: File) = Library.readIndex(d)!!.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

    private fun json(f: File) = JSONObject(f.readText())

    @Test
    fun writesWhatThePhoneHas() {
        val book = mobileBook()
        val out = File(tmp.root, "Leyendas.storyteller")
        val seen = ArrayList<Pair<Long, Long>>()
        val m = Package.write(book, "Leyendas del móvil", "cap02", 700, "Storyteller Mobile 1.1.4", out,
            progress = { d, t -> seen += d to t })
        assertTrue(out.isFile)
        assertFalse(File(out.path + ".part").exists())
        assertEquals(seen.last().first, seen.last().second)
        assertEquals(
            listOf("cap01.json", "cap01.m4a", "cap02.json", "cap02.m4a", "cap03.json", "cap03.wav", "manifest.json", "source.epub"),
            names(out),
        )
        assertEquals("storyteller", m.getString("format"))
        assertEquals(1, m.getInt("version"))
        assertEquals("narrate", m.getString("kind"))
        assertEquals(4, m.getInt("total"))
        assertEquals(9, m.getInt("sentences"))
        assertFalse(m.getBoolean("complete"))
        assertEquals("cap02", m.getJSONObject("position").getString("base"))
        assertEquals(700, m.getJSONObject("position").getLong("pos"))
        val c3 = m.getJSONArray("chapters").getJSONObject(2)
        assertEquals(false, c3.getBoolean("done"))
        assertEquals(24000, c3.getLong("frames"))
        // The half-done chapter goes cut to what the index takes as good: 24000 samples, and 2 of its 3 subtitles.
        val wav = entryBytes(out, "cap03.wav")
        assertEquals(44 + 48000, wav.size)
        assertEquals(48000, ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN).getInt(40))
        assertEquals(2, JSONObject(String(entryBytes(out, "cap03.json"))).getJSONArray("cues").length())
        assertTrue(entryBytes(out, "cap01.m4a").contentEquals(File(book, "cap01.m4a").readBytes()))
        assertEquals("package", Package.sniff(out))
        assertEquals(m.toString(), Package.read(out).toString())
    }

    @Test
    fun roundTripOnThePhone() {
        val out = File(tmp.root, "x.storyteller")
        Package.write(mobileBook(), "Leyendas del móvil", "cap02", 700, "Storyteller Mobile 1.1.4", out)
        val dest = File(tmp.root, "books/leyendas-2")
        val got = Package.install(out, dest, "Leyendas del móvil (2)")
        assertEquals(Package.Installed("Leyendas del móvil (2)", "cap02", 700, 1), got)
        val idx = index(dest)
        assertEquals(listOf("cap01.m4a", "cap02.m4a", "cap03.wav"), idx.map { it.getString("file") })
        assertEquals(listOf(true, true, false), idx.map { it.getBoolean("done") })
        assertEquals(24000, idx[2].getLong("frames"))
        assertEquals(24000, idx[2].getInt("sr"))
        val chapters = Parse.chapters(Library.readIndex(dest), false)
        assertEquals(listOf("cap01.m4a", "cap02.m4a", "cap03.wav"), chapters.map { it.file })
        assertTrue(chapters[2].partial)
        assertEquals(JSONObject("""{"total":4,"complete":false,"sentences":9}""").toString(), json(File(dest, "gen_state.json")).toString())
        assertEquals("Leyendas del móvil (2)", File(dest, "title.txt").readText())
        assertTrue(json(File(dest, Library.ORIGIN)).has("package"))
        assertEquals("epub", Package.sniff(File(dest, "source.epub")))
        assertFalse(File(dest, "cap03.wav.part").exists())
    }

    @Test
    fun writesSampleForDesktop() {
        val out = File("build/share-samples/movil.storyteller").absoluteFile
        out.parentFile!!.mkdirs()
        Package.write(mobileBook(), "Leyendas del móvil", "cap02", 700, "Storyteller Mobile 1.1.4", out)
        assertEquals("package", Package.sniff(out))
    }

    /** Written by the desktop app: MP3 at 128k stays MP3 (the player takes it), the WAV half done stays WAV. */
    @Test
    fun opensTheDesktopSample() {
        val sample = resource("share/escritorio.storyteller")
        val m = Package.read(sample)
        assertEquals("storyteller", m.getString("format"))
        assertTrue(m.getString("app").startsWith("Storyteller "))
        val dest = File(tmp.root, "books/leyendas")
        val got = Package.install(sample, dest, m.getString("title"))
        assertEquals(Package.Installed("Leyendas", "cap02", 700, 1), got)
        val idx = index(dest)
        assertEquals(listOf("cap01.mp3", "cap02.mp3", "cap03.wav"), idx.map { it.getString("file") })
        for (e in idx) {
            val f = File(dest, e.getString("file"))
            assertTrue(f.length() > 0)
            val cues = json(File(dest, e.getString("base") + ".json")).getJSONArray("cues")
            assertEquals(e.getInt("n"), cues.length())
        }
        // MP3 frame sync at the start of a desktop chapter: it arrives as it was, not converted.
        val head = File(dest, "cap01.mp3").readBytes()
        assertTrue((head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte()) || (head[0].toInt() and 0xff) == 0xff)
        assertEquals(24000, idx[2].getLong("frames"))
        val state = json(File(dest, "gen_state.json"))
        assertEquals(4, state.getInt("total"))
        assertFalse(state.getBoolean("complete"))
        val chapters = Parse.chapters(Library.readIndex(dest), false)
        assertTrue(chapters[2].partial)
        assertEquals("cap03.wav", chapters[2].file)
        // And back again to the desktop: the same chapters, MP3 as it came.
        val again = File(tmp.root, "again.storyteller")
        val m2 = Package.write(dest, "Leyendas", "cap02", 700, "Storyteller Mobile 1.1.4", again)
        val audio = (0 until 3).map { m2.getJSONArray("chapters").getJSONObject(it).getString("audio") }
        assertEquals(listOf("cap01.mp3", "cap02.mp3", "cap03.wav"), audio)
    }

    @Test
    fun anAudiobookTranscribedHere() {
        val d = tmp.newFolder("audio")
        resource("share/libro-movil/cap01.m4a").copyTo(File(d, "cap01.m4a"))
        resource("share/libro-movil/cap01.json").copyTo(File(d, "cap01.json"))
        File(d, "manifest.json").writeText("""[{"id":1,"base":"cap01","title":"Audio","n":2,"duration":1.0,"done":false,"file":"cap01.m4a"}]""")
        File(d, "gen_state.json").writeText("""{"total":1,"complete":false,"kind":"import","covered":0.5,"dur":1.0,"language":"es"}""")
        val out = File(tmp.root, "a.storyteller")
        val m = Package.write(d, "Audio", null, 0, "Storyteller Mobile 1.1.4", out)
        assertEquals("import", m.getString("kind"))
        assertEquals(0.5, m.getDouble("covered"), 0.0)
        assertEquals("es", m.getString("language"))
        assertTrue(m.isNull("epub"))
        assertTrue(m.isNull("position"))
        val dest = File(tmp.root, "books/audio")
        Package.install(out, dest, "Audio")
        val st = json(File(dest, "gen_state.json"))
        assertEquals("import", st.getString("kind"))
        assertEquals(0.5, st.getDouble("covered"), 0.0)
        assertEquals("cap01.m4a", index(dest)[0].getString("file"))
    }

    @Test
    fun nothingToShareYet() {
        val d = tmp.newFolder("nada")
        resource("share/libro-movil/source.epub").copyTo(File(d, "source.epub"))
        File(d, "gen_state.json").writeText("""{"total": 0, "sentences": 0, "complete": false}""")
        val c = Package.contents(d)
        assertNull(c.pkg)
        assertEquals(File(d, "source.epub").length(), c.epub)
        try {
            Package.write(d, "Nada", null, 0, "x", File(tmp.root, "n.storyteller"))
            fail()
        } catch (e: Package.Error) {
            assertEquals("nothing", e.code)
        }
        val epub = File(tmp.root, "Nada.epub")
        Package.writeEpub(d, epub)
        assertTrue(epub.readBytes().contentEquals(File(d, "source.epub").readBytes()))
    }

    @Test
    fun sizesAndWarnings() {
        val book = mobileBook()
        val c = Package.contents(book)
        val out = File(tmp.root, "x.storyteller")
        Package.write(book, "T", null, 0, "x", out)
        assertTrue(Math.abs(c.pkg!! - out.length()) < 8192)          // what is announced is what it takes
        assertNull(Package.sizeWarning(10_000_000))
        assertEquals("mail", Package.sizeWarning(30_000_000))
        assertEquals("messenger", Package.sizeWarning(3_000_000_000))
        assertEquals("Cien años soledad.storyteller", Package.safeFileName("Cien años: \"soledad\"?", ".storyteller"))
        assertEquals("book.epub", Package.safeFileName("...", ".epub"))
    }

    @Test
    fun cancellingLeavesNothing() {
        val book = mobileBook()
        val out = File(tmp.root, "x.storyteller")
        try {
            Package.write(book, "T", null, 0, "x", out, cancelled = { true })
            fail()
        } catch (_: Package.Cancelled) {
        }
        assertFalse(out.exists())
        assertFalse(File(out.path + ".part").exists())
        Package.write(book, "T", null, 0, "x", out)
        var calls = 0
        val dest = File(tmp.root, "books/t")
        try {
            Package.install(out, dest, "T", cancelled = { ++calls > 3 })
            fail()
        } catch (_: Package.Cancelled) {
        }
        assertFalse(File(dest, "manifest.json").exists())             // never shows in the library half made
    }

    @Test
    fun sameTitleMakesACopy() {
        val taken = listOf("Leyendas", "Leyendas (2)", "Otro")
        assertTrue(Package.sameTitle(" leyendas ", taken))
        assertFalse(Package.sameTitle("Leyenda", taken))
        assertEquals("Leyendas (3)", Package.copyTitle("Leyendas", taken))
        assertEquals("Otro (2)", Package.copyTitle("Otro", taken))
    }

    // ---- what isn't valid

    private fun zip(files: Map<String, ByteArray>, manifest: JSONObject?): File {
        val f = File.createTempFile("pkg", ".storyteller", tmp.root)
        ZipOutputStream(f.outputStream()).use { z ->
            if (manifest != null) {
                z.putNextEntry(ZipEntry("manifest.json"))
                z.write(manifest.toString().toByteArray())
                z.closeEntry()
            }
            for ((n, b) in files) {
                z.putNextEntry(ZipEntry(n))
                z.write(b)
                z.closeEntry()
            }
        }
        return f
    }

    private fun base(edit: JSONObject.() -> Unit = {}) = JSONObject(
        """{"format":"storyteller","version":1,"title":"T","kind":"narrate","epub":null,
           "chapters":[{"id":1,"base":"cap01","n":1,"done":true,"audio":"cap01.mp3","cues":"cap01.json"}]}""",
    ).apply(edit)

    private val ok = mapOf("cap01.mp3" to byteArrayOf(1), "cap01.json" to "{}".toByteArray())

    private fun code(f: File): String = try {
        Package.read(f)
        "ok"
    } catch (e: Package.Error) {
        e.code
    }

    @Test
    fun whatIsRefused() {
        assertEquals("ok", code(zip(ok, base())))
        assertEquals("not_zip", code(File(tmp.root, "t.txt").apply { writeText("hola") }))
        assertEquals("not_package", code(zip(ok, null)))
        assertEquals("not_package", code(zip(ok, base { put("format", "otro") })))
        assertEquals("newer", code(zip(ok, base { put("version", 2) })))
        assertEquals("bad_manifest", code(zip(ok, base { put("version", "x") })))
        for (bad in listOf("../cap01.mp3", "a/cap01.mp3", "C:cap01.mp3", "/cap01.mp3", "\\cap01.mp3", "cap01.exe", "..cap01.mp3", "dir/")) {
            assertEquals(bad, "bad_name", code(zip(ok + (bad to byteArrayOf(1)), base())))
        }
        assertEquals("missing", code(zip(mapOf("cap01.json" to "{}".toByteArray()), base())))
        fun chap(edit: JSONObject.() -> Unit) = base { getJSONArray("chapters").getJSONObject(0).edit() }
        assertEquals("bad_name", code(zip(ok, chap { put("audio", "cap02.mp3") })))
        assertEquals("bad_manifest", code(zip(ok, chap { put("base", "../x") })))
        assertEquals("bad_manifest", code(zip(ok, base { getJSONArray("chapters").put(getJSONArray("chapters").getJSONObject(0)) })))
        assertEquals("missing", code(zip(ok, base { put("epub", "source.epub") })))
        assertEquals("bad_manifest", code(zip(ok, base { put("title", " ") })))
        val old = Package.maxTotal
        Package.maxTotal = 1
        try {
            assertEquals("too_big", code(zip(ok, base())))
        } finally {
            Package.maxTotal = old
        }
    }

    @Test
    fun sniffing() {
        assertEquals("epub", Package.sniff(resource("share/libro-movil/source.epub")))
        assertEquals("package", Package.sniff(resource("share/escritorio.storyteller")))
        assertNull(Package.sniff(File(tmp.root, "t.txt").apply { writeText("hola") }))
        assertNull(Package.sniff(zip(ok, base { put("format", "otro") })))
    }

    @Test
    fun theDesktopSampleIsListedLikeAnyBook() {
        // What the library shows comes from manifest.json and gen_state.json, as for a book narrated here.
        val dest = File(tmp.root, "books/leyendas")
        Package.install(resource("share/escritorio.storyteller"), dest, "Leyendas")
        val chapters = Parse.chapters(JSONArray(File(dest, "manifest.json").readText()), false)
        assertEquals(3, chapters.size)
        assertEquals(2, chapters.count { it.done })
        assertEquals(3.0, chapters.sumOf { it.duration }, 0.01)
    }
}
