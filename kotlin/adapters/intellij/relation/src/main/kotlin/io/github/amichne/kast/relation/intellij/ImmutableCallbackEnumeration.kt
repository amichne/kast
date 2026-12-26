package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiElement
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.CallbackBodyBinding
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowFailure
import io.github.amichne.kast.relation.contract.CallbackInvocationScan
import io.github.amichne.kast.relation.contract.ImmutableCallbackInvocationFlow
import io.github.amichne.kast.relation.contract.ImmutableCallbackInvocationUse
import io.github.amichne.kast.relation.contract.ImmutableCallbackValue
import io.github.amichne.kast.relation.contract.ImmutableCallbackValueOrigin
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.ValueRole
import io.github.amichne.kast.relation.contract.ValueSite
import io.github.amichne.kast.relation.contract.ValueTransferEvidence
import io.github.amichne.kast.relation.contract.ValueTransferKind
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtContainerNodeForControlStructureBody
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtWhenEntry
import org.jetbrains.kotlin.psi.KtWhenExpression

/** Per-source bounded queue, terminal uses, and typed incomplete obligations. */
internal data class ImmutableCallbackPending(
    val expression: KtExpression,
    val value: ImmutableCallbackValue,
    val visited: Set<PsiElement>,
)

internal class ImmutableCallbackEnumeration(
    val context: IntellijCallbackFlowContext,
    val summaries: CallbackParameterSummaries,
    val origin: ImmutableCallbackValueOrigin,
    val source: ValueSite,
) {
    val pending = ArrayDeque<ImmutableCallbackPending>()
    val uses = mutableListOf<ImmutableCallbackInvocationUse>()
    val owners = mutableListOf<CallbackBodyBinding>()
    val obligations = linkedSetOf<CallbackInvocationFlowCause>()
    var stopped = false
    private var scan = CallbackInvocationScan.EXHAUSTIVE

    fun retain(use: ImmutableCallbackInvocationUse) {
        when (val retained = summaries.retention.admitImmutableValue(use.value)) {
            is Refinement.Refined -> uses += use
            is Refinement.Rejected -> {
                obligation(retained.failure)
                stopped = true
            }
        }
    }

    fun schedule(
        item: ImmutableCallbackPending,
        next: KtExpression,
        target: ValueSite,
        kind: ValueTransferKind,
        evidence: ValueTransferEvidence = ValueTransferEvidence.Direct,
    ) {
        when (val transported = transport(value = item.value, destination = target, kind = kind, evidence = evidence)) {
            is Refinement.Refined ->
                when (val retained = summaries.retention.admitImmutableValue(transported.value)) {
                    is Refinement.Refined ->
                        pending.add(ImmutableCallbackPending(next, transported.value, item.visited + item.expression))
                    is Refinement.Rejected -> {
                        obligation(retained.failure)
                        stopped = true
                    }
                }
            is Refinement.Rejected -> obligation(transported.failure)
        }
    }

    fun read(
        expression: KtExpression,
        initial: ImmutableCallbackValue,
    ): Refinement<ImmutableCallbackInvocationFlow, CallbackInvocationFlowFailure> {
        pending.add(ImmutableCallbackPending(expression, initial, emptySet()))
        while (pending.isNotEmpty() && !stopped) {
            when (val permitted = context.permit()) {
                is Refinement.Refined -> Unit
                is Refinement.Rejected -> {
                    obligation(permitted.failure)
                    break
                }
            }
            when (val result = visit(pending.removeFirst())) {
                is Refinement.Refined -> Unit
                is Refinement.Rejected -> return result
            }
        }
        return complete()
    }

    private fun visit(item: ImmutableCallbackPending): Refinement<Unit, CallbackInvocationFlowFailure> {
        if (item.expression in item.visited) return obligation(CallbackInvocationFlowCause.CALLBACK_CYCLE)
        val endpoint =
            item.value.destination.enclosing as? RelationEndpoint.Resolved
                ?: return obligation(CallbackInvocationFlowCause.ANONYMOUS_IDENTITY_UNAVAILABLE)
        val owner =
            when (val declaration = item.expression.nearestDeclaration()) {
                is ContainingDeclaration.Deferred -> declaration.enclosingDeclaration()
                is ContainingDeclaration.Found,
                ContainingDeclaration.Unsupported -> declaration
            }
                as? ContainingDeclaration.Found
                ?: return obligation(CallbackInvocationFlowCause.ANONYMOUS_IDENTITY_UNAVAILABLE)
        var value = item.expression
        while (value.parent is KtParenthesizedExpression || value.parent is KtLabeledExpression) value =
            value.parent as KtExpression
        return visitParent(item, value, endpoint, owner)
    }

    /**
     * A use that this read cannot follow. The scan stays incomplete for every cause. A proof of the enclosing body
     * discharges [CallbackInvocationFlowCause.NESTED_CALLBACK_EXECUTION], but it says nothing about this use. The
     * result is always the same, so a caller that does not return it can ignore it.
     */
    @IgnorableReturnValue
    fun obligation(cause: CallbackInvocationFlowCause): Refinement<Unit, CallbackInvocationFlowFailure> {
        obligations += cause
        scan = CallbackInvocationScan.INCOMPLETE
        return Refinement.Refined(Unit)
    }

    fun include(flow: ImmutableCallbackInvocationFlow) {
        flow.uses.forEach(::retain)
        obligations += flow.obligations
        obligations +=
            flow.uses.filterIsInstance<ImmutableCallbackInvocationUse.Supplied>().flatMap { it.summary.obligations }
        if (
            flow.uses.any {
                it.executionOwner() is io.github.amichne.kast.relation.contract.RelationCallableBody.Anonymous
            }
        )
            obligations += CallbackInvocationFlowCause.NESTED_CALLBACK_EXECUTION
        flow.ownerBindings.forEach { if (it !in owners) owners += it }
        if (flow.scan != CallbackInvocationScan.EXHAUSTIVE) scan = CallbackInvocationScan.INCOMPLETE
    }

    fun complete(): Refinement<ImmutableCallbackInvocationFlow, CallbackInvocationFlowFailure> {
        val flow =
            ImmutableCallbackInvocationFlow.fromCompiler(
                origin = origin,
                source = source,
                uses = uses.distinct(),
                obligations = obligations,
                scan =
                    if (
                        scan == CallbackInvocationScan.EXHAUSTIVE &&
                            obligations.all { it == CallbackInvocationFlowCause.NESTED_CALLBACK_EXECUTION }
                    )
                        CallbackInvocationScan.EXHAUSTIVE
                    else CallbackInvocationScan.INCOMPLETE,
                ownerBindings = owners.filter { owner -> uses.any { it.executionOwner() == owner.body } },
            )
        return when (flow) {
            is Refinement.Refined -> {
                flow.value.uses.filterIsInstance<ImmutableCallbackInvocationUse.Supplied>().forEach {
                    summaries.used(it.summary)
                }
                when (val normalized = flow.value.withOwnerBindings(emptyList())) {
                    is Refinement.Refined -> normalized
                    is Refinement.Rejected -> Refinement.Rejected(normalized.failure.callbackFailure())
                }
            }
            is Refinement.Rejected -> Refinement.Rejected(flow.failure.callbackFailure())
        }
    }
}

private fun ImmutableCallbackInvocationUse.executionOwner() =
    when (this) {
        is ImmutableCallbackInvocationUse.Direct -> binding.owner
        is ImmutableCallbackInvocationUse.Supplied -> supplier.binding.invocationOwner
        is ImmutableCallbackInvocationUse.Unused -> null
    }

internal fun ImmutableCallbackEnumeration.visitParent(
    item: ImmutableCallbackPending,
    value: KtExpression,
    endpoint: RelationEndpoint.Resolved,
    owner: ContainingDeclaration.Found,
): Refinement<Unit, CallbackInvocationFlowFailure> =
    when (val parent = value.parent) {
        is KtProperty -> property(item, value, parent, endpoint, owner)
        is KtValueArgument,
        is KtCallExpression,
        is KtQualifiedExpression -> binding(item, value, endpoint)
        is KtContainerNodeForControlStructureBody -> ifBranch(item, value, parent, endpoint)
        is KtWhenEntry -> whenBranch(item, value, parent, endpoint)
        is KtBlockExpression -> block(item, value, parent)
        is KtReturnExpression -> returned(item, context.returnTarget(parent))
        is KtNamedFunction -> returned(item, parent)
        is KtParameter -> default(item, value, endpoint)
        else -> obligation(CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY)
    }

internal fun ImmutableCallbackEnumeration.ifBranch(
    item: ImmutableCallbackPending,
    value: KtExpression,
    parent: KtContainerNodeForControlStructureBody,
    endpoint: RelationEndpoint.Resolved,
): Refinement<Unit, CallbackInvocationFlowFailure> {
    val branch = parent.parent as? KtIfExpression
    val site = branch?.let { context.site(it, endpoint, ValueRole.ExpressionResult) }
    if (branch == null || branch.condition === value || site == null)
        obligations += CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY
    else schedule(item, branch, site, ValueTransferKind.BRANCH_ALTERNATIVE)

    return Refinement.Refined(Unit)
}

internal fun ImmutableCallbackEnumeration.whenBranch(
    item: ImmutableCallbackPending,
    value: KtExpression,
    parent: KtWhenEntry,
    endpoint: RelationEndpoint.Resolved,
): Refinement<Unit, CallbackInvocationFlowFailure> {
    val branch = parent.parent as? KtWhenExpression
    val site = branch?.let { context.site(it, endpoint, ValueRole.ExpressionResult) }
    if (branch == null || parent.expression !== value || site == null)
        obligations += CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY
    else schedule(item, branch, site, ValueTransferKind.BRANCH_ALTERNATIVE)

    return Refinement.Refined(Unit)
}

internal fun ImmutableCallbackEnumeration.block(
    item: ImmutableCallbackPending,
    value: KtExpression,
    parent: KtBlockExpression,
): Refinement<Unit, CallbackInvocationFlowFailure> {
    when (val position = tryBranchResultPosition(value)) {
        is TryBranchResultPosition.Result -> {
            val proof =
                when (
                    val admitted =
                        NativeTryBranchResult.admit(
                            value,
                            position,
                            summaries.observation,
                            context.scope.request.budget.resources.workAllowance,
                        )
                ) {
                    is Refinement.Refined -> admitted.value
                    is Refinement.Rejected -> return obligation(admitted.failure.callbackTryFailure())
                }
            val site =
                context.site(position.enclosing, item.value.destination.enclosing, ValueRole.ExpressionResult)
                    ?: return obligation(CallbackInvocationFlowCause.UNRESOLVED_ARGUMENT_MAPPING)
            schedule(item, position.enclosing, site, ValueTransferKind.BRANCH_ALTERNATIVE, proof)
            return Refinement.Refined(Unit)
        }
        TryBranchResultPosition.Discarded -> {
            retain(ImmutableCallbackInvocationUse.Unused(item.value))
            return Refinement.Refined(Unit)
        }
        TryBranchResultPosition.Unavailable -> Unit
    }
    if (parent.statements.lastOrNull() !== value) retain(ImmutableCallbackInvocationUse.Unused(item.value))
    else
        when (parent.parent) {
            is KtContainerNodeForControlStructureBody,
            is KtWhenEntry -> pending.addFirst(item.copy(expression = parent, visited = item.visited + item.expression))
            // The last statement is the result of the lambda, so the code that runs the lambda receives the value.
            is KtFunctionLiteral -> return obligation(CallbackInvocationFlowCause.RETURNED_CALLBACK)
            else -> retain(ImmutableCallbackInvocationUse.Unused(item.value))
        }
    return Refinement.Refined(Unit)
}

internal fun ImmutableCallbackEnumeration.default(
    item: ImmutableCallbackPending,
    value: KtExpression,
    endpoint: RelationEndpoint.Resolved,
): Refinement<Unit, CallbackInvocationFlowFailure> {
    when (val binding = IntellijCallbackBindingReader(context, endpoint.evidence).prepareExpression(value)) {
        is CallbackBindingPreparation.Prepared -> {
            if (binding.value.origin !is PreparedCallbackOrigin.Default) {
                obligations += CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY
                return Refinement.Refined(Unit)
            }
            when (
                val flow =
                    IntellijImmutableCallbackFlowReader(context, summaries)
                        .readDefault(binding.value, item.value.origin, item.value)
            ) {
                is Refinement.Refined -> {
                    include(flow.value)
                }
                is Refinement.Rejected -> return flow
            }
        }
        is CallbackBindingPreparation.Unavailable -> obligation(binding.cause)
        is CallbackBindingPreparation.ContractRejected -> return Refinement.Rejected(binding.cause)
        is CallbackBindingPreparation.DeferredDependency,
        is CallbackBindingPreparation.DependencyContract,
        is CallbackBindingPreparation.Direct -> obligations += CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY
    }

    return Refinement.Refined(Unit)
}
