package io.github.amichne.kast.protocol.wire.presentation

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
    @SerialName("CALLBACK_EFFECT_PACK_REJECTED")
    data class CallbackEffectPackRejected(
        val cause: io.github.amichne.kast.protocol.contract.QueryCallbackEffectPackFailureDocument
    ) : QueryRejectionCliDocument

    @Serializable
    @SerialName("IMPACT_PRESENTATION_REJECTED")
    data class ImpactPresentationRejected(
        val cause: io.github.amichne.kast.protocol.contract.ImpactPresentationFailureDocument
    ) : QueryRejectionCliDocument

    @Serializable @SerialName("workspace-not-ready") data object WorkspaceNotReady : QueryRejectionCliDocument

    @Serializable
    @SerialName("reference-rejected")
    data class ReferenceRejected(
        val path: String,
        @Serializable(with = QueryReferenceRejectionCliSerializer::class)
        val reason: io.github.amichne.kast.protocol.contract.QueryReferenceRejectionReason,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("authority_mismatch")
        val authorityMismatch: io.github.amichne.kast.protocol.contract.ReferenceAuthorityMismatch? = null,
    ) : QueryRejectionCliDocument

    @Serializable
    @SerialName("source-rejected")
    data class SourceRejected(
        @io.github.amichne.kast.protocol.contract.ProtocolAllowedValues("constructor")
        @Serializable(with = QueryDeclarationKindCliSerializer::class)
        val kind: io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument,
        @Serializable(with = QuerySourceRejectionCliSerializer::class)
        val reason: io.github.amichne.kast.protocol.contract.QuerySourceRejectionReason,
    ) : QueryRejectionCliDocument

    @Serializable
    @SerialName("execution-rejected")
    data class ExecutionRejected(
        @Serializable(with = QueryExecutionRejectionCliSerializer::class)
        val reason: io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
    ) : QueryRejectionCliDocument
}

internal fun QueryRunRejection.toCliDocument(): QueryRejectionCliDocument =
    when (this) {
        is QueryRunRejection.CompletionUnsupported -> QueryRejectionCliDocument.CompletionUnsupported(this)
        is QueryRunRejection.CompletionUnproven -> QueryRejectionCliDocument.CompletionUnproven(toCompletionCli())
        is QueryRunRejection.ImpactSourceRejected -> QueryRejectionCliDocument.ImpactSourceRejected(cause)
        is QueryRunRejection.CallbackEffectPackRejected -> QueryRejectionCliDocument.CallbackEffectPackRejected(cause)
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
        is QueryRunRejection.ExecutionRejected -> QueryRejectionCliDocument.ExecutionRejected(reason)
    }
