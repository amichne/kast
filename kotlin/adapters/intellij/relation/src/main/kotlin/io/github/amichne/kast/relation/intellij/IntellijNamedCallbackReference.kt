@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowFailure
import io.github.amichne.kast.relation.contract.CallbackReferenceReceiver
import io.github.amichne.kast.relation.contract.CallbackReferenceReceivers
import io.github.amichne.kast.relation.contract.ImmutableCallbackInvocationFlow
import io.github.amichne.kast.relation.contract.ImmutableCallbackValueOrigin
import io.github.amichne.kast.relation.contract.NamedCallbackReference
import io.github.amichne.kast.relation.contract.NamedCallbackReferenceFlow
import io.github.amichne.kast.relation.contract.RelationCallableBody
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RevalidatedRelationEndpoint
import io.github.amichne.kast.relation.contract.isReviewedIterableForEach
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.KaExplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaImplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaReceiverValue
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtNamedFunction

/** Named callable reference creation and invocation evidence are separate compiler observations. */
internal class IntellijNamedCallbackReference(
    private val context: IntellijCallbackFlowContext,
    private val summaries: CallbackParameterSummaries,
) {
    fun read(
        expression: KtCallableReferenceExpression,
        lexicalOwner: CompilerGroundedSymbolEvidence,
    ): Refinement<NamedCallbackReference, CallbackInvocationFlowCause> {
        val origin =
            when (val read = readOrigin(expression)) {
                is Refinement.Refined -> read.value
                is Refinement.Rejected -> return read
            }
        val flow =
            when (val read = readFlow(expression, lexicalOwner, origin)) {
                is Refinement.Refined -> read.value
                is Refinement.Rejected -> return read
            }
        return when (
            val admitted = NamedCallbackReference.fromCompiler(origin.occurrence, origin.target, origin.receivers, flow)
        ) {
            is Refinement.Refined -> {
                if (flow is NamedCallbackReferenceFlow.Supplied) summaries.used(flow.summary)
                admitted
            }
            is Refinement.Rejected -> Refinement.Rejected(CallbackInvocationFlowCause.UNRESOLVED_ARGUMENT_MAPPING)
        }
    }

    private fun readFlow(
        expression: KtCallableReferenceExpression,
        lexicalOwner: CompilerGroundedSymbolEvidence,
        origin: ImmutableCallbackValueOrigin.Named,
    ): Refinement<NamedCallbackReferenceFlow, CallbackInvocationFlowCause> {
        val flow =
            when (val prepared = IntellijCallbackBindingReader(context, lexicalOwner).prepareExpression(expression)) {
                is CallbackBindingPreparation.Unavailable ->
                    unavailableFlow(prepared.cause, expression, lexicalOwner, origin)
                is CallbackBindingPreparation.ContractRejected ->
                    return Refinement.Rejected(CallbackInvocationFlowCause.UNRESOLVED_ARGUMENT_MAPPING)
                is CallbackBindingPreparation.DependencyContract -> {
                    val binding = prepared.binding
                    if (binding.authority.isReviewedIterableForEach() && binding.owner is RelationCallableBody.Named)
                        NamedCallbackReferenceFlow.ReviewedSupply(binding)
                    else NamedCallbackReferenceFlow.Unavailable(CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY)
                }
                is CallbackBindingPreparation.DeferredDependency ->
                    NamedCallbackReferenceFlow.Unavailable(CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY)
                is CallbackBindingPreparation.Direct -> NamedCallbackReferenceFlow.Direct(prepared.binding)
                is CallbackBindingPreparation.Prepared -> preparedFlow(prepared.value, expression, lexicalOwner, origin)
            }
        return Refinement.Refined(flow)
    }

    private fun unavailableFlow(
        cause: CallbackInvocationFlowCause,
        expression: KtCallableReferenceExpression,
        lexicalOwner: CompilerGroundedSymbolEvidence,
        origin: ImmutableCallbackValueOrigin.Named,
    ): NamedCallbackReferenceFlow {
        if (
            cause !in
                setOf(
                    CallbackInvocationFlowCause.STORED_CALLBACK,
                    CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY,
                    CallbackInvocationFlowCause.RETURNED_CALLBACK,
                )
        )
            return NamedCallbackReferenceFlow.Unavailable(cause)
        return immutableFlow(
            IntellijImmutableCallbackFlowReader(context, summaries).read(expression, lexicalOwner, origin)
        )
    }

    private fun preparedFlow(
        prepared: PreparedCallbackFlow,
        expression: KtCallableReferenceExpression,
        lexicalOwner: CompilerGroundedSymbolEvidence,
        origin: ImmutableCallbackValueOrigin.Named,
    ): NamedCallbackReferenceFlow {
        if (prepared.origin is PreparedCallbackOrigin.Default)
            return immutableFlow(IntellijImmutableCallbackFlowReader(context, summaries).readDefault(prepared, origin))
        if (returnsCallable(prepared.function, context.observation))
            return immutableFlow(
                IntellijImmutableCallbackFlowReader(context, summaries).read(expression, lexicalOwner, origin)
            )
        return supplied(prepared)
    }

    private fun immutableFlow(
        read: Refinement<ImmutableCallbackInvocationFlow, CallbackInvocationFlowFailure>
    ): NamedCallbackReferenceFlow =
        when (read) {
            is Refinement.Refined -> NamedCallbackReferenceFlow.Immutable(read.value)
            is Refinement.Rejected ->
                NamedCallbackReferenceFlow.Unavailable(CallbackInvocationFlowCause.UNRESOLVED_ARGUMENT_MAPPING)
        }

    fun readOrigin(
        expression: KtCallableReferenceExpression
    ): Refinement<
        ImmutableCallbackValueOrigin.Named,
        CallbackInvocationFlowCause,
    > {
        when (val permitted = context.permit()) {
            is Refinement.Refined -> Unit
            is Refinement.Rejected -> return permitted
        }
        val resolved =
            when (val result = nativeReference(expression)) {
                is Refinement.Refined -> result.value
                is Refinement.Rejected -> return result
            }
        val file =
            resolved.declaration.containingFile?.virtualFile
                ?: return Refinement.Rejected(CallbackInvocationFlowCause.EXTERNAL_CALLABLE)
        if (!context.scope.nativeScope.contains(file))
            return Refinement.Rejected(CallbackInvocationFlowCause.OUTSIDE_DOMAIN)
        val target =
            when (val admitted = namedTarget(expression, resolved.declaration)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return admitted
            }
        val occurrence =
            context.occurrence(expression)
                ?: return Refinement.Rejected(CallbackInvocationFlowCause.ANONYMOUS_IDENTITY_UNAVAILABLE)
        return Refinement.Refined(
            ImmutableCallbackValueOrigin.Named(
                occurrence,
                target,
                resolved.receivers,
            )
        )
    }

    /**
     * The declaration that the compiler gives, or the subject when a caller question asks for another declaration that
     * the same reference names. A type can inherit one function from two supertypes, and the compiler gives one.
     */
    private fun namedTarget(
        expression: KtCallableReferenceExpression,
        declaration: PsiNamedElement,
    ): Refinement<RelationEndpoint.Resolved, CallbackInvocationFlowCause> {
        val request = context.scope.request
        val reference = expression.callableReference.mainReference
        val given = context.target(declaration)
        val isSubject = given is Refinement.Refined && given.value.names(request.subject)
        if (request.meaning != RelationMeaning.Callers || isSubject || !declaration.canBeMerged()) return given
        return when (val merged = context.projection.confirmMergedMember(reference, request.subject)) {
            is IntellijReferenceTargetResult.Confirmed -> context.resolvedTarget(merged.target.resolved)
            IntellijReferenceTargetResult.Different -> given
            IntellijReferenceTargetResult.Unresolved ->
                Refinement.Rejected(CallbackInvocationFlowCause.UNRESOLVED_ARGUMENT_MAPPING)
        }
    }

    private fun nativeReference(
        expression: KtCallableReferenceExpression
    ): Refinement<NativeReference, CallbackInvocationFlowCause> =
        context.observation.observedAnalyze(expression) {
            val call =
                expression.resolveCall()
                    ?: return@observedAnalyze Refinement.Rejected(
                        CallbackInvocationFlowCause.UNRESOLVED_ARGUMENT_MAPPING
                    )
            val callable =
                when (val read = referencedCallable(call.signature.symbol)) {
                    is Refinement.Refined -> read.value
                    is Refinement.Rejected -> return@observedAnalyze read
                }
            if (call.contextArguments.isNotEmpty())
                return@observedAnalyze Refinement.Rejected(CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY)
            val dispatch =
                receiver(call.dispatchReceiver, callable.dispatchRequired)
                    ?: return@observedAnalyze Refinement.Rejected(
                        CallbackInvocationFlowCause.UNRESOLVED_ARGUMENT_MAPPING
                    )
            val extension =
                receiver(call.extensionReceiver, callable.extensionRequired)
                    ?: return@observedAnalyze Refinement.Rejected(
                        CallbackInvocationFlowCause.UNRESOLVED_ARGUMENT_MAPPING
                    )
            Refinement.Refined(NativeReference(callable.declaration, CallbackReferenceReceivers(dispatch, extension)))
        }

    /**
     * The source declaration of the callable that the compiler resolves a reference to, and the receivers it takes. A
     * named function takes a dispatch receiver as a class member and an extension receiver as an extension. A
     * constructor takes no extension receiver and a dispatch receiver, its outer instance, only for an inner class. A
     * typealias, a nested class and a Java class all resolve to a constructor with a source declaration.
     */
    private fun KaSession.referencedCallable(
        symbol: KaCallableSymbol
    ): Refinement<ReferencedCallable, CallbackInvocationFlowCause> =
        when (symbol) {
            is KaNamedFunctionSymbol ->
                when (val declaration = symbol.psi) {
                    is KtNamedFunction ->
                        Refinement.Refined(
                            ReferencedCallable(
                                declaration,
                                dispatchRequired = symbol.containingDeclaration is KaClassSymbol,
                                extensionRequired = symbol.receiverParameter != null,
                            )
                        )
                    else -> Refinement.Rejected(CallbackInvocationFlowCause.EXTERNAL_CALLABLE)
                }
            is KaConstructorSymbol ->
                when (val declaration = declaredConstructor(symbol).psi) {
                    is KtConstructor<*>,
                    is PsiMethod ->
                        Refinement.Refined(
                            ReferencedCallable(
                                declaration as PsiNamedElement,
                                dispatchRequired =
                                    (declaredConstructor(symbol).containingSymbol as? KaNamedClassSymbol)?.isInner ==
                                        true,
                                extensionRequired = false,
                            )
                        )
                    // An implicit constructor has no declaration of its own; its class is not a callable target.
                    else -> Refinement.Rejected(CallbackInvocationFlowCause.EXTERNAL_CALLABLE)
                }
            else -> Refinement.Rejected(CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY)
        }

    private fun receiver(value: KaReceiverValue?, required: Boolean): CallbackReferenceReceiver? =
        when (value) {
            null -> if (required) CallbackReferenceReceiver.Unbound else CallbackReferenceReceiver.Absent
            is KaExplicitReceiverValue -> context.occurrence(value.expression)?.let(CallbackReferenceReceiver::Bound)
            is KaImplicitReceiverValue ->
                (value.symbol.psi as? com.intellij.psi.PsiNamedElement)
                    ?.let(context::receiverDeclaration)
                    ?.let(CallbackReferenceReceiver::Implicit)
            else -> null
        }

    private fun supplied(prepared: PreparedCallbackFlow): NamedCallbackReferenceFlow {
        val origin =
            prepared.origin as? PreparedCallbackOrigin.Argument
                ?: return NamedCallbackReferenceFlow.Unavailable(
                    CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY
                )
        return when (val read = IntellijCallbackParameterSummaryReader(context, summaries).read(prepared)) {
            is CallbackParameterSummaryRead.Available ->
                NamedCallbackReferenceFlow.Supplied(origin.binding, read.summary)
            is CallbackParameterSummaryRead.Unavailable ->
                NamedCallbackReferenceFlow.Unavailable(read.cause, read.additional)
            is CallbackParameterSummaryRead.ContractRejected ->
                NamedCallbackReferenceFlow.Unavailable(CallbackInvocationFlowCause.UNRESOLVED_ARGUMENT_MAPPING)
        }
    }

    private data class NativeReference(val declaration: PsiNamedElement, val receivers: CallbackReferenceReceivers)

    private class ReferencedCallable(
        val declaration: PsiNamedElement,
        val dispatchRequired: Boolean,
        val extensionRequired: Boolean,
    )
}

private fun RelationEndpoint.Resolved.names(subject: RelationEndpoint): Boolean =
    RevalidatedRelationEndpoint.validate(subject, evidence) is Refinement.Refined
