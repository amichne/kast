@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
sealed interface ImpactLocalVersionDocument {
    @Serializable @SerialName("UNVERSIONED") data object Unversioned : ImpactLocalVersionDocument

    @Serializable
    @SerialName("DEFINED")
    data class Defined(
        val declaration: ImpactSourceRangeDocument,
        val block: ImpactSourceRangeDocument,
        val definition: ImpactSourceRangeDocument,
        val rhs: ImpactSourceRangeDocument,
        val end: ImpactLocalLifetimeEndDocument,
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        val origin: ImpactLocalOriginDocument = ImpactLocalOriginDocument.StraightLine,
    ) : ImpactLocalVersionDocument
}

@Serializable
sealed interface ImpactLocalLifetimeEndDocument {
    @Serializable
    @SerialName("NEXT_WRITE")
    data class NextWrite(val range: ImpactSourceRangeDocument, val rhs: ImpactSourceRangeDocument) :
        ImpactLocalLifetimeEndDocument

    @Serializable
    @SerialName("CAPTURED_WRITE")
    data class CapturedWrite(val write: ImpactCapturedAssignmentDocument) : ImpactLocalLifetimeEndDocument

    @Serializable
    @SerialName("BLOCK_END")
    data class BlockEnd(val range: ImpactSourceRangeDocument) : ImpactLocalLifetimeEndDocument
}

internal fun ImpactValueSiteReferenceDocument.admitsLocalVersion(): Boolean {
    val version = localVersion
    if (version !is ImpactLocalVersionDocument.Defined) return true
    if (executionOwner != ImpactExecutionOwnerDocument.Declaration || !version.admitsDefinition(enclosing)) return false
    if (conditions.values.any { it.refinesAnotherDefinition(enclosing, version) }) return false
    return when (role) {
        ImpactValueRoleDocument.LocalBinding -> range == version.definition
        ImpactValueRoleDocument.LocalRead ->
            version.origin is ImpactCapturedAssignmentDocument && version.admitsLocalRead(range)
        else -> false
    }
}

private fun ImpactValueConditionDocument.refinesAnotherDefinition(
    enclosing: ImpactDeclarationReferenceDocument,
    current: ImpactLocalVersionDocument.Defined,
): Boolean =
    this is ImpactValueConditionDocument.StableLocal &&
        origin.execution.enclosing == enclosing &&
        version.declaration == current.declaration &&
        version != current

private val ImpactLocalVersionDocument.Defined.completion: ImpactSourceRangeDocument?
    get() =
        when (val source = origin) {
            ImpactLocalOriginDocument.StraightLine -> definition
            is ImpactCapturedAssignmentDocument -> source.callback?.contract?.occurrenceRange
        }

private fun ImpactLocalVersionDocument.Defined.admitsDefinition(host: ImpactDeclarationReferenceDocument): Boolean {
    if (!host.range.containsExecutionRange(block) || !block.containsExecutionRange(declaration)) return false
    if (!block.containsExecutionRange(definition) || !definition.containsExecutionRange(rhs)) return false
    if (definition != declaration && declaration.end.value > definition.start.value) return false
    return admitsOrigin(host) && admitsEnd(host)
}

private fun ImpactLocalVersionDocument.Defined.admitsOrigin(host: ImpactDeclarationReferenceDocument): Boolean =
    when (origin) {
        ImpactLocalOriginDocument.StraightLine -> true
        is ImpactCapturedAssignmentDocument ->
            definition == origin.assignment && rhs == origin.producer.range && origin.admits(host, declaration, block)
    }

private fun ImpactLocalVersionDocument.Defined.admitsEnd(host: ImpactDeclarationReferenceDocument): Boolean {
    val completed = completion
    if (completed == null) return false
    return when (val limit = end) {
        is ImpactLocalLifetimeEndDocument.BlockEnd -> limit.range == block
        is ImpactLocalLifetimeEndDocument.NextWrite ->
            block.containsExecutionRange(limit.range) &&
                completed.end.value <= limit.range.start.value &&
                limit.range.containsExecutionRange(limit.rhs)
        is ImpactLocalLifetimeEndDocument.CapturedWrite -> {
            val next = limit.write.callback
            next != null &&
                limit.write.admits(host, declaration, block) &&
                completed.end.value <= next.contract.occurrenceRange.start.value
        }
    }
}

internal fun ImpactCompilerTransferDocument.admitsLocalVersions(): Boolean {
    if (!source.admitsLocalVersion() || !target.admitsLocalVersion()) return false
    val definition = target.localVersion
    if (
        source.localVersion == ImpactLocalVersionDocument.Unversioned &&
            definition == ImpactLocalVersionDocument.Unversioned
    )
        return true
    if (source.enclosing != target.enclosing) return false
    if (kind == ImpactTransferKindDocument.LOCAL_READ) return admitsVersionedRead()
    return when (definition) {
        ImpactLocalVersionDocument.Unversioned -> source.executionOwner == target.executionOwner
        is ImpactLocalVersionDocument.Defined ->
            kind == ImpactTransferKindDocument.LOCAL_BINDING && admitsDefinitionTransfer(definition)
    }
}

private fun ImpactCompilerTransferDocument.admitsDefinitionTransfer(
    definition: ImpactLocalVersionDocument.Defined
): Boolean =
    when (val origin = definition.origin) {
        ImpactLocalOriginDocument.StraightLine ->
            source.executionOwner == target.executionOwner && definition.rhs.containsExecutionRange(source.range)
        is ImpactCapturedAssignmentDocument -> evidence == origin
    }

private fun ImpactCompilerTransferDocument.admitsVersionedRead(): Boolean {
    val version = source.localVersion
    if (version !is ImpactLocalVersionDocument.Defined || source.role != ImpactValueRoleDocument.LocalBinding)
        return false
    if (source.executionOwner != target.executionOwner) return false
    if (version.origin is ImpactCapturedAssignmentDocument && evidence != ImpactTransferEvidenceDocument.Direct)
        return false
    val expected =
        if (version.origin is ImpactCapturedAssignmentDocument) version else ImpactLocalVersionDocument.Unversioned
    return target.role == ImpactValueRoleDocument.LocalRead &&
        target.localVersion == expected &&
        version.admitsLocalRead(target.range)
}

internal fun ImpactLocalVersionDocument.admitsLocalRead(range: ImpactSourceRangeDocument): Boolean {
    if (this !is ImpactLocalVersionDocument.Defined) return true
    val completed = completion
    if (completed == null || range.start.value < completed.end.value) return false
    return when (val limit = end) {
        is ImpactLocalLifetimeEndDocument.BlockEnd -> range.end.value <= limit.range.end.value
        is ImpactLocalLifetimeEndDocument.NextWrite ->
            range.end.value <= limit.range.start.value || limit.rhs.containsExecutionRange(range)
        is ImpactLocalLifetimeEndDocument.CapturedWrite -> limit.write.admitsPriorRead(range)
    }
}
