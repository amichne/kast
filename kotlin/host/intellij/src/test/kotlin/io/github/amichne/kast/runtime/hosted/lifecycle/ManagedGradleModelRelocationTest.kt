package io.github.amichne.kast.runtime.hosted.lifecycle

import com.amazon.ion.IonType
import com.amazon.ion.system.IonBinaryWriterBuilder
import com.amazon.ion.system.IonReaderBuilder
import io.github.amichne.kast.distribution.contract.gradle.GradleModelRelocationRecord
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import net.jpountz.lz4.LZ4Factory
import net.jpountz.lz4.LZ4FrameOutputStream
import net.jpountz.util.Native
import net.jpountz.xxhash.XXHashFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ManagedGradleModelRelocationTest {
    @TempDir lateinit var directory: Path

    private val donor = "/donors/kast"

    private val root: Path by lazy { Files.createDirectories(directory.resolve("worktree")).toRealPath() }

    private val canonical: CanonicalWorkspaceRoot by lazy {
        (CanonicalWorkspaceRoot.fromCanonicalPath(root) as Refinement.Refined).value
    }

    private val system: Path by lazy { Files.createDirectories(directory.resolve("system")).toRealPath() }

    private val cache = "projects/worktree.1/cache-state.xml"
    private val model = "projects/worktree.1/external_build_system/project.dat"
    private val module = "projects/worktree.1/external_build_system/modules/app.xml"
    private val identity = "kast-projects/abc/.idea/workspace.xml"

    @Test
    fun `a root moves only where it begins a path`() {
        val relocation = GradleRootRelocation("/a/kast", "/b/tree")
        assertEquals("/b/tree", relocation.text("/a/kast"))
        assertEquals("file:///b/tree/src", relocation.text("file:///a/kast/src"))
        assertEquals("{\\\"root\\\":\\\"/b/tree\\\"}", relocation.text("{\\\"root\\\":\\\"/a/kast\\\"}"))
        assertEquals("/a/kast-other/src /b/tree;/b/tree", relocation.text("/a/kast-other/src /a/kast;/a/kast"))
        assertEquals("/x/a/kast/src", GradleRootRelocation("/x/a/kast", "/x/a/kast").text("/x/a/kast/src"))
    }

    @Test
    fun `XML text moves a root that holds markup characters in its escaped form`() {
        val relocation = GradleRootRelocation("/home/R&D/kast", "/home/a<b/tree")
        assertEquals(
            "<root url=\"file:///home/a&lt;b/tree/src\"/><![CDATA[{\"/home/a<b/tree/build.gradle.kts\":1}]]>",
            relocation.xmlText(
                "<root url=\"file:///home/R&amp;D/kast/src\"/><![CDATA[{\"/home/R&D/kast/build.gradle.kts\":1}]]>"
            ),
        )
        assertEquals("/a/kast/wt/src", GradleRootRelocation("/a/kast", "/a/kast/wt").xmlText("/a/kast/src"))
    }

    @Test
    fun `a recipient with markup characters moves once in XML attributes and in CDATA`() {
        val relocation = GradleRootRelocation("/a/kast", "/a/kast/R&D")
        val original =
            """<root url="file:///a/kast/src"><![CDATA[{"/a/kast/build.gradle.kts":1}]]>""" +
                "<path>/a/kast</path></root>"
        val expected =
            """<root url="file:///a/kast/R&amp;D/src"><![CDATA[{"/a/kast/R&D/build.gradle.kts":1}]]>""" +
                "<path>/a/kast/R&amp;D</path></root>"
        assertEquals(expected, relocation.xmlText(original))
    }

    @Test
    fun `a project-relative path reaching the filesystem root stays anchored there`() {
        val relocation = GradleRootRelocation("/var/tmp/project", "/home/runner/work/user/project")
        assertEquals(
            "jar:///root/.gradle/caches/lib.jar!/",
            relocation.text("jar://\$PROJECT_DIR\$/../../../root/.gradle/caches/lib.jar!/"),
        )
        assertEquals("/", relocation.text("\$PROJECT_DIR\$/../../.."))
    }

    @Test
    fun `a project-relative path that leaves the root keeps its place at another depth`() {
        val relocation = GradleRootRelocation("/home/dev/kast", "/home/dev/trees/wt")
        assertEquals(
            "jar:///home/gradle/caches/lib.jar!/ jar://\$PROJECT_DIR\$/src",
            relocation.text("jar://\$PROJECT_DIR\$/../../gradle/caches/lib.jar!/ jar://\$PROJECT_DIR\$/src"),
        )
        assertEquals("/home/dev/x", relocation.text("\$PROJECT_DIR\$/../x"))
        assertEquals("\$PROJECT_DIR\$/../../../../x", relocation.text("\$PROJECT_DIR\$/../../../../x"))
    }

    @Test
    fun `a seeded model moves to the new root in every file and in compressed Ion`() {
        seed(compressed = true)
        val relocation = relocateSeededGradleModel(system, canonical)

        assertEquals(
            GradleModelRelocation.Relocated(
                RelocatedGradleInputs(mapOf("$root/settings.gradle.kts" to 7L, "/gradle/gradle.properties" to 9L))
            ),
            relocation,
        )
        assertFalse(Files.exists(GradleModelRelocationRecord.path(system)))
        assertEquals(listOf("$root/app", "$root/app/src", "$root/app/build/lib.jar", "/elsewhere/kast"), ionTexts())
        assertTrue("file://$root/app/src" in Files.readString(system.resolve(module)))
        assertFalse(donor in Files.readString(system.resolve(identity)))
        // The installed Host admits no library outside its runtime; the native codec extracts one to a temp file.
        assertFalse(Native.isLoaded(), "relocation loaded the native LZ4 codec")
    }

    @Test
    fun `an uncompressed model moves too`() {
        seed(compressed = false)
        assertTrue(relocateSeededGradleModel(system, canonical) is GradleModelRelocation.Relocated)
        assertEquals("$root/app", ionTexts().first())
    }

    @Test
    fun `a library that the import wrote moves without a change of its content`() {
        seed(compressed = false)
        val library = "kast-projects/a/.idea/kast-libraries/lib-commonMain.klib"
        write(library, donor)
        record(files = listOf(cache, model, module, identity, library))
        assertTrue(relocateSeededGradleModel(system, canonical) is GradleModelRelocation.Relocated)
        assertEquals(donor, Files.readString(system.resolve(library)))
        val elsewhere = "kast-projects/a/.idea/lib-commonMain.klib"
        write(elsewhere, donor)
        record(files = listOf(cache, model, module, identity, elsewhere))
        assertEquals(
            GradleModelRelocation.Rejected(GradleModelRelocationFailure.INVALID_RECORD),
            relocateSeededGradleModel(system, canonical),
        )
    }

    @Test
    fun `each rejection deletes the seeded files and consumes the record`() {
        val cases: List<Pair<GradleModelRelocationFailure, () -> Unit>> =
            listOf(
                GradleModelRelocationFailure.INVALID_RECORD to { record(to = "/another/root") },
                GradleModelRelocationFailure.INVALID_RECORD to
                    {
                        record(files = listOf(cache, model, "../escape.xml"))
                    },
                GradleModelRelocationFailure.INVALID_RECORD to { record(files = listOf(cache, module, identity)) },
                GradleModelRelocationFailure.MISSING_FILE to { Files.delete(system.resolve(module)) },
                GradleModelRelocationFailure.UNREADABLE_MODEL to
                    {
                        Files.write(system.resolve(model), byteArrayOf(0x04, 0x22, 0x4D, 0x18, 0x7F))
                    },
                GradleModelRelocationFailure.NO_TRACKED_INPUTS to { tracker(dirty = true) },
                GradleModelRelocationFailure.INPUTS_ABSENT to { Files.delete(root.resolve("settings.gradle.kts")) },
            )
        for ((failure, damage) in cases) {
            seed(compressed = true)
            damage()
            val listed =
                Json.decodeFromString(
                        GradleModelRelocationRecord.serializer(),
                        Files.readString(GradleModelRelocationRecord.path(system)),
                    )
                    .files
                    .filter { !it.startsWith("..") }
            assertEquals(
                GradleModelRelocation.Rejected(failure),
                relocateSeededGradleModel(system, canonical),
                "$failure",
            )
            assertFalse(Files.exists(GradleModelRelocationRecord.path(system)), "$failure")
            // Only the files the record names are the seed's; nothing else in the system directory is touched.
            for (name in listed) assertFalse(Files.exists(system.resolve(name)), "$failure $name")
            assertTrue(Files.isDirectory(system), "$failure")
        }
    }

    @Test
    fun `no record leaves the system directory alone`() {
        assertEquals(GradleModelRelocation.Absent, relocateSeededGradleModel(system, canonical))
    }

    private fun seed(compressed: Boolean) {
        Files.writeString(root.resolve("settings.gradle.kts"), "")
        write(module, """<module><content url="file://$donor/app/src" /></module>""")
        write(
            identity,
            """<project><component name="PropertiesComponent">{\"root\":\"$donor\"}</component></project>""",
        )
        tracker(dirty = false)
        val ion = ByteArrayOutputStream()
        IonBinaryWriterBuilder.standard().build(ion).use { writer ->
            writer.stepIn(IonType.STRUCT)
            writer.setFieldName("path")
            writer.writeString("$donor/app")
            writer.setFieldName("$donor/app/src")
            writer.writeSymbol("$donor/app/build/lib.jar")
            writer.setFieldName("other")
            writer.writeString("/elsewhere/kast")
            writer.stepOut()
        }
        val bytes =
            if (!compressed) ion.toByteArray()
            else
                ByteArrayOutputStream()
                    .also { output ->
                        LZ4FrameOutputStream(
                                output,
                                LZ4FrameOutputStream.BLOCKSIZE.SIZE_64KB,
                                -1L,
                                LZ4Factory.safeInstance().fastCompressor(),
                                XXHashFactory.safeInstance().hash32(),
                                LZ4FrameOutputStream.FLG.Bits.BLOCK_INDEPENDENCE,
                            )
                            .use { it.write(ion.toByteArray()) }
                    }
                    .toByteArray()
        Files.createDirectories(system.resolve(model).parent)
        Files.write(system.resolve(model), bytes)
        record()
    }

    private fun tracker(dirty: Boolean) {
        val inputs = mapOf("$donor/settings.gradle.kts" to 7L, "/gradle/gradle.properties" to 9L)
        val project = TrackedProject(settingsTracker = TrackedSettings(isDirty = dirty, settingsFiles = inputs))
        val state =
            Json.encodeToString(TrackerState.serializer(), TrackerState(mapOf("GRADLE" to mapOf(donor to project))))
        write(
            cache,
            """<project><component name="ExternalSystemProjectTracker"><![CDATA[$state]]></component></project>""",
        )
    }

    private fun record(to: String = root.toString(), files: List<String> = listOf(cache, model, module, identity)) {
        Files.writeString(
            GradleModelRelocationRecord.path(system),
            Json.encodeToString(
                GradleModelRelocationRecord.serializer(),
                GradleModelRelocationRecord(donor, to, files),
            ),
        )
    }

    private fun write(name: String, text: String) {
        val file = system.resolve(name)
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
    }

    /** The field names and text values of the saved model, in order. */
    private fun ionTexts(): List<String> =
        IonReaderBuilder.standard().build(Files.readAllBytes(system.resolve(model))).use { reader ->
            reader.next()
            reader.stepIn()
            buildList {
                while (reader.next() != null) {
                    if (reader.fieldName.startsWith("/")) add(reader.fieldName)
                    add(reader.stringValue())
                }
            }
                .filter { it.startsWith("/") }
        }
}
