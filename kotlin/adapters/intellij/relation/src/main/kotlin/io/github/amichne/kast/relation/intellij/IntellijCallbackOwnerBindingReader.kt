package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.CallbackBindingEvidence
import io.github.amichne.kast.relation.contract.CallbackBodyBinding
import io.github.amichne.kast.relation.contract.CallbackBodySupply
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowFailure
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowRead
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffects
import io.github.amichne.kast.relation.contract.RelationCallableBody
import io.github.amichne.kast.relation.contract.RelationEndpoint
import org.jetbrains.kotlin.psi.KtFunction

/**
 * Owner evidence uses the ordinary binding and flow readers under the original request allowances. Only the top-level
 * callback read passes the request's pack [effects]; a read whose result can reach a shared summary passes none.
 */
internal class IntellijCallbackOwnerBindingReader(
    private val context: IntellijCallbackFlowContext,
    private val summaries: CallbackParameterSummaries,
    private val effects: DeclaredCallbackEffects,
) {
    fun read(
        literal: KtFunction,
        body: RelationCallableBody.Anonymous,
        enclosing: RelationEndpoint,
    ): Refinement<CallbackBodyBinding, CallbackInvocationFlowFailure> {
        val lexicalOwner =
            when (val restored = lexicalOwner(enclosing)) {
                is Refinement.Refined -> restored.value
                is Refinement.Rejected -> return restored
            }
        val supply = supply(literal) ?: return Refinement.Rejected(CallbackInvocationFlowFailure.OWNER_BINDING_MISMATCH)
        return when (
            val read =
                NativeCallbackInvocationFlow(
                        context = context,
                        lexicalOwner = lexicalOwner,
                        summaries = summaries,
                        literal = literal,
                        body = body,
                        effects = effects,
                    )
                    .read()
        ) {
            is CallbackInvocationFlowRead.Observed -> {
                val binding =
                    when (
                        val admitted =
                            CallbackBodyBinding.fromCompiler(
                                body = body,
                                supply = supply,
                                binding = read.flow.binding,
                                obligations =
                                    read.flow.obligations + CallbackInvocationFlowCause.NESTED_CALLBACK_EXECUTION,
                            )
                    ) {
                        is Refinement.Refined -> admitted.value
                        is Refinement.Rejected -> return admitted
                    }
                binding.withExecution(read.flow)
            }
            is CallbackInvocationFlowRead.Unavailable -> unavailable(body, supply, read.cause)
            is CallbackInvocationFlowRead.ContractRejected -> Refinement.Rejected(read.cause)
            is CallbackInvocationFlowRead.Immutable -> immutableOwner(lexicalOwner, body, supply, read)
        }
    }

    private fun immutableOwner(
        lexicalOwner: io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence,
        body: RelationCallableBody.Anonymous,
        supply: CallbackBodySupply,
        read: CallbackInvocationFlowRead.Immutable,
    ): Refinement<CallbackBodyBinding, CallbackInvocationFlowFailure> {
        val owner =
            when (val admitted = RelationCallableBody.Named.fromCompiler(lexicalOwner)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected ->
                    return Refinement.Rejected(CallbackInvocationFlowFailure.OWNER_BINDING_MISMATCH)
            }
        val cause = unavailableCause(supply, CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY)
        return when (val admitted = unavailable(body, supply, cause)) {
            is Refinement.Refined -> admitted.value.withExecution(read.flow, owner)
            is Refinement.Rejected -> admitted
        }
    }

    private fun lexicalOwner(
        enclosing: RelationEndpoint
    ): Refinement<
        io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence,
        CallbackInvocationFlowFailure,
    > {
        val declaration =
            when (val restored = context.declaration(enclosing)) {
                is IntellijRelationSubjectLookup.Found -> restored.declaration
                is IntellijRelationSubjectLookup.Rejected ->
                    return Refinement.Rejected(CallbackInvocationFlowFailure.OWNER_BINDING_MISMATCH)
            }
        val lexicalOwner =
            context.receiverDeclaration(declaration)
                ?: return Refinement.Rejected(CallbackInvocationFlowFailure.OWNER_BINDING_MISMATCH)
        when (io.github.amichne.kast.relation.contract.RevalidatedRelationEndpoint.validate(enclosing, lexicalOwner)) {
            is Refinement.Refined -> Unit
            is Refinement.Rejected -> return Refinement.Rejected(CallbackInvocationFlowFailure.OWNER_BINDING_MISMATCH)
        }
        return Refinement.Refined(lexicalOwner)
    }

    fun readUnavailable(
        literal: KtFunction,
        body: RelationCallableBody.Anonymous,
        cause: CallbackInvocationFlowCause,
    ): Refinement<CallbackBodyBinding, CallbackInvocationFlowFailure> {
        val supply = supply(literal) ?: return Refinement.Rejected(CallbackInvocationFlowFailure.OWNER_BINDING_MISMATCH)
        return unavailable(body, supply, cause)
    }

    private fun supply(literal: KtFunction): CallbackBodySupply? =
        when (val supply = classifyCallbackFunctionSupply(literal)) {
            is IntellijCallbackLambdaSupply.Argument ->
                supplyingCallbackCall(supply.argument)
                    ?.valueInvocationExpression()
                    ?.let(context::occurrence)
                    ?.let(CallbackBodySupply::Invocation)
            is IntellijCallbackLambdaSupply.DefaultParameter ->
                context.occurrence(supply.parameter)?.let(CallbackBodySupply::DefaultParameter)
            is IntellijCallbackLambdaSupply.Invocation ->
                context.occurrence(supply.call.valueInvocationExpression())?.let(CallbackBodySupply::DirectInvocation)
            is IntellijCallbackLambdaSupply.Returned ->
                context.occurrence(supply.occurrence)?.let(CallbackBodySupply::Returned)
            IntellijCallbackLambdaSupply.Stored -> CallbackBodySupply.Stored
            IntellijCallbackLambdaSupply.Unsupported -> CallbackBodySupply.Unsupported
        }

    private fun unavailable(
        body: RelationCallableBody.Anonymous,
        supply: CallbackBodySupply,
        cause: CallbackInvocationFlowCause,
    ): Refinement<CallbackBodyBinding, CallbackInvocationFlowFailure> {
        val bindingCause = unavailableCause(supply, cause)
        return CallbackBodyBinding.fromCompiler(
            body = body,
            supply = supply,
            binding = CallbackBindingEvidence.Unavailable(bindingCause),
            obligations = setOf(cause, bindingCause, CallbackInvocationFlowCause.NESTED_CALLBACK_EXECUTION),
        )
    }

    private fun unavailableCause(supply: CallbackBodySupply, cause: CallbackInvocationFlowCause) =
        when (supply) {
            CallbackBodySupply.Stored -> CallbackInvocationFlowCause.STORED_CALLBACK
            is CallbackBodySupply.Returned -> CallbackInvocationFlowCause.RETURNED_CALLBACK
            CallbackBodySupply.Unsupported -> CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY
            is CallbackBodySupply.DefaultParameter,
            is CallbackBodySupply.DirectInvocation,
            is CallbackBodySupply.Invocation -> cause
        }
}
