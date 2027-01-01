package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class WorkspaceIndexSavedImportTest {
    @Test
    fun `a producer publishes the model that the policy asks for and no secret`() {
        val index =
            WorkspaceIndexManifest(
                storage = IndexStorage(ContainerPlatform.LINUX_X64, "263.8311.190", "a".repeat(64)),
                storeRoot = "/root/store",
                gradleHome = "/root/store/shared/gradle",
                donor = "d".repeat(64),
                hostLifetime = "lifetime",
                project = IndexProject("/work/project", "e".repeat(64)),
                buildInputs = "c".repeat(64),
            )
        fun refusal(manifest: WorkspaceIndexManifest, asked: Boolean): IndexModelDefect? =
            when (val published = publishedModel(manifest.indexModel(), asked)) {
                is Refinement.Rejected -> published.failure
                is Refinement.Refined -> null
            }
        val portable = index.copy(model = ArchivedModel.PORTABLE)
        assertEquals(null, refusal(portable, asked = true))
        assertEquals(IndexModelDefect.HOLDS_A_GRADLE_MODEL, refusal(portable, asked = false))
        assertEquals(null, refusal(index.copy(project = null, buildInputs = null), asked = false))
        assertEquals(
            IndexModelDefect.HOLDS_NO_GRADLE_MODEL,
            refusal(index.copy(project = null, buildInputs = null), asked = true),
        )
        val unknown = IndexModelDefect.IMPORTED_CHECKOUT_UNKNOWN
        assertEquals(unknown, refusal(index, asked = true))
        assertEquals(unknown, refusal(index.copy(model = ArchivedModel.CHECKOUT_UNKNOWN), asked = true))
        assertEquals(
            IndexModelDefect.REPOSITORY_ADDRESS_WITH_CREDENTIAL,
            refusal(index.copy(model = ArchivedModel.HOLDS_REPOSITORY_CREDENTIALS), asked = true),
        )
        assertEquals(
            IndexModelDefect.IDE_RUN_CONFIGURATIONS,
            refusal(index.copy(model = ArchivedModel.HOLDS_RUN_CONFIGURATIONS), asked = true),
        )
    }
}
