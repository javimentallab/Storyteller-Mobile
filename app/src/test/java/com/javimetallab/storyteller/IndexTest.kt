package com.javimetallab.storyteller

import com.javimetallab.storyteller.data.Library
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** Resuming a book must not lose what is already narrated. */
class IndexTest {
    private fun book(): File = Files.createTempDirectory("book").toFile().also { it.deleteOnExit() }

    private fun ids(a: JSONArray) = (0 until a.length()).map { a.getJSONObject(it).getInt("id") }

    @Test
    fun noIndexIsANewBook() {
        assertNull(Library.readIndex(book()))
    }

    @Test
    fun anUnreadableIndexStopsInsteadOfStartingOver() {
        val b = book()
        File(b, "manifest.json").writeText("""[{"id":1,"done":tr""")    // cut off
        assertThrows(IOException::class.java) { Library.readIndex(b) }
    }

    @Test
    fun anIndexCutOffBeforeTheRenameIsInTheTmp() {
        val b = book()
        File(b, "manifest.json.tmp").writeText("""[{"id":1,"done":true},{"id":2,"done":true}]""")
        assertEquals(listOf(1, 2), ids(Library.readIndex(b)!!))
    }
}
