package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.RequestedExecutionBudget
import io.github.amichne.kast.protocol.contract.ChangeCleanupRequest
import io.github.amichne.kast.protocol.contract.InspectionRunRequest
import io.github.amichne.kast.protocol.contract.InspectionSelectionDocument
import io.github.amichne.kast.protocol.wire.CanonicalOperationWireBindings
import io.github.amichne.kast.protocol.wire.WireEncoding
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The Host reads one selection for both operations, and only the cleanup is a change. */
class HostedInspectionRequestTest {
    private val selection =
        InspectionSelectionDocument(hostedProtocolText("src/main"), hostedProtocolText("<profile version=\"1.0\"/>"))

    @Test
    fun `an inspection is a read of the whole selection`() {
        val request = InspectionRunRequest(selection)
        val decoded =
            assertInstanceOf(
                HostedRequest.Inspect::class.java,
                decode("INSPECTION_RUN", CanonicalOperationWireBindings.inspectionRun.encodeRequest(request)),
            )
        assertEquals(request, decoded.request)
        assertInstanceOf(
            RequestedExecutionBudget.RunnerControlled::class.java,
            decoded.executionBudget().requested,
        )
        assertTrue("INSPECTION_RUN" in HostedReadCapabilities.operations)
    }

    @Test
    fun `a cleanup is a change and no read capability`() {
        val request = ChangeCleanupRequest(selection)
        val decoded =
            assertInstanceOf(
                HostedRequest.CleanUp::class.java,
                decode("CHANGE_CLEANUP", CanonicalOperationWireBindings.changeCleanup.encodeRequest(request)),
            )
        assertEquals(request, decoded.request)
        assertFalse("CHANGE_CLEANUP" in HostedReadCapabilities.operations)
    }

    private fun decode(type: String, encoding: WireEncoding): HostedRequest {
        val document = assertInstanceOf(WireEncoding.Encoded::class.java, encoding).document
        val frame = InspectionFrame(type = type, document = document, root = "/workspace")
        return when (val decoded = HostedRequests.decode(Json.encodeToString(InspectionFrame.serializer(), frame))) {
            is Refinement.Refined -> decoded.value
            is Refinement.Rejected -> error("The fixture is invalid: ${decoded.failure}")
        }
    }
}

@Serializable private data class InspectionFrame(val type: String, val document: String, val root: String)
