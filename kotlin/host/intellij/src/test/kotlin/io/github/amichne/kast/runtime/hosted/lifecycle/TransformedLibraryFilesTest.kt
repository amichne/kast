package io.github.amichne.kast.runtime.hosted.lifecycle

import io.github.amichne.kast.distribution.contract.gradle.ImportedLibrary
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.runtime.hosted.workspace.CheckoutFailure
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class TransformedLibraryFilesTest {
    @TempDir lateinit var directory: Path

    private inner class Checkout(name: String) {
        val root: Path = Files.createDirectories(directory.resolve(name))
        val extracted: Path = root.resolve(ImportedLibrary.CHECKOUT_DIRECTORY)
        val files = TransformedLibraryFiles(checkout = root, kept = directory.resolve("kept"))

        fun extract(name: String, text: String): Path {
            Files.createDirectories(extracted)
            val file = Files.writeString(extracted.resolve(name), text)
            return Files.setLastModifiedTime(file, FileTime.fromMillis(TIME))
        }

        fun keep(vararg libraries: Path) = (files.keep(libraries.asSequence()) as Refinement.Refined).value

        /** The model names exactly the libraries of its archive, and [others]. */
        fun restore(libraries: List<ImportedLibrary>, vararg others: Path) =
            files.restore(libraries, model(libraries.map { extracted.resolve(it.file.name) } + others))

        fun texts(): Map<String, String> =
            if (!Files.isDirectory(extracted)) emptyMap()
            else
                Files.newDirectoryStream(extracted).use { files ->
                    files.associate { it.fileName.toString() to Files.readString(it) }
                }
    }

    private val producer by lazy { Checkout("producer") }

    /** Two libraries of the model, and one file beside them that it does not name. */
    private fun kept(): List<ImportedLibrary> {
        val _ = producer.extract("unnamed.klib", "other")
        return producer.keep(producer.extract("a.klib", "first"), producer.extract("b.klib", "second"))
    }

    private fun model(imported: List<Path>, external: Set<Path> = emptySet()) =
        ModelLibraries(imported.toSet(), external)

    private fun rejected(failure: LibraryRestoreFailure) = Refinement.Rejected(failure)

    @Test
    fun `a checkout gets the absent libraries of the model with their names and times`() {
        val libraries = kept()
        val consumer = Checkout("consumer")
        val present = consumer.extract("a.klib", "first")
        Files.setLastModifiedTime(present, FileTime.fromMillis(1_000))
        val written = consumer.extracted.resolve("b.klib")
        assertEquals(Refinement.Refined(listOf(written)), consumer.restore(libraries))
        assertEquals(mapOf("a.klib" to "first", "b.klib" to "second"), consumer.texts())
        assertEquals(TIME, Files.getLastModifiedTime(written).toMillis())
        assertEquals(1_000, Files.getLastModifiedTime(present).toMillis())
        assertEquals(Refinement.Refined(emptyList<Path>()), consumer.restore(libraries))
    }

    @Test
    fun `another file under the name of a library stays, and no other library appears`() {
        val libraries = kept()
        val consumer = Checkout("consumer")
        val _ = consumer.extract("b.klib", "mine")
        assertEquals(rejected(LibraryRestoreFailure.DIFFERENT_FILE), consumer.restore(libraries))
        assertEquals(mapOf("b.klib" to "mine"), consumer.texts())
        Files.delete(consumer.extracted.resolve("b.klib"))
        Files.createSymbolicLink(consumer.extracted.resolve("b.klib"), directory.resolve("kept/b.klib"))
        assertEquals(rejected(LibraryRestoreFailure.DIFFERENT_FILE), consumer.restore(libraries))
        assertEquals(setOf("b.klib"), consumer.texts().keys)
    }

    @Test
    fun `a linked directory leads nowhere`() {
        val libraries = kept()
        val outside = Files.createDirectory(directory.resolve("outside"))
        for (place in listOf(".kotlin", ".kotlin/metadata", ImportedLibrary.CHECKOUT_DIRECTORY)) {
            val consumer = Checkout("consumer-${place.length}")
            val link = consumer.root.resolve(place)
            Files.createDirectories(link.parent)
            Files.createSymbolicLink(link, outside)
            assertEquals(rejected(LibraryRestoreFailure.DIRECTORY_REPLACED), consumer.restore(libraries), place)
        }
        assertEquals(0, Files.list(outside).use { it.count() })
    }

    @Test
    fun `a damaged or absent copy writes nothing`() {
        val libraries = kept()
        val consumer = Checkout("consumer")
        val copy = directory.resolve("kept/b.klib")
        for (damage in listOf<() -> Unit>({ Files.writeString(copy, "damaged") }, { Files.delete(copy) })) {
            damage()
            assertEquals(rejected(LibraryRestoreFailure.COPY_DAMAGED), consumer.restore(libraries))
            assertEquals(emptyMap<String, String>(), consumer.texts())
        }
    }

    @Test
    fun `a library that the model does not name, or that the archive has twice, writes nothing`() {
        val libraries = kept()
        val consumer = Checkout("consumer")
        val first = model(listOf(consumer.extracted.resolve("a.klib")))
        assertEquals(rejected(LibraryRestoreFailure.OUTSIDE_MODEL), consumer.files.restore(libraries, first))
        assertEquals(rejected(LibraryRestoreFailure.OUTSIDE_MODEL), consumer.restore(libraries + libraries.first()))
        assertEquals(emptyMap<String, String>(), consumer.texts())
    }

    @Test
    fun `a model that needs another absent library writes nothing`() {
        val libraries = kept()
        val consumer = Checkout("consumer")
        val absent = rejected(LibraryRestoreFailure.LIBRARY_ABSENT)
        assertEquals(absent, consumer.restore(libraries, consumer.extracted.resolve("cinterop.klib")))
        // The model of a Kotlin/Native target names a directory that only an import on this machine creates.
        val platform = directory.resolve("home/.konan/klib/common/stdlib")
        val native = model(libraries.map { consumer.extracted.resolve(it.file.name) }, setOf(platform))
        assertEquals(absent, consumer.files.restore(libraries, native))
        assertEquals(absent, consumer.files.restore(emptyList(), model(emptyList(), setOf(platform))))
        assertEquals(emptyMap<String, String>(), consumer.texts())
        Files.createDirectories(platform)
        assertEquals(2, (consumer.files.restore(libraries, native) as Refinement.Refined).value.size)
    }

    @Test
    fun `the record of an import names only the libraries that it extracted`() {
        val _ = kept()
        val other = Files.writeString(producer.root.resolve("other.klib"), "elsewhere")
        val libraries = producer.keep(producer.extract("c.klib", "third"), other)
        assertEquals(listOf("c.klib"), libraries.map { it.file.name })
        val changed = producer.keep(producer.extract("a.klib", "later"))
        val consumer = Checkout("consumer")
        assertEquals(1, (consumer.restore(changed) as Refinement.Refined).value.size)
        assertEquals(mapOf("a.klib" to "later"), consumer.texts())
        assertEquals(
            Refinement.Rejected(CheckoutFailure.UNREADABLE),
            producer.files.keep(sequenceOf(producer.extracted.resolve("absent.klib"))),
        )
    }

    private companion object {
        /** Not a whole second, as the time of a file that an import wrote. */
        const val TIME = 1_700_000_000_123L
    }
}
