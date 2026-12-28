package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.ExecutionAllowance
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.RequestedExecutionBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CallArgumentDocument
import io.github.amichne.kast.protocol.contract.CallArgumentValueDocument
import io.github.amichne.kast.protocol.contract.CallReplacementPlanRequest
import io.github.amichne.kast.protocol.contract.CallReplacementRecipeDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.MAX_PROTOCOL_ITEMS
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.RuleWaiverTerms
import io.github.amichne.kast.protocol.contract.WaivedCallDocument
import io.github.amichne.kast.protocol.wire.CanonicalOperationWireBindings
import io.github.amichne.kast.protocol.wire.WireEncoding
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/** The Host reads the recipe that the client sent, and asks for the whole selection. */
class HostedCallReplacementRequestTest {
    private val request =
        CallReplacementPlanRequest(
            recipe =
                CallReplacementRecipeDocument(
                    old = key("v1:function:legacy.legacyFetch:(kotlin.String)"),
                    new = key("v1:function:api.fetch:(kotlin.String)"),
                    conditions = list(),
                    arguments = list(CallArgumentDocument(text("key"), CallArgumentValueDocument.Argument(text("id")))),
                ),
            waived =
                list(
                    WaivedCallDocument(
                        text("candidate:v5:A"),
                        RuleWaiverTerms("team-orders", "Needs a batch.", "2027-03-31"),
                    )
                ),
        )

    @Test
    fun `an encoded recipe reaches the Host unchanged`() {
        val admitted = decode(encoded())
        assertEquals(request, admitted.request)
        assertEquals("/workspace", admitted.root.value)
    }

    /** A bounded budget could end the search early, and then no plan exists. */
    @Test
    fun `the search takes as many uses as one answer can hold`() {
        val requested =
            assertInstanceOf(
                RequestedExecutionBudget.RunnerControlled::class.java,
                decode(encoded()).executionBudget().requested,
            )
        assertEquals(ExecutionAllowance.Requested(ResultLimit.parse(MAX_PROTOCOL_ITEMS).proven()), requested.results)
    }

    @Test
    fun `a recipe with an unknown field is not a Host request`() {
        val document = encoded().replaceFirst("\"old\":", "\"limit\":1,\"old\":")
        assertEquals(
            Refinement.Rejected(HostedEndpointFailure.INVALID_REQUEST),
            HostedRequests.decode(frame(document)),
        )
    }

    private fun decode(document: String): HostedRequest.PlanCallReplacement =
        assertInstanceOf(HostedRequest.PlanCallReplacement::class.java, HostedRequests.decode(frame(document)).proven())

    private fun encoded(): String =
        assertInstanceOf(
                WireEncoding.Encoded::class.java,
                CanonicalOperationWireBindings.callReplacementPlan.encodeRequest(request),
            )
            .document

    private fun frame(document: String) =
        Json.encodeToString(
            HostedPlanFrame.serializer(),
            HostedPlanFrame("CALL_REPLACEMENT_PLAN", document, "/workspace"),
        )

    private fun key(raw: String) = DeclarationKeyDocument.parse(raw).proven()

    private fun text(raw: String) = ProtocolText.parse(raw).proven()

    private fun <Value> list(vararg values: Value) = BoundedProtocolList.create(values.toList()).proven()

    private fun <Value> Refinement<Value, *>.proven(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("The fixture is invalid: $failure")
        }
}

@Serializable private data class HostedPlanFrame(val type: String, val document: String, val root: String)
