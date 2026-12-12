package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CallbackEffectPackDigest
import io.github.amichne.kast.protocol.contract.CallbackEffectPackIdDocument
import io.github.amichne.kast.protocol.contract.CallbackEffectPackVersionDocument
import io.github.amichne.kast.protocol.contract.CallbackEffectRuleIdDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackInvocationScanDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The `DECLARED_INVOKER` binding names its rule, the callable it ruled, and the member that runs the callback. */
class QueryCallbackDeclaredInvokerWireTest {
    private val fixture = QueryCallbackRefinementWireFixture()

    @Test
    fun `a declared invoker encodes its rule, target and invoker`() {
        val wire = observation()
        fixture.assertAdmitted(wire)
        val raw = wireJson.encodeToJsonElement(QueryCallbackObservationWireDocument.serializer(), wire).jsonObject
        val binding = raw.getValue("flow").jsonObject.getValue("binding").jsonObject
        assertEquals(
            setOf("type", "basis", "occurrence", "owner", "target", "position", "rule", "invoker"),
            binding.keys,
        )
        assertEquals("DECLARED_INVOKER", binding.getValue("type").jsonPrimitive.content)
        assertEquals(0, binding.getValue("position").jsonPrimitive.content.toInt())
        val rule = binding.getValue("rule").jsonObject
        assertEquals(setOf("pack", "version", "sha256", "rule"), rule.keys)
        assertEquals("steps.step", rule.getValue("rule").jsonPrimitive.content)
        assertEquals("Steps.kt", binding.getValue("target").jsonObject.getValue("file").jsonPrimitive.content)
        assertEquals(
            "jar:///steps.jar!/steps/Steps.class",
            binding.getValue("invoker").jsonObject.getValue("file").jsonPrimitive.content,
        )
    }

    @Test
    fun `caller membership admits only the declared invoker site`() {
        val wire = observation("Steps.kt")
        val projection = wire.resultProjection as QueryCallbackResultProjectionWireDocument.Admitted
        fun callers(site: RelationOccurrenceWireDocument) =
            wire.copy(
                relation = RelationKindDocument.CALLERS,
                resultProjection =
                    projection.copy(
                        relation = RelationKindDocument.CALLERS,
                        site = QueryCallbackResultSiteWireDocument.Occurrence(site),
                    ),
            )
        fixture.assertAdmitted(callers(fixture.occurrence("Steps.kt", 40, 60)))
        fixture.assertRejected(callers(wire.occurrence))
        fixture.assertRejected(callers(fixture.occurrence("Other.kt", 40, 60)))
        fixture.assertRejected(callers(fixture.occurrence("Steps.kt", 41, 60)))
    }

    @Test
    fun `a declared invoker keeps its rule only when the compiler contradicts it`() {
        val wire = observation()
        val flow = fixture.flow(wire)
        val binding = flow.binding as QueryCallbackBindingWireDocument.DeclaredInvoker
        fixture.assertAdmitted(
            wire.copy(
                flow =
                    flow.copy(
                        obligations = listOf(QueryCallbackFlowCauseDocument.PACK_RULE_CONTRADICTED),
                        scan = QueryCallbackInvocationScanDocument.INCOMPLETE,
                    )
            )
        )
        val sourceInvocations = fixture.flow(fixture.base()).invocations
        for (wrong in
            listOf(
                flow.copy(
                    obligations = listOf(QueryCallbackFlowCauseDocument.STORED_CALLBACK),
                    scan = QueryCallbackInvocationScanDocument.INCOMPLETE,
                ),
                flow.copy(obligations = listOf(QueryCallbackFlowCauseDocument.NESTED_CALLBACK_EXECUTION)),
                flow.copy(scan = QueryCallbackInvocationScanDocument.NOT_APPLICABLE),
                flow.copy(invocations = sourceInvocations),
                flow.copy(binding = binding.copy(position = 1)),
                flow.copy(binding = binding.copy(occurrence = fixture.occurrence("Seed.kt", 8, 20))),
            )) fixture.assertRejected(wire.copy(flow = wrong))
    }

    private fun observation(
        invokerFile: String = "jar:///steps.jar!/steps/Steps.class"
    ): QueryCallbackObservationWireDocument {
        val wire = fixture.base()
        val flow = fixture.flow(wire)
        val initial = flow.binding as QueryCallbackBindingWireDocument.Bound
        val owner = (initial.invocationOwner as QueryCallbackBodyWireDocument.Named).callable
        val target =
            QueryCallbackWireFixture()
                .callable("Steps.kt", 0, 30, "steps.Steps.step", listOf("kotlin.Function0<kotlin.Unit>"))
                .callbackWire()
        val invoker =
            QueryCallbackWireFixture().callable(invokerFile, 40, 60, "steps.Steps.run", emptyList()).callbackWire()
        val rule =
            QueryCallbackEffectRuleReferenceDocument(
                pack = refined(CallbackEffectPackIdDocument.parse("acme-steps")),
                version = refined(CallbackEffectPackVersionDocument.parse(1)),
                sha256 = refined(CallbackEffectPackDigest.parse("c".repeat(64))),
                rule = refined(CallbackEffectRuleIdDocument.parse("steps.step")),
            )
        return wire.copy(
            flow =
                flow.copy(
                    binding =
                        QueryCallbackBindingWireDocument.DeclaredInvoker(
                            flow.basis,
                            initial.invocationOccurrence,
                            owner,
                            target.compilerTarget,
                            0,
                            rule,
                            invoker.compilerTarget,
                        ),
                    invocations = emptyList(),
                    obligations = emptyList(),
                    scan = QueryCallbackInvocationScanDocument.EXHAUSTIVE,
                )
        )
    }

    private fun <Value> refined(refinement: Refinement<Value, *>): Value = (refinement as Refinement.Refined).value
}
