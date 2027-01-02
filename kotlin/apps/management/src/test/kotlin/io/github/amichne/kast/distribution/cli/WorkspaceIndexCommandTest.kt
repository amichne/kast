package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WorkspaceIndexCommandTest {
    @Test
    fun `index export and import select a file and one workspace`() {
        assertEquals(
            ManagementParsing.Selected(
                ManagementCommand.IndexExport(Path.of("index.zip"), IndexWorkspace.Current, json = false)
            ),
            parseManagementCommand(listOf("index", "export", "--output", "index.zip")),
        )
        assertEquals(
            ManagementParsing.Selected(
                ManagementCommand.IndexImport(
                    Path.of("/tmp/index.zip"),
                    IndexWorkspace.Explicit(Path.of("/repo")),
                    true,
                )
            ),
            parseManagementCommand(
                listOf("index", "import", "--input", "/tmp/index.zip", "--workspace", "/repo", "--json")
            ),
        )
        for (rejected in
            listOf(
                listOf("index", "export"),
                listOf("index", "import"),
                listOf("index", "export", "--output", "a.zip", "--all"),
            )) {
            assertTrue((parseManagementCommand(rejected) as ManagementParsing.Print).error, rejected.toString())
        }
        val help = parseManagementCommand(listOf("index", "--help")) as ManagementParsing.Print
        assertFalse(help.error)
        assertTrue("export" in help.text && "import" in help.text, help.text)
    }

    @Test
    fun `project export requires an explicit opt in`() {
        val command = listOf("index", "export", "--output", "index.zip")
        assertEquals(
            ManagementParsing.Selected(
                ManagementCommand.IndexExport(
                    output = Path.of("index.zip"),
                    workspace = IndexWorkspace.Current,
                    json = false,
                    terms = IndexExportTerms(WorkspaceSeedScope.WORKSPACE),
                )
            ),
            parseManagementCommand(command + "--include-project"),
        )
        assertEquals(
            ManagementParsing.Selected(
                ManagementCommand.IndexExport(
                    output = Path.of("index.zip"),
                    workspace = IndexWorkspace.Current,
                    json = false,
                    terms =
                        IndexExportTerms(
                            times = ExportedLibraryTimes.OfContent(listOf("wrapper/dists", "caches/modules-2"))
                        ),
                )
            ),
            parseManagementCommand(
                command + listOf("--content-times", "wrapper/dists", "--content-times", "caches/modules-2")
            ),
        )
    }

    @Test
    fun `a version two project binds to its donor without relocation evidence`() {
        val root = Path.of("/workspace/project")
        val storage = IndexStorage(ContainerPlatform.LINUX_X64, "263.1", "a".repeat(64))
        val project = IndexProject(root.toString(), "c".repeat(64))
        val manifest =
            WorkspaceIndexManifest(
                storage,
                "/s",
                "/g",
                ContainerId.forWorkspace(root).text,
                LIFETIME,
                project = project,
            )
        val fields = encoded(WorkspaceIndexExport.Exported(manifest, "/out.zip"))
        assertEquals("2", fields["manifest.schemaVersion"])
        assertEquals("/workspace/project", fields["manifest.project.root"])
        assertEquals("c".repeat(64), fields["manifest.project.sha256"])
        assertFalse("manifest.buildInputs" in fields)
        for (invalid in
            listOf(
                manifest.copy(schemaVersion = 1),
                manifest.copy(schemaVersion = 3),
                manifest.copy(project = null),
                manifest.copy(project = project.copy(root = "/workspace/../project")),
                manifest.copy(project = project.copy(sha256 = "invalid")),
            )) assertEquals(Refinement.Rejected(IndexArtifactDefect.MANIFEST_INVALID), admitIndexManifest(invalid))
    }

    @Test
    fun `only version three carries a build digest and it requires an identified project`() {
        val root = Path.of("/workspace/project")
        val manifest =
            WorkspaceIndexManifest(
                IndexStorage(ContainerPlatform.LINUX_X64, "263.1", "a".repeat(64)),
                "/s",
                "/g",
                ContainerId.forWorkspace(root).text,
                LIFETIME,
                project = IndexProject(root.toString(), "c".repeat(64)),
                buildInputs = "d".repeat(64),
            )
        val fields = encoded(WorkspaceIndexExport.Exported(manifest, "/out.zip"))
        assertEquals("3", fields["manifest.schemaVersion"])
        assertEquals("/workspace/project", fields["manifest.project.root"])
        assertEquals("d".repeat(64), fields["manifest.buildInputs"])
        for (invalid in
            listOf(
                manifest.copy(schemaVersion = 1, project = null),
                manifest.copy(schemaVersion = 2),
                manifest.copy(schemaVersion = 4),
                manifest.copy(project = null),
                manifest.copy(donor = "b".repeat(64)),
                manifest.copy(buildInputs = null),
                manifest.copy(buildInputs = "invalid"),
            )) assertEquals(Refinement.Rejected(IndexArtifactDefect.MANIFEST_INVALID), admitIndexManifest(invalid))
    }

    @Test
    fun `index outcomes encode their closed variants`() {
        val platform = (ContainerPlatform.current() as Refinement.Refined).value
        val storage = IndexStorage(platform, "263.1", "a".repeat(64))
        val manifest = WorkspaceIndexManifest(storage, "/s", "/s/shared/gradle", "b".repeat(64), LIFETIME)
        fun storageFields(prefix: String) =
            mapOf(
                "$prefix.platform" to platform.publicName,
                "$prefix.platformBuild" to "263.1",
                "$prefix.distributionSha256" to "a".repeat(64),
            )
        val cases =
            listOf(
                encoded(WorkspaceIndexExport.Exported(manifest, "/out/index.zip")) to
                    mapOf(
                        "type" to "EXPORTED",
                        "manifest.storeRoot" to "/s",
                        "manifest.gradleHome" to "/s/shared/gradle",
                        "manifest.donor" to "b".repeat(64),
                        "manifest.hostLifetime" to LIFETIME,
                        "manifest.kind" to "KAST_WORKSPACE_INDEX",
                        "manifest.schemaVersion" to "1",
                        "artifact" to "/out/index.zip",
                    ) + storageFields("manifest.storage"),
                encoded(WorkspaceIndexExport.Rejected(IndexExportFailure.RecordsUnavailable)) to
                    mapOf("type" to "REJECTED", "failure.type" to "RECORDS_UNAVAILABLE"),
                encoded(WorkspaceIndexExport.Rejected(IndexExportFailure.HostRunning)) to
                    mapOf("type" to "REJECTED", "failure.type" to "HOST_RUNNING"),
                encoded(
                    WorkspaceIndexExport.Rejected(IndexExportFailure.NotSettled(ContainerFailure.INVALID_RECORD))
                ) to
                    mapOf("type" to "REJECTED", "failure.type" to "NOT_SETTLED", "failure.failure" to "INVALID_RECORD"),
                encoded(WorkspaceIndexImport.Installed("b".repeat(64))) to
                    mapOf("type" to "INSTALLED", "donor" to "b".repeat(64)),
                encoded(
                    WorkspaceIndexImport.Mismatched(
                        listOf(IndexMismatch.Storage(storage, storage), IndexMismatch.GradleHome("/a", "/b"))
                    )
                ) to
                    mapOf(
                        "type" to "MISMATCHED",
                        "mismatches.0.type" to "STORAGE",
                        "mismatches.1.type" to "GRADLE_HOME",
                        "mismatches.1.artifact" to "/a",
                        "mismatches.1.local" to "/b",
                    ) + storageFields("mismatches.0.artifact") + storageFields("mismatches.0.local"),
                encoded(WorkspaceIndexImport.NotFound("/absent.zip")) to
                    mapOf("type" to "NOT_FOUND", "input" to "/absent.zip"),
                encoded(WorkspaceIndexImport.Busy) to mapOf("type" to "BUSY"),
                encoded(WorkspaceIndexImport.Defective(IndexArtifactDefect.ENTRY_REJECTED)) to
                    mapOf("type" to "DEFECTIVE", "defect" to "ENTRY_REJECTED"),
                encoded(WorkspaceIndexImport.StoreRejected(ContainerFailure.FILESYSTEM_UNAVAILABLE)) to
                    mapOf("type" to "STORE_REJECTED", "failure" to "FILESYSTEM_UNAVAILABLE"),
            )
        for ((actual, expected) in cases) assertEquals(expected, actual)
    }
}

private const val LIFETIME = "123e4567-e89b-12d3-a456-426614174000"

private fun encoded(outcome: WorkspaceIndexExport): Map<String, String> =
    leaves(Json.parseToJsonElement(managementJson.encodeToString<WorkspaceIndexExport>(outcome)))

private fun encoded(outcome: WorkspaceIndexImport): Map<String, String> =
    leaves(Json.parseToJsonElement(managementJson.encodeToString<WorkspaceIndexImport>(outcome)))

/** Every primitive in an encoded document, keyed by its dotted path; array items are keyed by index. */
private fun leaves(element: JsonElement, path: String = ""): Map<String, String> =
    when (element) {
        is JsonObject -> element.entries.flatMap { (key, value) -> leaves(value, join(path, key)).entries }
        is JsonArray -> element.withIndex().flatMap { (index, value) -> leaves(value, join(path, "$index")).entries }
        is JsonPrimitive -> listOf(java.util.AbstractMap.SimpleEntry(path, element.content))
    }.associate { it.key to it.value }

private fun join(path: String, key: String) = if (path.isEmpty()) key else "$path.$key"
