package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.coordinator.DaemonCanonicalRead
import io.github.amichne.kast.coordinator.DaemonChangeAction
import io.github.amichne.kast.coordinator.DaemonOperationCall
import io.github.amichne.kast.coordinator.DaemonOperationProtocol
import io.github.amichne.kast.coordinator.WorkspaceOperationAdmission
import io.github.amichne.kast.coordinator.directOperation
import io.github.amichne.kast.coordinator.workspaceAdmission
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ChangeCleanupRequest
import io.github.amichne.kast.protocol.contract.HostedCompatibilityDocument
import io.github.amichne.kast.protocol.contract.InspectionRunRequest
import io.github.amichne.kast.protocol.contract.InspectionSelectionDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.wire.CanonicalHostedContract
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/** The real local transport carries a profile to the Host. The peer runs no inspection. */
class HostedInspectionExchangeTest {
    private val compatibility =
        HostedCompatibilityDocument(
            ideBuild = "263.1.1",
            kotlinPluginBuild = "263.1.1-IJ",
            hostedPluginVersion = "0.49.0",
            hostedContract = CanonicalHostedContract.document,
        )
    private val selection = InspectionSelectionDocument(text("src"), text("<profile version=\"1.0\"/>"))
    private val run = DaemonOperationCall.Canonical(DaemonCanonicalRead.InspectionRun(InspectionRunRequest(selection)))
    private val cleanup = DaemonOperationCall.Change(DaemonChangeAction.Cleanup(ChangeCleanupRequest(selection)))

    @Test
    fun `an inspection and a cleanup reach the Host under their own names`() {
        for ((call, name) in listOf(run to "INSPECTION_RUN", cleanup to "CHANGE_CLEANUP")) {
            HostedSocketExchangeFixture().exchange(listOf("DESCRIBE", name), compatibility) { client, root, _ ->
                assertInstanceOf(
                    HostExchange.HostRejected::class.java,
                    client.query(root, directOperation(call).proven()),
                )
            }
        }
    }

    @Test
    fun `both prepare the workspace, and only the cleanup is a change`() {
        assertEquals(WorkspaceOperationAdmission.PREPARE, run.workspaceAdmission())
        assertEquals(WorkspaceOperationAdmission.PREPARE, cleanup.workspaceAdmission())
        assertInstanceOf(HostOperation.Read::class.java, directOperation(run).proven())
        assertInstanceOf(HostOperation.Cleanup::class.java, directOperation(cleanup).proven())
    }

    @Test
    fun `the daemon keeps each request unchanged`() {
        val json = DaemonOperationProtocol.json
        val read = DaemonCanonicalRead.serializer()
        val change = DaemonChangeAction.serializer()
        assertEquals(run.read, json.decodeFromString(read, json.encodeToString(read, run.read)))
        assertEquals(cleanup.action, json.decodeFromString(change, json.encodeToString(change, cleanup.action)))
    }

    private fun text(raw: String) = ProtocolText.parse(raw).proven()

    private fun <Value> Refinement<Value, *>.proven(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("The fixture is invalid: $failure")
        }
}
