package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.query.contract.QueryRelationObservation
import io.github.amichne.kast.relation.contract.CallbackArgumentBinding
import io.github.amichne.kast.relation.contract.CallbackArgumentOmission
import io.github.amichne.kast.relation.contract.CallbackDefaultBinding
import io.github.amichne.kast.relation.contract.CallbackExclusionReason
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowRead
import io.github.amichne.kast.relation.contract.CallbackInvocationScan
import io.github.amichne.kast.relation.contract.CallbackNamedCallPolicy
import io.github.amichne.kast.relation.contract.CallbackParameterIdentity
import io.github.amichne.kast.relation.contract.CallbackParameterInvocation
import io.github.amichne.kast.relation.contract.CallbackParameterSummary
import io.github.amichne.kast.relation.contract.CallbackParameterSupplier
import io.github.amichne.kast.relation.contract.CallbackResultSite
import io.github.amichne.kast.relation.contract.CallbackSupplierSelection
import io.github.amichne.kast.relation.contract.ImmutableCallbackInvocationFlow
import io.github.amichne.kast.relation.contract.ImmutableCallbackInvocationUse
import io.github.amichne.kast.relation.contract.ImmutableCallbackValue
import io.github.amichne.kast.relation.contract.ImmutableCallbackValueOrigin
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationByteCount
import io.github.amichne.kast.relation.contract.RelationCallableBody
import io.github.amichne.kast.relation.contract.RelationCallbackObservation
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationReadResult
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.relation.contract.RelationResultCount
import io.github.amichne.kast.relation.contract.RelationWorkCount
import io.github.amichne.kast.relation.contract.ValueArgumentPosition
import io.github.amichne.kast.relation.contract.ValueInvocation
import io.github.amichne.kast.relation.contract.ValueRole
import io.github.amichne.kast.relation.contract.ValueSite
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.workspace.contract.assumedImported

/**
 * `fun wrapper(block: () -> Unit = { target() })` holds the lambda as the default value of its parameter. The lambda is
 * an immutable value: a call in another declaration that omits the argument makes `wrapper` run it, and no caller row
 * names who runs it.
 */
internal abstract class ForeignCallbackSupplierCase : CompleteOnlyCallbackQueryCase() {
    /** What the calls of `wrapper` do with the default value of its parameter. */
    protected enum class DefaultUse {
        /** A call in another declaration omits the argument, so `wrapper` runs the default value. */
        OMITTED_ARGUMENT,

        /** A call omits the argument, but `wrapper` never invokes its parameter, so nothing runs the default value. */
        NEVER_INVOKED,

        /** Each call supplies its own argument, so nothing runs the default value. */
        UNUSED,
    }

    private val callers
        get() =
            RelationRequest.start(fixture.selector, RelationMeaning.Callers, RelationPagingFixture.published().budget)

    /** The call of the target inside the default value, with membership admitted at that call. */
    protected fun defaultValue(use: DefaultUse): RelationCallbackObservation {
        val target = CompilerGroundedSymbolEvidence.fromSelector(fixture.selector)
        val relation = callers
        return RelationCallbackObservation.fromNativeBoundary(
                relation,
                occurrence(122, 125),
                target,
                wrapperEvidence(),
                occurrence(120, 130),
                CallbackNamedCallPolicy.Excluded(CallbackExclusionReason.DEFAULT_PARAMETER, occurrence(110, 140)),
                CallbackInvocationFlowRead.Immutable(flow(use)),
                scriptedCallbackProjection(relation, CallbackResultSite.Occurrence(occurrence(122, 125))),
            )
            .refined()
    }

    /** One complete CALLERS read that holds only [callback]: no fact row names a caller. */
    protected fun callersRead(callback: RelationCallbackObservation): QueryRelationObservation {
        val relation = callers
        val batch =
            RelationBatch.create(
                    relation,
                    emptyList(),
                    RelationByteCount.parse(callback.canonicalProjection().utf8Size()).refined(),
                    RelationWorkCount.parse(1).refined(),
                    RelationResultCount.parse(0).refined(),
                    callbackObservations = listOf(callback),
                )
                .refined()
        return QueryRelationObservation.from(
            RelationReadResult.Complete(batch, RelationCompilation.complete(batch).coverage, assumedImported)
        )
    }

    private fun flow(use: DefaultUse): ImmutableCallbackInvocationFlow {
        val wrapper = endpoint(wrapperEvidence())
        val origin = ImmutableCallbackValueOrigin.Anonymous(body())
        val source = ValueSite.fromCompiler(wrapper, range(120, 130), ValueRole.ExpressionResult).refined()
        val value = ImmutableCallbackValue.fromCompiler(origin, source, source, emptyList()).refined()
        val observed =
            when (use) {
                DefaultUse.OMITTED_ARGUMENT -> omittedArgument(wrapper, value, listOf(invocation()))
                DefaultUse.NEVER_INVOKED -> omittedArgument(wrapper, value, emptyList())
                DefaultUse.UNUSED -> ImmutableCallbackInvocationUse.Unused(value)
            }
        return ImmutableCallbackInvocationFlow.fromCompiler(
                origin,
                source,
                listOf(observed),
                emptySet(),
                CallbackInvocationScan.EXHAUSTIVE,
            )
            .refined()
    }

    /** The one invocation of the parameter in `wrapper`. */
    private fun invocation(): CallbackParameterInvocation =
        CallbackParameterInvocation.fromCompiler(
                occurrence(160, 170),
                RelationCallableBody.Named.fromCompiler(wrapperEvidence()).refined(),
            )
            .refined()

    /** The call of `wrapper` that omits the argument, and each invocation of the parameter in `wrapper`. */
    private fun omittedArgument(
        wrapper: RelationEndpoint.Resolved,
        value: ImmutableCallbackValue,
        invocations: List<CallbackParameterInvocation>,
    ): ImmutableCallbackInvocationUse.Supplied {
        val supplier = CompilerGroundedSymbolEvidence.fromSelector(fixture.selector)
        val position = ValueArgumentPosition.parse(0).refined()
        val parameter = occurrence(110, 140)
        val formal = CallbackParameterIdentity.fromCompiler(wrapper, position, parameter).refined()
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
        val summary =
            CallbackParameterSummary.fromCompiler(
                    formal,
                    invocations,
                    emptySet(),
                    scan = CallbackInvocationScan.EXHAUSTIVE,
                )
                .refined()
        return ImmutableCallbackInvocationUse.Supplied(
            CallbackParameterSupplier.fromCompiler(omitted, selected, value).refined(),
            summary,
        )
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
