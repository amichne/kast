package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.cli.BaselineFixture.MANIFEST
import io.github.amichne.kast.distribution.cli.BaselineFixture.WITH_BUILD_CACHE
import io.github.amichne.kast.distribution.contract.baseline.BaselineBlob
import io.github.amichne.kast.distribution.contract.baseline.BaselineComponentKind
import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.encodeToString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** An older Kast must find a manifest that it cannot use unsupported, and only a broken one damaged. */
class WorkspaceBaselineManifestTest {
    @Test
    fun `a published manifest of version 1 is valid and holds nothing of version 2`() {
        val published = checkNotNull(javaClass.getResource("/management/workspace-baseline-v1.json")).readText()
        assertEquals(null, defect(published))
        val first = managementJson.decodeFromString<WorkspaceBaselineManifest>(published)
        val jdks = MANIFEST.blobs.single { it.kind == BaselineComponentKind.GRADLE_JDKS }
        val mixed =
            listOf(
                first.copy(blobs = first.blobs + jdks),
                first.copy(producer = MANIFEST.producer),
                first.copy(schemaVersion = WorkspaceBaselineManifest.VERSION),
            )
        for (manifest in mixed) {
            assertEquals(BaselineDefect.MANIFEST_INVALID, defect(managementJson.encodeToString(manifest)))
        }
    }

    /** An older Kast cannot compare the checkout, so it must not read such a baseline. */
    @Test
    fun `only a baseline with a Gradle model has version 3`() {
        val document = managementJson.encodeToString(MANIFEST)
        assertTrue("\"schemaVersion\":2" in document && "gradleModel" !in document, document)
        val model = MANIFEST.copy(gradleModel = true)
        assertEquals(BaselineDefect.MANIFEST_INVALID, defect(managementJson.encodeToString(model)))
        val third = model.copy(schemaVersion = WorkspaceBaselineManifest.version(gradleModel = true, MANIFEST.blobs))
        assertTrue("\"schemaVersion\":3" in managementJson.encodeToString(third))
        assertEquals(null, defect(managementJson.encodeToString(third)))
        assertEquals(
            BaselineDefect.MANIFEST_INVALID,
            defect(managementJson.encodeToString(third.copy(gradleModel = false))),
        )
    }

    /** An older Kast does not know the component, and would call the whole baseline damaged. */
    @Test
    fun `a baseline with the build cache has version 4`() {
        for (gradleModel in listOf(false, true)) {
            val version = WorkspaceBaselineManifest.version(gradleModel, WITH_BUILD_CACHE.blobs)
            assertEquals(WorkspaceBaselineManifest.BUILD_CACHE_VERSION, version)
            val fourth = WITH_BUILD_CACHE.copy(gradleModel = gradleModel, schemaVersion = version)
            assertEquals(null, defect(managementJson.encodeToString(fourth)))
            val older = WorkspaceBaselineManifest.OLDEST_VERSION..WorkspaceBaselineManifest.MODEL_VERSION
            val mixed = older.map { fourth.copy(schemaVersion = it) } + fourth.copy(blobs = MANIFEST.blobs)
            for (manifest in mixed) {
                assertEquals(BaselineDefect.MANIFEST_INVALID, defect(managementJson.encodeToString(manifest)))
            }
        }
    }

    @Test
    fun `a later version is unsupported and each damaged fact is invalid`() {
        val document = managementJson.encodeToString(MANIFEST)
        assertEquals(
            BaselineDefect.UNSUPPORTED_VERSION,
            defect(document.replace("\"schemaVersion\":2", "\"schemaVersion\":5,\"later\":true")),
        )
        val damaged =
            mapOf(
                "not JSON" to "{",
                "another kind" to document.replace("KAST_WORKSPACE_BASELINE", "OTHER"),
                "an unknown field" to document.replaceFirst("{", "{\"later\":true,"),
                "an unknown component" to document.replace("GRADLE_MODULES", "GRADLE_SECRETS"),
                "a relative store" to document.replace("\"storeRoot\":\"/root", "\"storeRoot\":\"root"),
                "a parent in the store" to document.replace("\"storeRoot\":\"/root", "\"storeRoot\":\"/root/.."),
                "a version that the URL denies" to document.replace("\"version\":\"9.9.4\"", "\"version\":\"9.9.3\""),
                "no component" to managementJson.encodeToString(MANIFEST.copy(blobs = emptyList())),
                "a repeated component" to
                    managementJson.encodeToString(MANIFEST.copy(blobs = MANIFEST.blobs + MANIFEST.blobs.first())),
                "a short digest" to changedBlob { it.copy(digest = "sha256:ab") },
                "a negative size" to changedBlob { it.copy(bytes = -1) },
                "a line break in the source" to
                    managementJson.encodeToString(
                        MANIFEST.copy(source = MANIFEST.source.copy(repository = "https://x\nDecision: reuse"))
                    ),
                "an escape code in the platform build" to
                    managementJson.encodeToString(
                        MANIFEST.copy(storage = MANIFEST.storage.copy(platformBuild = "263\u001b[2K"))
                    ),
                "no entries" to changedBlob { it.copy(entries = 0) },
            )
        for ((name, text) in damaged) assertEquals(BaselineDefect.MANIFEST_INVALID, defect(text), name)
    }

    private fun changedBlob(change: (BaselineBlob) -> BaselineBlob): String =
        managementJson.encodeToString(
            MANIFEST.copy(blobs = listOf(change(MANIFEST.blobs.first())) + MANIFEST.blobs.drop(1))
        )

    private fun defect(document: String): BaselineDefect? =
        when (val admitted = admitBaseline(document)) {
            is Refinement.Rejected -> admitted.failure
            is Refinement.Refined -> null
        }
}
