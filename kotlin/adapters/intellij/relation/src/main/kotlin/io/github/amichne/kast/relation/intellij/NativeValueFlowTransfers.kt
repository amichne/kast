package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiElement
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.ReviewedValueTransfer
import io.github.amichne.kast.relation.contract.ValueConditions
import io.github.amichne.kast.relation.contract.ValueFlowExpressionKind
import io.github.amichne.kast.relation.contract.ValueFlowObligation
import io.github.amichne.kast.relation.contract.ValueFlowRejection
import io.github.amichne.kast.relation.contract.ValueFlowRequest
import io.github.amichne.kast.relation.contract.ValueFlowStep
import io.github.amichne.kast.relation.contract.ValueFlowStopLocation
import io.github.amichne.kast.relation.contract.ValueFlowUnsupportedCause
import io.github.amichne.kast.relation.contract.ValueImplementationDispatch
import io.github.amichne.kast.relation.contract.ValueLocalVersion
import io.github.amichne.kast.relation.contract.ValueRole
import io.github.amichne.kast.relation.contract.ValueSite
import io.github.amichne.kast.relation.contract.ValueTransfer
import io.github.amichne.kast.relation.contract.ValueTransferEvidence
import io.github.amichne.kast.relation.contract.ValueTransferKind
import io.github.amichne.kast.relation.contract.stopLocation
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation

/**
 * Stores one native read's compiler transfers, model applications, and obligations under its detached capacity grant.
 */
internal class NativeValueFlowTransfers(
    private val request: ValueFlowRequest,
    private val owner: PsiElement,
    private val scope: CompiledRelationScope,
    private val observation: IntellijReadObservation,
) {
    val stringConstructions = mutableListOf<io.github.amichne.kast.relation.contract.ValueStringConstruction>()
    private val emitted = mutableListOf<ValueTransfer>()
    private val reviewed = mutableListOf<ReviewedValueTransfer>()
    val reviewedEdges: List<ReviewedValueTransfer>
        get() = reviewed

    private val unresolved = mutableListOf<ValueFlowObligation>()
    val edges: List<ValueTransfer>
        get() = emitted

    val obligations: List<ValueFlowObligation>
        get() = unresolved

    val resultCount: Int
        get() = edges.size + reviewed.size

    fun adoptReviewed(result: Refinement<ReviewedValueTransfer, ValueFlowUnsupportedCause>) {
        val transfer =
            when (result) {
                is Refinement.Refined -> result.value
                is Refinement.Rejected -> {
                    unresolved(result.failure)
                    return
                }
            }
        if (transfer in reviewed) return
        if (resultCount >= request.budget.outputResults.value) {
            unresolved(ValueFlowUnsupportedCause.RESULT_LIMIT_REACHED)
            return
        }
        val bytes =
            ValueFlowStep.detachedByteCount(request.source, scope.request, edges, obligations, reviewed + transfer)
                .value
        if (!request.budget.permitsReturnedBytes(bytes + reservedValueObligationBytes(request.source))) {
            unresolved(ValueFlowUnsupportedCause.BYTE_LIMIT_REACHED)
            return
        }
        reviewed += transfer
        observation.count(IntellijReadCounter.VALUE_REVIEWED_TRANSFERS)
    }

    fun adopt(result: Refinement<ValueTransfer, ValueFlowUnsupportedCause>) {
        when (result) {
            is Refinement.Refined -> emitTarget(result.value.target, result.value.kind, result.value.evidence)
            is Refinement.Rejected -> unresolved(result.failure)
        }
    }

    fun emit(
        element: PsiElement,
        role: ValueRole,
        kind: ValueTransferKind,
        evidence: ValueTransferEvidence = ValueTransferEvidence.Direct,
        conditions: ValueConditions = request.source.conditions,
        localVersion: ValueLocalVersion = ValueLocalVersion.Unversioned,
    ) {
        when (val result = target(element, role, localVersion, conditions)) {
            is Refinement.Refined -> emitTarget(result.value, kind, evidence)
            is Refinement.Rejected -> unresolvedAt(result.failure, element)
        }
    }

    private fun target(
        element: PsiElement,
        role: ValueRole,
        localVersion: ValueLocalVersion,
        conditions: ValueConditions,
    ): Refinement<ValueSite, ValueFlowUnsupportedCause> {
        when (valueNativeOwnership(element, owner)) {
            NativeValueOwnership.ADMITTED -> Unit
            NativeValueOwnership.NESTED -> return Refinement.Rejected(ValueFlowUnsupportedCause.NESTED_EXECUTION)
            NativeValueOwnership.UNAVAILABLE ->
                return Refinement.Rejected(ValueFlowUnsupportedCause.UNSUPPORTED_EXPRESSION)
        }
        val file = element.containingFile.virtualFile
        if (!scope.nativeScope.contains(file)) return Refinement.Rejected(ValueFlowUnsupportedCause.OUTSIDE_DOMAIN)
        val range =
            when (val result = nativeRange(element)) {
                is Refinement.Refined -> result.value
                is Refinement.Rejected -> return result
            }
        return when (
            val result =
                ValueSite.fromCompiler(
                    enclosing = request.source.enclosing,
                    range = range,
                    role = role,
                    executionOwner =
                        (localVersion as? ValueLocalVersion.Defined)?.execution ?: request.source.executionOwner,
                    valuePath = request.source.valuePath,
                    callStack = request.source.callStack,
                    conditions = conditions,
                    localVersion = localVersion,
                )
        ) {
            is Refinement.Refined -> result
            is Refinement.Rejected -> Refinement.Rejected(ValueFlowUnsupportedCause.UNSUPPORTED_EXPRESSION)
        }
    }

    fun emitTarget(
        target: ValueSite,
        kind: ValueTransferKind,
        evidence: ValueTransferEvidence = ValueTransferEvidence.Direct,
    ) {
        when (
            val transfer =
                ValueTransfer.fromCompiler(source = request.source, target = target, kind = kind, evidence = evidence)
        ) {
            is Refinement.Refined -> {
                if (transfer.value !in edges) {
                    if (resultCount >= request.budget.outputResults.value) {
                        unresolved(ValueFlowUnsupportedCause.RESULT_LIMIT_REACHED)
                        return
                    }
                    val bytes =
                        ValueFlowStep.detachedByteCount(
                                source = request.source,
                                domain = scope.request,
                                transfers = edges + transfer.value,
                                obligations = obligations,
                                reviewedTransfers = reviewed,
                            )
                            .value
                    if (!request.budget.permitsReturnedBytes(bytes + reservedValueObligationBytes(request.source))) {

                        unresolved(ValueFlowUnsupportedCause.BYTE_LIMIT_REACHED)
                        return
                    }
                    emitted += transfer.value
                    observation.count(IntellijReadCounter.VALUE_FLOW_TRANSFERS)
                }
            }
            is Refinement.Rejected -> unresolved(ValueFlowUnsupportedCause.UNSUPPORTED_EXPRESSION)
        }
    }

    /**
     * The element whose range is the read's source. A stop that no narrower element names is at this expression: the
     * read examined it and found no fact that follows the value further.
     */
    private val subject: PsiElement? by lazy { owner.exactRetainedValueElement(request.source.range) }

    /** A stop that names no narrower expression. An expression stop names the source expression; a grant stop none. */
    fun unresolved(cause: ValueFlowUnsupportedCause) {
        val at = subject
        when {
            cause.stopLocation == ValueFlowStopLocation.GRANT || at == null ->
                record(ValueFlowObligation(request.source, cause))
            else -> unresolvedAt(cause, at)
        }
    }

    /** A failed inventory can stop in the shared permit or in callback admission. Both report one grant stop. */
    fun unresolvedLocalVersion(cause: ValueFlowUnsupportedCause, element: PsiElement) {
        if (cause.stopLocation == ValueFlowStopLocation.GRANT) unresolved(cause) else unresolvedAt(cause, element)
    }

    fun unresolvedAt(cause: ValueFlowUnsupportedCause, element: PsiElement) {
        when (recordEvidence(nativeValueObligation(request.source, cause, element, subject))) {
            is Refinement.Refined -> Unit
            is Refinement.Rejected -> unresolved(ValueFlowUnsupportedCause.BYTE_LIMIT_REACHED)
        }
    }

    fun unresolvedStringConversion(
        failure: NativeStringConversionFailure,
        expression: org.jetbrains.kotlin.psi.KtExpression,
    ) {
        when (failure) {
            is NativeStringConversionFailure.Unavailable -> unresolvedAt(failure.cause, expression.parent)
            is NativeStringConversionFailure.Selected ->
                when (
                    val obligation =
                        ValueFlowObligation.fromStringConversion(
                            request.source,
                            failure.cause,
                            failure.selection,
                            sourceValueRange(expression.parent),
                            sourceValueRange(expression),
                        )
                ) {
                    is Refinement.Refined ->
                        when (recordEvidence(obligation.value)) {
                            is Refinement.Refined -> Unit
                            is Refinement.Rejected -> unresolved(ValueFlowUnsupportedCause.BYTE_LIMIT_REACHED)
                        }
                    is Refinement.Rejected -> unresolvedAt(failure.cause, expression.parent)
                }
        }
    }

    fun unresolvedCallbackInput(
        failure: NativeCallbackInputFailure,
        element: PsiElement,
    ): Refinement<Unit, ValueFlowRejection> {
        val obligation =
            when (val admitted = nativeCallbackInputObligation(request.source, failure, element)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return Refinement.Rejected(ValueFlowRejection.STALE_SITE)
            }
        return recordEvidence(obligation)
    }

    fun unresolvedImplementation(
        cause: ValueFlowUnsupportedCause,
        dispatch: ValueImplementationDispatch,
    ): Refinement<Unit, ValueFlowRejection> {
        val obligation =
            when (val value = ValueFlowObligation.fromImplementation(request.source, cause, dispatch)) {
                is Refinement.Refined -> value.value
                is Refinement.Rejected -> return Refinement.Rejected(ValueFlowRejection.STALE_SITE)
            }
        return recordEvidence(obligation)
    }

    private fun recordEvidence(obligation: ValueFlowObligation): Refinement<Unit, ValueFlowRejection> {
        val bytes =
            ValueFlowStep.detachedByteCount(
                    source = request.source,
                    domain = scope.request,
                    transfers = edges,
                    obligations = (obligations + obligation).distinct(),
                    reviewedTransfers = reviewed,
                )
                .value
        if (!request.budget.permitsReturnedBytes(bytes + reservedValueObligationBytes(request.source))) {

            return Refinement.Rejected(ValueFlowRejection.GRANT_TOO_SMALL)
        }
        record(obligation)
        return Refinement.Refined(Unit)
    }

    private fun record(obligation: ValueFlowObligation) {
        if (obligation !in obligations) {
            unresolved += obligation
            observation.count(IntellijReadCounter.VALUE_FLOW_OBLIGATIONS)
        }
    }
}

private fun nativeRange(element: PsiElement): Refinement<ExactDeclarationTextRange, ValueFlowUnsupportedCause> =
    when (val range = ExactDeclarationTextRange.parse(element.textRange.startOffset, element.textRange.endOffset)) {
        is Refinement.Refined -> range
        is Refinement.Rejected -> Refinement.Rejected(ValueFlowUnsupportedCause.UNSUPPORTED_EXPRESSION)
    }

/**
 * The stop of [source] at [element], with that expression's kind and range. An element that the source's declaration
 * does not hold, as in another file, falls back to [subject], the source's own expression. Only a stop without any
 * expression of its own declaration keeps no evidence.
 */
internal fun nativeValueObligation(
    source: ValueSite,
    cause: ValueFlowUnsupportedCause,
    element: PsiElement,
    subject: PsiElement? = null,
): ValueFlowObligation =
    nativeExpressionObligation(source, cause, element)
        ?: subject?.let { nativeExpressionObligation(source, cause, it) }
        ?: ValueFlowObligation(source, cause)

private fun nativeExpressionObligation(
    source: ValueSite,
    cause: ValueFlowUnsupportedCause,
    element: PsiElement,
): ValueFlowObligation? {
    if (element.containingFile?.virtualFile?.path != source.enclosing.file.stableValue) return null
    val kind =
        when (val result = ValueFlowExpressionKind.fromCompiler(element.javaClass.simpleName)) {
            is Refinement.Refined -> result.value
            is Refinement.Rejected -> return null
        }
    val range =
        when (val result = nativeRange(element)) {
            is Refinement.Refined -> result.value
            is Refinement.Rejected -> return null
        }
    return when (val result = ValueFlowObligation.fromExpression(source, cause, kind, range)) {
        is Refinement.Refined -> result.value
        is Refinement.Rejected -> null
    }
}
