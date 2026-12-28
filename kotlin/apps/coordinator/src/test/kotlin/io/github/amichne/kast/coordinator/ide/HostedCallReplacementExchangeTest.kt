package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.coordinator.DaemonCanonicalRead
import io.github.amichne.kast.coordinator.DaemonOperationCall
import io.github.amichne.kast.coordinator.directOperation
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CallArgumentDocument
import io.github.amichne.kast.protocol.contract.CallArgumentValueDocument
import io.github.amichne.kast.protocol.contract.CallReplacementPlanRequest
import io.github.amichne.kast.protocol.contract.CallReplacementRecipeDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.HostedCompatibilityDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.RuleWaiverTerms
import io.github.amichne.kast.protocol.contract.WaivedCallDocument
import io.github.amichne.kast.protocol.wire.CanonicalHostedContract
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/** The real local transport carries a recipe to the Host as its own operation. The peer reads no Kotlin. */
class HostedCallReplacementExchangeTest {
    private val compatibility =
        HostedCompatibilityDocument(
            ideBuild = "263.1.1",
            kotlinPluginBuild = "263.1.1-IJ",
            hostedPluginVersion = "0.49.0",
            hostedContract = CanonicalHostedContract.document,
        )

    @Test
    fun `a recipe reaches the Host under the name of the plan operation`() {
        val request =
            CallReplacementPlanRequest(
                recipe =
                    CallReplacementRecipeDocument(
                        old = key("v1:function:legacy.legacyFetch:(kotlin.String)"),
                        new = key("v1:function:api.fetch:(kotlin.String)"),
                        conditions = list(),
                        arguments =
                            list(CallArgumentDocument(text("key"), CallArgumentValueDocument.Argument(text("id")))),
                    ),
                waived =
                    list(
                        WaivedCallDocument(
                            text("candidate:v5:A"),
                            RuleWaiverTerms("team-orders", "Needs a batch.", "2027-03-31"),
                        )
                    ),
            )
        val operation =
            directOperation(DaemonOperationCall.Canonical(DaemonCanonicalRead.CallReplacementPlan(request))).proven()

        HostedSocketExchangeFixture().exchange(listOf("DESCRIBE", "CALL_REPLACEMENT_PLAN"), compatibility) {
            client,
            root,
            _ ->
            assertInstanceOf(HostExchange.HostRejected::class.java, client.query(root, operation))
        }
    }

    private fun key(raw: String) = DeclarationKeyDocument.parse(raw).proven()

    private fun text(raw: String) = ProtocolText.parse(raw).proven()

    private fun <Value> list(vararg values: Value) = BoundedProtocolList.create(values.toList()).proven()

    private fun <Value> Refinement<Value, *>.proven(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("The fixture is invalid: $failure")
        }
}
