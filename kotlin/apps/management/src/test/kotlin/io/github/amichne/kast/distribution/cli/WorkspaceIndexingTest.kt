package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.baseline.BaselineIndexing
import io.github.amichne.kast.distribution.contract.baseline.BaselineScan
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class WorkspaceIndexingTest {
    @Test
    fun `an absent, unreadable or unknown indexing record is not an empty queue`(@TempDir temporary: Path) {
        val checkout = CheckoutFiles(temporary, foreign = emptyList())
        assertEquals(0, readIndexing(temporary, checkout).scans)
        assertEquals(
            BaselineIndexing(
                schemaVersion = 1,
                scans = 1,
                unread = 1,
                library = BaselineScan(1, 7, 0),
                checkoutLibrary = BaselineScan(0, 0, 0),
                jdk = BaselineScan(1, 9, 2),
                queued = listOf("2 files: JDK x (java.base)"),
                unknown = listOf("Synthetic library y"),
            ),
            readIndexing(resource("indexing"), checkout),
        )
    }

    @Test
    fun `only a library that lies wholly in the checkout is the checkout's own`(@TempDir temporary: Path) {
        val root = Files.createDirectory(temporary.resolve("checkout"))
        val gradleHome = Files.createDirectories(root.resolve(".gradle-home"))
        val store = Files.createDirectory(temporary.resolve("store"))
        fun file(path: Path): Path = Files.createFile(Files.createDirectories(path.parent).resolve(path.fileName))
        val metadata = file(root.resolve(".kotlin/metadata/stdlib-commonMain.klib"))
        val stored = file(store.resolve("shared/gradle/caches/a.jar"))
        val link = Files.createSymbolicLink(root.resolve("libs"), stored.parent)
        val _ = file(root.resolve(".cache/c.jar"))
        val cache = Files.createSymbolicLink(gradleHome.resolve("modules"), root.resolve(".cache"))
        val checkout = CheckoutFiles(root, foreign = listOf(gradleHome, store))
        assertTrue(checkout.holdsAll(listOf("jar://$metadata!/")))
        assertTrue(checkout.holdsAll(listOf("<project root>/.kotlin/metadata", "file://$metadata")))
        val foreign =
            mapOf(
                "no path" to emptyList(),
                "the Gradle home" to listOf("jar://$stored!/"),
                "mixed roots" to listOf("jar://$metadata!/", "jar://$stored!/"),
                "a Gradle home in the checkout" to listOf("jar://${file(gradleHome.resolve("caches/b.jar"))}!/"),
                "a link from the Gradle home into the checkout" to listOf("jar://${cache.resolve("c.jar")}!/"),
                "a link that leaves the checkout" to listOf("jar://${link.resolve("a.jar")}!/"),
                "a way out of the checkout" to listOf("<project root>/../store/shared"),
                "a neighbor with a longer name" to listOf("file://${file(temporary.resolve("checkout2/a.klib"))}"),
                "an absent file" to listOf("jar://$root/absent.klib!/"),
                "another scheme" to listOf("jrt://$root!/java.base"),
            )
        for ((name, roots) in foreign) assertFalse(checkout.holdsAll(roots), name)
    }

    @Test
    fun `a library of the checkout is counted apart`(@TempDir temporary: Path) {
        val library = Files.createFile(temporary.resolve("stdlib-commonMain.klib"))
        val record = Files.readString(resource("indexing").resolve("diagnostic-scan.json"))
        val log = Files.createDirectory(temporary.resolve("log"))
        Files.writeString(
            log.resolve("diagnostic-scan.json"),
            record.replaceFirst("\"roots\": []", "\"roots\": [\"jar://$library!/\"]"),
        )
        val indexing = readIndexing(log, CheckoutFiles(temporary, foreign = emptyList()))
        assertEquals(BaselineScan(1, 7, 0), indexing.checkoutLibrary)
        assertEquals(BaselineScan(0, 0, 0), indexing.library)
    }

    @Test
    fun `a provider of an unknown kind matters only when it queues files`(@TempDir temporary: Path) {
        val record = Files.readString(resource("indexing").resolve("diagnostic-scan.json"))
        val idle = "dirty files iterator (from orphan queue=true)"
        Files.writeString(
            temporary.resolve("diagnostic-scan.json"),
            record.replace("Synthetic library y", idle).replace(": 5000,", ": 0,"),
        )
        assertEquals(emptyList<String>(), readIndexing(temporary, CheckoutFiles(temporary, emptyList())).unknown)
    }

    private fun resource(name: String): Path = Path.of(checkNotNull(javaClass.getResource("/management/$name")).toURI())
}
