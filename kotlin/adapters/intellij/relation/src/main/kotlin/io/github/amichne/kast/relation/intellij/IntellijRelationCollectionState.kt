package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadTermination

/** Closed native provider termination; only [Terminal] can prove exact enumeration. */
sealed interface IntellijRelationTermination {
    data object Terminal : IntellijRelationTermination

    data class TerminalIncomplete(val limitations: Set<RelationLimitation>) : IntellijRelationTermination

    data class Resumable(val limitations: Set<RelationLimitation>) : IntellijRelationTermination

    /**
     * The search knew before its read that it cannot reach every use, and the request accepts only a complete answer,
     * so it read nothing.
     */
    data class Refused(val limitations: Set<RelationLimitation>) : IntellijRelationTermination

    companion object {
        /** A halted provider can resume. An exhausted one is terminal, and complete only without limitations. */
        internal fun after(
            provider: ProviderTermination,
            limitations: Set<RelationLimitation>,
        ): IntellijRelationTermination =
            when (provider) {
                ProviderTermination.HALTED -> Resumable(limitations)
                ProviderTermination.TERMINAL -> if (limitations.isEmpty()) Terminal else TerminalIncomplete(limitations)
            }
    }
}

internal enum class IntellijRelationProviderItemAdmission {
    READY,
    HALTED,
}

internal enum class IntellijRelationProviderEnumerationAdmission {
    READY,
    HALTED,
}

/** A collector-owned stop already retains its cause; only an unexplained provider stop needs a diagnosis. */
internal enum class IntellijRelationInventoryCompletion {
    EXHAUSTED,
    STOPPED,
    PROVIDER_INCOMPLETE,
}

internal enum class IntellijRelationCollectionState {
    COLLECTING,
    HALTED,
    ENUMERATION_LIMIT,
    CONTRACT_REJECTED,
}

internal fun IntellijRelationCollectionState.inventoryCompletion(
    providerExhausted: Boolean,
    admitExhausted: () -> IntellijRelationProviderEnumerationAdmission,
): IntellijRelationInventoryCompletion =
    when (this) {
        IntellijRelationCollectionState.COLLECTING ->
            when {
                !providerExhausted -> IntellijRelationInventoryCompletion.PROVIDER_INCOMPLETE
                admitExhausted() == IntellijRelationProviderEnumerationAdmission.READY ->
                    IntellijRelationInventoryCompletion.EXHAUSTED
                else -> IntellijRelationInventoryCompletion.STOPPED
            }
        IntellijRelationCollectionState.HALTED,
        IntellijRelationCollectionState.ENUMERATION_LIMIT,
        IntellijRelationCollectionState.CONTRACT_REJECTED -> IntellijRelationInventoryCompletion.STOPPED
    }

internal const val MAX_NATIVE_RELATION_CANDIDATES = 10_000

internal fun RelationLimitation.observedTermination(): IntellijReadTermination =
    when (this) {
        RelationLimitation.RESULT_LIMIT_REACHED -> IntellijReadTermination.RESULT_LIMIT
        RelationLimitation.BYTE_LIMIT_REACHED -> IntellijReadTermination.BYTE_LIMIT
        RelationLimitation.WORK_LIMIT_REACHED -> IntellijReadTermination.WORK_LIMIT
        RelationLimitation.TIME_LIMIT_REACHED -> IntellijReadTermination.TIME_LIMIT
        RelationLimitation.DUMB_MODE_TRANSITION -> IntellijReadTermination.INDEXING
        RelationLimitation.UNRESOLVED_TARGET -> IntellijReadTermination.RELATION_UNRESOLVED_TARGET
        RelationLimitation.UNSUPPORTED_ITEM -> IntellijReadTermination.RELATION_UNSUPPORTED_ITEM
        RelationLimitation.PROVIDER_FAILURE -> IntellijReadTermination.PROVIDER_FAILURE
        RelationLimitation.PROVIDER_INCOMPLETE -> IntellijReadTermination.RELATION_PROVIDER_INCOMPLETE
        RelationLimitation.PROVIDER_STALLED -> IntellijReadTermination.RELATION_PROVIDER_STALLED
        RelationLimitation.CANDIDATE_LIMIT_REACHED -> IntellijReadTermination.CANDIDATE_CAP
        RelationLimitation.RETENTION_LIMIT_REACHED -> IntellijReadTermination.RETENTION_LIMIT
        RelationLimitation.PARTITION_INVENTORY_UNAVAILABLE -> IntellijReadTermination.RELATION_PROVIDER_INCOMPLETE
        RelationLimitation.SOURCE_NOT_IMPORTED -> IntellijReadTermination.SOURCE_NOT_IMPORTED
    }
