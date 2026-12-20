@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

@Serializable
@JsonClassDiscriminator("type")
sealed interface ImpactLocalOriginDocument {
    @Serializable @SerialName("STRAIGHT_LINE") data object StraightLine : ImpactLocalOriginDocument
}

/** The retained edge and definition name the same producer, including its selected in-place execution. */
@Serializable
@SerialName("CAPTURED_ASSIGNMENT")
data class ImpactCapturedAssignmentDocument(
    val declaration: ImpactSourceRangeDocument,
    val assignment: ImpactSourceRangeDocument,
    val producer: ImpactInvocationReferenceDocument,
) : ImpactTransferEvidenceDocument, ImpactLocalOriginDocument {
    internal val callback: ImpactDeclaredCallbackValueBindingDocument?
        get() = (producer.executionOwner as? ImpactExecutionOwnerDocument.DeclaredCallback)?.binding

    internal fun admits(
        host: ImpactDeclarationReferenceDocument,
        local: ImpactSourceRangeDocument,
        block: ImpactSourceRangeDocument,
    ): Boolean {
        val selected = callback
        if (selected == null || !selected.admits(host)) return false
        val contract = selected.contract
        if (!contract.admitsCapturedScope()) return false
        if (declaration != local || declaration.end.value > contract.occurrenceRange.start.value) return false
        if (
            !block.containsExecutionRange(contract.occurrenceRange) ||
                !selected.body.range.containsExecutionRange(assignment)
        )
            return false
        if (!producer.isOnBasis(host.basis) || !producer.callable.validValueDeclaration()) return false
        return assignment.start.value < producer.range.start.value && assignment.end == producer.range.end
    }

    internal fun admitsTransfer(
        source: ImpactValueSiteReferenceDocument,
        target: ImpactValueSiteReferenceDocument,
        kind: ImpactTransferKindDocument,
    ): Boolean {
        val version = target.localVersion
        if (kind != ImpactTransferKindDocument.LOCAL_BINDING || target.role != ImpactValueRoleDocument.LocalBinding)
            return false
        if (version !is ImpactLocalVersionDocument.Defined || version.origin != this) return false
        if (source.role != ImpactValueRoleDocument.ExpressionResult || source.range != producer.range) return false
        if (source.enclosing != target.enclosing || source.executionOwner != producer.executionOwner) return false
        return source.valuePath == target.valuePath &&
            source.callStack.hasSameCallStackIdentity(target.callStack) &&
            source.conditions == target.conditions
    }

    internal fun admitsPriorRead(read: ImpactSourceRangeDocument): Boolean {
        val selected = callback
        if (selected == null) return false
        val range = selected.contract.occurrenceRange
        if (read.end.value <= range.start.value) return true
        val body = selected.body.range
        return range.containsExecutionRange(read) &&
            (read.end.value <= body.start.value || read.start.value >= body.end.value)
    }
}
