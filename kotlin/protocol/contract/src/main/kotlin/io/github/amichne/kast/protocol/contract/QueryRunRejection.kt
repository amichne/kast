@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.KeepGeneratedSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Exact finite request, execution and presentation failures share one canonical outcome owner. */
sealed interface QueryRunRejection : QueryRunFailure {
    @Serializable
    @SerialName("COMPLETION_UNSUPPORTED")
    data class CompletionUnsupported(
        val model: QueryStaticModelDocument,
        val reason: QueryCompletionUnsupportedReason,
    ) : QueryRunRejection

    data class CompletionUnproven(
        val model: QueryStaticModelDocument,
        val cause: QueryCompletionCauseDocument,
        val originalCoverage: QueryCompletionCoverageDocument,
        val stop: QueryInvocationStop,
        val evidence: QueryCompletionEvidenceDocument,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.ALWAYS)
        val policyProgress: QueryCompletionPolicyProgressDocument = QueryCompletionPolicyProgressDocument.EvidenceOnly,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val originalFailure: QueryOriginalFailureDocument? = null,
        val diagnosticReadId: QueryDiagnosticReadIdentity? = null,
    ) : QueryRunRejection {
        val reason
            get() = cause.reason

        val callbackGraphFailure
            get() = (cause as? QueryCompletionCauseDocument.CallbackGraphUnproven)?.graphFailure
    }

    @Serializable
    @SerialName("IMPACT_EXECUTION")
    data class ImpactExecutionRejected(val cause: ImpactExecutionFailureDocument) : QueryOriginalFailureDocument

    @Serializable
    @SerialName("IMPACT_SOURCE")
    data class ImpactSourceRejected(val cause: QueryImpactSourceFailureDocument) : QueryOriginalFailureDocument

    @Serializable
    @SerialName("IMPACT_PRESENTATION")
    data class ImpactPresentationRejected(val cause: ImpactPresentationFailureDocument) : QueryOriginalFailureDocument

    @Serializable @SerialName("WORKSPACE_NOT_READY") data object WorkspaceNotReady : QueryOriginalFailureDocument

    /** A selected declared effect set could not be loaded or applied; Kast never answers without it. */
    @Serializable
    @SerialName("DECLARED_EFFECT_SET")
    data class DeclaredEffectSetRejected(val cause: QueryDeclaredEffectSetFailureDocument) :
        QueryOriginalFailureDocument

    @Serializable(with = QueryReferenceRejectedSerializer::class)
    @KeepGeneratedSerializer
    @SerialName("REFERENCE")
    data class ReferenceRejected
    private constructor(
        val position: ProtocolOffset,
        val reason: QueryReferenceRejectionReason,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("authority_mismatch")
        val authorityMismatch: ReferenceAuthorityMismatch? = null,
    ) : QueryOriginalFailureDocument {
        constructor(position: ProtocolOffset, reason: QueryReferenceRejectionReason) : this(position, reason, null)

        companion object {
            fun staleAuthority(position: ProtocolOffset, mismatch: ReferenceAuthorityMismatch): ReferenceRejected =
                ReferenceRejected(position, QueryReferenceRejectionReason.STALE_AUTHORITY, mismatch)

            fun admit(
                position: ProtocolOffset,
                reason: QueryReferenceRejectionReason,
                mismatch: ReferenceAuthorityMismatch?,
            ): Refinement<ReferenceRejected, QueryReferenceEvidenceFailure> =
                if (mismatch != null && reason != QueryReferenceRejectionReason.STALE_AUTHORITY)
                    Refinement.Rejected(QueryReferenceEvidenceFailure.MISMATCH_REQUIRES_STALE_AUTHORITY)
                else Refinement.Refined(ReferenceRejected(position, reason, mismatch))
        }
    }

    @Serializable(with = QueryStepReferenceRejectedSerializer::class)
    @KeepGeneratedSerializer
    @SerialName("STEP_REFERENCE")
    data class StepReferenceRejected
    private constructor(
        @SerialName("step_position") val stepPosition: ProtocolOffset,
        @SerialName("reference_position") val referencePosition: ProtocolOffset,
        val reason: QueryReferenceRejectionReason,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("authority_mismatch")
        val authorityMismatch: ReferenceAuthorityMismatch? = null,
    ) : QueryOriginalFailureDocument {
        constructor(
            stepPosition: ProtocolOffset,
            referencePosition: ProtocolOffset,
            reason: QueryReferenceRejectionReason,
        ) : this(stepPosition, referencePosition, reason, null)

        companion object {
            fun fromReference(step: ProtocolOffset, reference: ReferenceRejected): StepReferenceRejected =
                StepReferenceRejected(step, reference.position, reference.reason, reference.authorityMismatch)
        }
    }

    @Serializable
    @SerialName("SOURCE")
    data class SourceRejected(
        val kind: QueryDeclarationKindDocument,
        val reason: QuerySourceRejectionReason,
    ) : QueryOriginalFailureDocument

    /**
     * A key source did not select exactly one declaration. For an ambiguous key, each candidate has the key. Otherwise
     * the candidates are the declarations found with its kind and simple name, and those with its qualified name are
     * first. [omittedCandidates] counts the ones that the list leaves out.
     */
    @Serializable
    @SerialName("DECLARATION_KEY")
    data class DeclarationKeyRejected(
        val key: DeclarationKeyDocument,
        val reason: DeclarationKeyRejectionReason,
        val candidates: BoundedProtocolList<DeclarationKeyCandidateDocument>,
        @ProtocolIntegerConstraint(minimum = 0) @SerialName("omitted_candidates") val omittedCandidates: Int,
    ) : QueryOriginalFailureDocument

    /**
     * [unimportedSourceRoots] names the roots of a [QueryExecutionRejectionDocument.DISCOVERY_SOURCE_ROOT_NOT_IMPORTED]
     * rejection and is absent for every other reason; [sourceRootsNotImported] and [admit] keep the two together.
     */
    @Serializable
    @SerialName("EXECUTION")
    @ConsistentCopyVisibility
    data class ExecutionRejected
    private constructor(
        val reason: QueryExecutionRejectionDocument,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("unimported_source_roots")
        val unimportedSourceRoots: QueryUnimportedSourceRootsDocument? = null,
    ) : QueryOriginalFailureDocument {
        constructor(reason: QueryExecutionRejectionDocument) : this(reason, null)

        companion object {
            fun sourceRootsNotImported(roots: QueryUnimportedSourceRootsDocument): ExecutionRejected =
                ExecutionRejected(QueryExecutionRejectionDocument.DISCOVERY_SOURCE_ROOT_NOT_IMPORTED, roots)

            fun admit(
                reason: QueryExecutionRejectionDocument,
                roots: QueryUnimportedSourceRootsDocument?,
            ): Refinement<ExecutionRejected, QueryExecutionRejectionEvidenceFailure> {
                val named = reason == QueryExecutionRejectionDocument.DISCOVERY_SOURCE_ROOT_NOT_IMPORTED
                return when {
                    named && roots == null ->
                        Refinement.Rejected(QueryExecutionRejectionEvidenceFailure.SOURCE_ROOTS_REQUIRED)
                    !named && roots != null ->
                        Refinement.Rejected(QueryExecutionRejectionEvidenceFailure.SOURCE_ROOTS_UNEXPECTED)
                    else -> Refinement.Refined(ExecutionRejected(reason, roots))
                }
            }
        }
    }
}
