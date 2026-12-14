package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CallbackEffectPackDigest
import io.github.amichne.kast.protocol.contract.CallbackEffectPackIdDocument
import io.github.amichne.kast.protocol.contract.CallbackEffectPackVersionDocument
import io.github.amichne.kast.protocol.contract.CallbackEffectRuleIdDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackDependencyContractProvenanceDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackDependencyInvocationKindDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackInvocationScanDocument
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class QueryCallbackDependencyContractWireTest {
    private val fixture = QueryCallbackRefinementWireFixture()

    @Test
    fun `wire invocation kinds preserve all four declared Kotlin effects`() {
        assertEquals(
            setOf("EXACTLY_ONCE", "AT_MOST_ONCE", "AT_LEAST_ONCE", "UNKNOWN"),
            (QueryCallbackDependencyInvocationKindDocument.entries -
                    QueryCallbackDependencyInvocationKindDocument.ZERO_OR_MORE)
                .map { it.name }
                .toSet(),
        )
        for (kind in
            QueryCallbackDependencyInvocationKindDocument.entries -
                QueryCallbackDependencyInvocationKindDocument.ZERO_OR_MORE) {
            val wire = observation()
            val flow = fixture.flow(wire)
            val binding = flow.binding as QueryCallbackBindingWireDocument.DependencyContract
            val changed = wire.copy(flow = flow.copy(binding = binding.copy(invocationKind = kind)))
            fixture.assertAdmitted(changed)
            val raw = wireJson.encodeToJsonElement(QueryCallbackObservationWireDocument.serializer(), changed)
            assertEquals(
                kind.name,
                raw.jsonObject
                    .getValue("flow")
                    .jsonObject
                    .getValue("binding")
                    .jsonObject
                    .getValue("invocation_kind")
                    .jsonPrimitive
                    .content,
            )
        }
    }

    @Test
    fun `absence of a declared effect cannot acquire declared provenance`() {
        val wire = observation()
        val flow = fixture.flow(wire)
        val binding = flow.binding as QueryCallbackBindingWireDocument.DependencyContract
        fixture.assertRejected(
            wire.copy(
                flow =
                    flow.copy(
                        binding =
                            binding.copy(invocationKind = QueryCallbackDependencyInvocationKindDocument.ZERO_OR_MORE)
                    )
            )
        )
        fixture.assertRejected(
            wire.copy(
                flow =
                    flow.copy(
                        binding =
                            binding.copy(
                                provenance =
                                    QueryCallbackDependencyContractProvenanceDocument
                                        .REVIEWED_KOTLIN_2_4_10_INT_ARRAY_FOR_EACH
                            )
                    )
            )
        )
    }

    /** The inline modifier states no count, so the parameter is admitted only as zero or more, and encoded as such. */
    @Test
    fun `an inline parameter is admitted only without a declared count`() {
        val wire = observation()
        val flow = fixture.flow(wire)
        val binding = flow.binding as QueryCallbackBindingWireDocument.DependencyContract
        val inline =
            binding.copy(provenance = QueryCallbackDependencyContractProvenanceDocument.KOTLIN_INLINE_PARAMETER)
        for (kind in
            QueryCallbackDependencyInvocationKindDocument.entries -
                QueryCallbackDependencyInvocationKindDocument.ZERO_OR_MORE) fixture.assertRejected(
            wire.copy(flow = flow.copy(binding = inline.copy(invocationKind = kind)))
        )
        val admitted =
            wire.copy(
                flow =
                    flow.copy(
                        binding =
                            inline.copy(invocationKind = QueryCallbackDependencyInvocationKindDocument.ZERO_OR_MORE)
                    )
            )
        fixture.assertAdmitted(admitted)
        val raw =
            wireJson
                .encodeToJsonElement(QueryCallbackObservationWireDocument.serializer(), admitted)
                .jsonObject
                .getValue("flow")
                .jsonObject
                .getValue("binding")
                .jsonObject
        assertEquals("KOTLIN_INLINE_PARAMETER", raw.getValue("provenance").jsonPrimitive.content)
        assertEquals("ZERO_OR_MORE", raw.getValue("invocation_kind").jsonPrimitive.content)
    }

    @Test
    fun `declared contract encodes exact provenance class digest and formal position`() {
        val wire = observation()
        fixture.assertAdmitted(wire)
        val raw = wireJson.encodeToJsonElement(QueryCallbackObservationWireDocument.serializer(), wire).jsonObject
        val binding = raw.getValue("flow").jsonObject.getValue("binding").jsonObject
        assertEquals(
            setOf(
                "type",
                "basis",
                "occurrence",
                "owner",
                "target",
                "position",
                "class_digest",
                "provenance",
                "invocation_kind",
            ),
            binding.keys,
        )
        assertEquals("DEPENDENCY_CONTRACT", binding.getValue("type").jsonPrimitive.content)
        assertEquals("KOTLIN_BINARY_CONTRACT", binding.getValue("provenance").jsonPrimitive.content)
        assertEquals("EXACTLY_ONCE", binding.getValue("invocation_kind").jsonPrimitive.content)
        assertEquals("a".repeat(64), binding.getValue("class_digest").jsonPrimitive.content)
        assertEquals(0, binding.getValue("position").jsonPrimitive.content.toInt())
        assertEquals(
            "jar:///stdlib.jar!/kotlin/StandardKt.class",
            binding.getValue("target").jsonObject.getValue("file").jsonPrimitive.content,
        )
    }

    @Test
    fun `contract projection rejects invented body invocations invalid binary identity and incomplete scans`() {
        val wire = observation()
        val flow = fixture.flow(wire)
        val binding = flow.binding as QueryCallbackBindingWireDocument.DependencyContract
        val sourceCallable = (fixture.flow(fixture.base()).binding as QueryCallbackBindingWireDocument.Bound).callable
        for (wrong in
            listOf(
                flow.copy(scan = QueryCallbackInvocationScanDocument.INCOMPLETE),
                flow.copy(invocations = fixture.flow(fixture.base()).invocations),
                flow.copy(binding = binding.copy(classDigest = "A".repeat(64))),
                flow.copy(binding = binding.copy(position = 1)),
                flow.copy(binding = binding.copy(target = sourceCallable.compilerTarget)),
                flow.copy(binding = binding.copy(occurrence = fixture.occurrence("Seed.kt", 8, 20))),
            )) fixture.assertRejected(wire.copy(flow = wrong))
    }

    @Test
    fun `anonymous supplying owner retains its activation obligation`() {
        val wire = observation()
        val flow = fixture.flow(wire)
        val binding = flow.binding as QueryCallbackBindingWireDocument.DependencyContract
        val nested = flow.copy(binding = binding.copy(owner = fixture.anonymous("Seed.kt", 1, 25)))
        fixture.assertRejected(wire.copy(flow = nested))
        fixture.assertAdmitted(
            wire.copy(
                flow = nested.copy(obligations = listOf(QueryCallbackFlowCauseDocument.NESTED_CALLBACK_EXECUTION))
            )
        )
    }

    @Test
    fun `a pack contract encodes its rule and no binary identity`() {
        val wire = declaredObservation()
        fixture.assertAdmitted(wire)
        val raw = wireJson.encodeToJsonElement(QueryCallbackObservationWireDocument.serializer(), wire).jsonObject
        val binding = raw.getValue("flow").jsonObject.getValue("binding").jsonObject
        assertEquals(
            setOf("type", "basis", "occurrence", "owner", "target", "position", "rule", "invocation_kind"),
            binding.keys,
        )
        assertEquals("DECLARED_DEPENDENCY_CONTRACT", binding.getValue("type").jsonPrimitive.content)
        val rule = binding.getValue("rule").jsonObject
        assertEquals(setOf("pack", "version", "sha256", "rule"), rule.keys)
        assertEquals("acme-steps", rule.getValue("pack").jsonPrimitive.content)
        assertEquals(1, rule.getValue("version").jsonPrimitive.content.toInt())
        assertEquals("c".repeat(64), rule.getValue("sha256").jsonPrimitive.content)
        assertEquals("steps.run", rule.getValue("rule").jsonPrimitive.content)
        assertEquals("Steps.kt", binding.getValue("target").jsonObject.getValue("file").jsonPrimitive.content)
    }

    @Test
    fun `a pack contract keeps its rule only when the compiler contradicts it`() {
        val wire = declaredObservation()
        val flow = fixture.flow(wire)
        val binding = flow.binding as QueryCallbackBindingWireDocument.DeclaredDependencyContract
        fixture.assertAdmitted(
            wire.copy(
                flow =
                    flow.copy(
                        obligations =
                            listOf(
                                QueryCallbackFlowCauseDocument.STORED_CALLBACK,
                                QueryCallbackFlowCauseDocument.PACK_RULE_CONTRADICTED,
                            ),
                        scan = QueryCallbackInvocationScanDocument.INCOMPLETE,
                    )
            )
        )
        for (wrong in
            listOf(
                flow.copy(
                    obligations = listOf(QueryCallbackFlowCauseDocument.STORED_CALLBACK),
                    scan = QueryCallbackInvocationScanDocument.INCOMPLETE,
                ),
                flow.copy(
                    binding = binding.copy(invocationKind = QueryCallbackDependencyInvocationKindDocument.ZERO_OR_MORE)
                ),
                flow.copy(binding = binding.copy(position = 1)),
            )) fixture.assertRejected(wire.copy(flow = wrong))
    }

    private fun declaredObservation(): QueryCallbackObservationWireDocument {
        val wire = observation()
        val flow = fixture.flow(wire)
        val binary = flow.binding as QueryCallbackBindingWireDocument.DependencyContract
        val callable =
            QueryCallbackWireFixture()
                .callable("Steps.kt", 0, 30, "sample.run", listOf("kotlin.Function0<kotlin.Unit>"))
                .callbackWire()
        val rule =
            QueryCallbackEffectRuleReferenceDocument(
                pack = refined(CallbackEffectPackIdDocument.parse("acme-steps")),
                version = refined(CallbackEffectPackVersionDocument.parse(1)),
                sha256 = refined(CallbackEffectPackDigest.parse("c".repeat(64))),
                rule = refined(CallbackEffectRuleIdDocument.parse("steps.run")),
            )
        return wire.copy(
            flow =
                flow.copy(
                    binding =
                        QueryCallbackBindingWireDocument.DeclaredDependencyContract(
                            binary.basis,
                            binary.occurrence,
                            binary.owner,
                            callable.compilerTarget,
                            0,
                            rule,
                            QueryCallbackDependencyInvocationKindDocument.EXACTLY_ONCE,
                        )
                )
        )
    }

    private fun <Value> refined(refinement: Refinement<Value, *>): Value = (refinement as Refinement.Refined).value

    private fun observation(): QueryCallbackObservationWireDocument {
        val wire = fixture.base()
        val flow = fixture.flow(wire)
        val initial = flow.binding as QueryCallbackBindingWireDocument.Bound
        val callable =
            QueryCallbackWireFixture()
                .callable(
                    "jar:///stdlib.jar!/kotlin/StandardKt.class",
                    0,
                    30,
                    "kotlin.also",
                    listOf("kotlin.Function1<T,kotlin.Unit>"),
                )
                .callbackWire()
        return wire.copy(
            flow =
                flow.copy(
                    binding =
                        QueryCallbackBindingWireDocument.DependencyContract(
                            flow.basis,
                            initial.invocationOccurrence,
                            initial.invocationOwner,
                            callable.compilerTarget,
                            0,
                            "a".repeat(64),
                            QueryCallbackDependencyContractProvenanceDocument.KOTLIN_BINARY_CONTRACT,
                            QueryCallbackDependencyInvocationKindDocument.EXACTLY_ONCE,
                        ),
                    invocations = emptyList(),
                    obligations = emptyList(),
                    scan = QueryCallbackInvocationScanDocument.EXHAUSTIVE,
                )
        )
    }
}
