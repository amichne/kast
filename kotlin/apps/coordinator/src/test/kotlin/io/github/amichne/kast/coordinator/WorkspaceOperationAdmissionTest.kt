package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.query.PublicToolContract
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class WorkspaceOperationAdmissionTest {
    @Test
    fun `each start of a query selects the Hosts that can answer it`() {
        assertAdmission(
            WorkspaceOperationAdmission.PREPARE,
            listOf("runByName", "containingDeclaration", "scopedTextWord"),
        )
        assertAdmission(
            WorkspaceOperationAdmission.RUNNING_HOST,
            listOf("directCallers", "readSourceExactSymbol"),
        )
        assertAdmission(
            WorkspaceOperationAdmission.EXISTING_AUTHORITY,
            listOf(
                "readCallbackSource",
                "enclosingOccurrenceSource",
                "readRetained",
                "resumeQuery",
                "intersectRetained",
                "representationImpact",
            ),
        )
    }

    private fun assertAdmission(expected: WorkspaceOperationAdmission, names: List<String>) {
        val examples = PublicToolContract.examples(PublicToolIdentity.QUERY_SYMBOLS).examples
        for (name in names) {
            val admitted =
                (PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, examples.getValue(name).value)
                        as Refinement.Refined)
                    .value
            assertEquals(expected, DaemonOperationCall.PublicTool(admitted).workspaceAdmission(), name)
        }
    }
}
