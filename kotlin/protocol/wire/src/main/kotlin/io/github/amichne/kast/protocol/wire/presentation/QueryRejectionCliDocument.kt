package io.github.amichne.kast.protocol.wire.presentation

import io.github.amichne.kast.protocol.contract.DeclarationKeyCandidateDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyRejectionReason
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal sealed interface QueryRejectionCliDocument {
    @Serializable
    @SerialName("COMPLETION_UNSUPPORTED")
    data class CompletionUnsupported(val detail: QueryRunRejection.CompletionUnsupported) : QueryRejectionCliDocument

    @Serializable
    @SerialName("COMPLETION_UNPROVEN")
    data class CompletionUnproven(val detail: QueryCompletionRejectionCliDocument) : QueryRejectionCliDocument

    @Serializable
    @SerialName("IMPACT_EXECUTION_REJECTED")
    data class ImpactExecutionRejected(
        val cause: io.github.amichne.kast.protocol.contract.ImpactExecutionFailureDocument
    ) : QueryRejectionCliDocument

    @Serializable
    @SerialName("IMPACT_SOURCE_REJECTED")
    data class ImpactSourceRejected(
        val cause: io.github.amichne.kast.protocol.contract.QueryImpactSourceFailureDocument
    ) : QueryRejectionCliDocument

    @Serializable
    @SerialName("DECLARED_EFFECT_SET_REJECTED")
    data class DeclaredEffectSetRejected(
        val cause: io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetFailureDocument
    ) : QueryRejectionCliDocument

    @Serializable
    @SerialName("IMPACT_PRESENTATION_REJECTED")
    data class ImpactPresentationRejected(
        val cause: io.github.amichne.kast.protocol.contract.ImpactPresentationFailureDocument
    ) : QueryRejectionCliDocument

    @Serializable @SerialName("WORKSPACE_NOT_READY") data object WorkspaceNotReady : QueryRejectionCliDocument

    @Serializable
    @SerialName("REFERENCE_REJECTED")
    data class ReferenceRejected(
        val path: String,
        @Serializable(with = QueryReferenceRejectionCliSerializer::class)
        val reason: io.github.amichne.kast.protocol.contract.QueryReferenceRejectionReason,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("authority_mismatch")
        val authorityMismatch: io.github.amichne.kast.protocol.contract.ReferenceAuthorityMismatch? = null,
    ) : QueryRejectionCliDocument

    @Serializable
    @SerialName("SOURCE_REJECTED")
    data class SourceRejected(
        @io.github.amichne.kast.protocol.contract.ProtocolAllowedValues("CONSTRUCTOR")
        @Serializable(with = QueryDeclarationKindCliSerializer::class)
        val kind: io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument,
        @Serializable(with = QuerySourceRejectionCliSerializer::class)
        val reason: io.github.amichne.kast.protocol.contract.QuerySourceRejectionReason,
    ) : QueryRejectionCliDocument

    @Serializable
    @SerialName("DECLARATION_KEY_REJECTED")
    data class DeclarationKeyRejected(
        val key: DeclarationKeyDocument,
        val reason: DeclarationKeyRejectionReason,
        val candidates: List<DeclarationKeyCandidateDocument>,
        @io.github.amichne.kast.protocol.contract.ProtocolIntegerConstraint(minimum = 0)
        @SerialName("omitted_candidates")
        val omittedCandidates: Int,
    ) : QueryRejectionCliDocument

    /**
     * A `discovery-source-root-not-imported` rejection names each unimported root that holds source, relative to the
     * workspace, and the command after which the next query imports the workspace again.
     */
    @Serializable
    @SerialName("EXECUTION_REJECTED")
    data class ExecutionRejected(
        @Serializable(with = QueryExecutionRejectionCliSerializer::class)
        val reason: io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("unimported_source_roots")
        val unimportedSourceRoots: List<String>? = null,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("recovery_command")
        val recoveryCommand: String? = null,
    ) : QueryRejectionCliDocument {
        companion object {
            fun from(rejection: QueryRunRejection.ExecutionRejected): ExecutionRejected =
                when (val named = rejection.unimportedSourceRoots) {
                    null -> ExecutionRejected(rejection.reason)
                    else ->
                        ExecutionRejected(
                            rejection.reason,
                            named.roots.map { it.value },
                            named.recoveryCommand,
                        )
                }
        }
    }
}

internal fun QueryRunRejection.toCliDocument(): QueryRejectionCliDocument =
    when (this) {
        is QueryRunRejection.CompletionUnsupported -> QueryRejectionCliDocument.CompletionUnsupported(this)
        is QueryRunRejection.CompletionUnproven -> QueryRejectionCliDocument.CompletionUnproven(toCompletionCli())
        is QueryRunRejection.ImpactSourceRejected -> QueryRejectionCliDocument.ImpactSourceRejected(cause)
        is QueryRunRejection.DeclaredEffectSetRejected -> QueryRejectionCliDocument.DeclaredEffectSetRejected(cause)
        is QueryRunRejection.ImpactExecutionRejected -> QueryRejectionCliDocument.ImpactExecutionRejected(cause)
        is QueryRunRejection.ImpactPresentationRejected -> QueryRejectionCliDocument.ImpactPresentationRejected(cause)
        QueryRunRejection.WorkspaceNotReady -> QueryRejectionCliDocument.WorkspaceNotReady
        is QueryRunRejection.ReferenceRejected ->
            QueryRejectionCliDocument.ReferenceRejected(
                "from.values[${position.value}]",
                reason,
                authorityMismatch,
            )
        is QueryRunRejection.StepReferenceRejected ->
            QueryRejectionCliDocument.ReferenceRejected(
                "steps[${stepPosition.value}].input.values[${referencePosition.value}]",
                reason,
                authorityMismatch,
            )
        is QueryRunRejection.SourceRejected ->
            QueryRejectionCliDocument.SourceRejected(
                kind,
                reason,
            )
        is QueryRunRejection.DeclarationKeyRejected ->
            QueryRejectionCliDocument.DeclarationKeyRejected(
                key = key,
                reason = reason,
                candidates = candidates.values,
                omittedCandidates = omittedCandidates,
            )
        is QueryRunRejection.ExecutionRejected -> QueryRejectionCliDocument.ExecutionRejected.from(this)
    }
