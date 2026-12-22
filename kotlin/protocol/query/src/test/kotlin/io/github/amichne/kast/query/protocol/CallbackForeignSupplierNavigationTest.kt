package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.protocol.contract.QueryCallbackFlowCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackNavigationDocument
import io.github.amichne.kast.relation.contract.CallbackArgumentBinding
import io.github.amichne.kast.relation.contract.CallbackArgumentOmission
import io.github.amichne.kast.relation.contract.CallbackDefaultBinding
import io.github.amichne.kast.relation.contract.CallbackExclusionReason
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowRead
import io.github.amichne.kast.relation.contract.CallbackInvocationScan
import io.github.amichne.kast.relation.contract.CallbackNamedCallPolicy
import io.github.amichne.kast.relation.contract.CallbackParameterIdentity
import io.github.amichne.kast.relation.contract.CallbackParameterInvocation
import io.github.amichne.kast.relation.contract.CallbackParameterSummary
import io.github.amichne.kast.relation.contract.CallbackParameterSupplier
import io.github.amichne.kast.relation.contract.CallbackResultProjection
import io.github.amichne.kast.relation.contract.CallbackSupplierSelection
import io.github.amichne.kast.relation.contract.CompleteStaticCallbackGraph
import io.github.amichne.kast.relation.contract.ImmutableCallbackInvocationFlow
import io.github.amichne.kast.relation.contract.ImmutableCallbackInvocationUse
import io.github.amichne.kast.relation.contract.ImmutableCallbackValue
import io.github.amichne.kast.relation.contract.ImmutableCallbackValueOrigin
import io.github.amichne.kast.relation.contract.RelationCallableBody
import io.github.amichne.kast.relation.contract.RelationCallbackObservation
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.relation.contract.StaticCallbackEdge
import io.github.amichne.kast.relation.contract.ValueArgumentPosition
import io.github.amichne.kast.relation.contract.ValueInvocation
import io.github.amichne.kast.relation.contract.ValueRole
import io.github.amichne.kast.relation.contract.ValueSite
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.traversal.contract.CallbackTraversal
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * `wrapper(block = { target() })` holds the lambda, and `target` calls `wrapper()` without the argument. The supplier
 * is not the lexical owner, so no route starts at the owner of the lambda.
 */
internal class CallbackForeignSupplierNavigationTest : CompleteOnlyCallbackQueryCase() {
    @Test
    fun `a use that another declaration supplies is an edge the navigation does not support`() {
        val graph = CompleteStaticCallbackGraph.admit(omittedDefault()).refined()
        val walked = CallbackTraversal.walk(graph)
        assertEquals(emptyList<StaticCallbackEdge>(), walked.steps.map { it.edge })
        assertEquals(graph.edges.filterIsInstance<StaticCallbackEdge.ImmutableUses>(), walked.unsupported)
        assertEquals(1, walked.unsupported.size)
    }

    @Test
    fun `an omitted argument projects a named navigation gap instead of a contract violation`() {
        val projected =
            omittedDefault().projectNavigation(CallbackProjection(fixture.references, fixture.authority))
                as QueryCallbackNavigationDocument.Unproven
        assertEquals(
            QueryCallbackGraphCauseDocument.Unavailable(QueryCallbackFlowCauseDocument.UNSUPPORTED_CALLBACK_SUPPLY),
            projected.cause,
        )
        assertEquals(emptyList<Any>(), projected.prefix.values)
    }

    private fun omittedDefault(): RelationCallbackObservation {
        val target = CompilerGroundedSymbolEvidence.fromSelector(fixture.selector)
        return RelationCallbackObservation.fromNativeBoundary(
                RelationRequest.start(
                    fixture.selector,
                    RelationMeaning.Callers,
                    RelationPagingFixture.published().budget,
                ),
                occurrence(122, 125),
                target,
                wrapperEvidence(),
                occurrence(120, 130),
                CallbackNamedCallPolicy.Excluded(CallbackExclusionReason.DEFAULT_PARAMETER, occurrence(110, 140)),
                CallbackInvocationFlowRead.Immutable(flow()),
                CallbackResultProjection.Unproven(CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY),
            )
            .refined()
    }

    private fun flow(): ImmutableCallbackInvocationFlow {
        val wrapper = endpoint(wrapperEvidence())
        val supplier = CompilerGroundedSymbolEvidence.fromSelector(fixture.selector)
        val position = ValueArgumentPosition.parse(0).refined()
        val parameter = occurrence(110, 140)
        val formal = CallbackParameterIdentity.fromCompiler(wrapper, position, parameter).refined()
        val origin = ImmutableCallbackValueOrigin.Anonymous(body())
        val source = ValueSite.fromCompiler(wrapper, range(120, 130), ValueRole.ExpressionResult).refined()
        val omitted =
            CallbackArgumentBinding.fromCompiler(
                    ValueInvocation.fromCompiler(endpoint(supplier), range(0, 5), wrapper).refined(),
                    RelationCallableBody.Named.fromCompiler(supplier).refined(),
                    position,
                    parameter,
                )
                .refined()
        val selected =
            CallbackSupplierSelection.Default(
                CallbackArgumentOmission.fromCompiler(omitted),
                CallbackDefaultBinding.fromCompiler(formal, occurrence(120, 130)).refined(),
            )
        val value = ImmutableCallbackValue.fromCompiler(origin, source, source, emptyList()).refined()
        val invocation =
            CallbackParameterInvocation.fromCompiler(
                    occurrence(160, 170),
                    RelationCallableBody.Named.fromCompiler(wrapperEvidence()).refined(),
                )
                .refined()
        val summary =
            CallbackParameterSummary.fromCompiler(
                    formal,
                    listOf(invocation),
                    emptySet(),
                    scan = CallbackInvocationScan.EXHAUSTIVE,
                )
                .refined()
        val use =
            ImmutableCallbackInvocationUse.Supplied(
                CallbackParameterSupplier.fromCompiler(omitted, selected, value).refined(),
                summary,
            )
        return ImmutableCallbackInvocationFlow.fromCompiler(
                origin,
                source,
                listOf(use),
                emptySet(),
                CallbackInvocationScan.EXHAUSTIVE,
            )
            .refined()
    }

    private fun body(): RelationCallableBody.Anonymous {
        val signature =
            CanonicalCompilerSignature.function(
                    RelationCallableBody.Anonymous.sourceIdentity(fixture.selector.file, range(120, 130)),
                    null,
                    emptyList(),
                    emptyList(),
                    0,
                )
                .refined() as CanonicalCompilerSignature.Function
        return RelationCallableBody.Anonymous.fromCompiler(fixture.selector.file, range(120, 130), signature).refined()
    }

    private fun endpoint(evidence: CompilerGroundedSymbolEvidence) =
        RelationEndpoint.resolve(fixture.authority, fixture.selector.scope, evidence).refined()
}
