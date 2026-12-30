package io.github.amichne.kast.runtime.hosted.workspace

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ImportedInputContentsTest {
    private val disk = mutableMapOf(FILE to text("a"))
    private val contents = ImportedInputContents(files = { setOf(FILE, OTHER) }) { disk[it] ?: InputContent.Absent }

    @Test
    fun `text that the import began with changes nothing`() {
        contents.importBegins()
        assertFalse(write(FILE, "a"))
        assertTrue(write(FILE, "b"))
        assertTrue(write(OTHER, "a"))
    }

    @Test
    fun `text that the build wrote for the first time needs one more import`() {
        contents.importBegins()
        assertTrue(write(OTHER, "a"))
        contents.importBegins()
        assertFalse(write(OTHER, "a"))
    }

    @Test
    fun `without an import or a checksum each event is a change`() {
        assertTrue(write(FILE, "a"))
        contents.importBegins()
        contents.forget()
        assertTrue(write(FILE, "a"))
        disk[FILE] = InputContent.Unknown
        contents.importBegins()
        assertTrue(contents.changed(FILE))
    }

    private fun write(path: String, value: String): Boolean {
        disk[path] = text(value)
        return contents.changed(path)
    }

    private companion object {
        const val FILE = "/w/local.properties"
        const val OTHER = "/w/gradle.properties"

        fun text(value: String): InputContent = InputContent.Known(value.hashCode().toLong())
    }
}
