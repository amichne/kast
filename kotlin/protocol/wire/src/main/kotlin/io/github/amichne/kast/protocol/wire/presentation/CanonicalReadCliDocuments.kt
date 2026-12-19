@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire.presentation

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.CallbackInPlaceProofDocument
import io.github.amichne.kast.protocol.contract.DiagnosticCheckFailure
import io.github.amichne.kast.protocol.contract.DiagnosticCheckQualification
import io.github.amichne.kast.protocol.contract.DiagnosticCheckResult
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleReferenceDocument
import io.github.amichne.kast.protocol.contract.RelationCallerAttributionDocument
import io.github.amichne.kast.protocol.contract.RelationFactDocument
import io.github.amichne.kast.protocol.contract.SourceRangeDocument
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

object CanonicalReadCliDocuments {
    fun projectDiagnostics(
        outcome: OperationOutcome<DiagnosticCheckResult, DiagnosticCheckQualification, DiagnosticCheckFailure>
    ): ProjectedOperationOutcome = CanonicalDiagnosticCliDocuments.project(outcome)
}

@Serializable
data class RelationFactCliDocument(
    val meaning: String,
    val source: SymbolCliDocument,
    val target: SymbolCliDocument,
    val occurrence: RelationOccurrenceCliDocument,
    val provenance: String,
    val coverage: String,
    val attribution: RelationCallerAttributionCliDocument,
)

/** Why the source of a caller fact is its caller; `lexical` for every fact that is not a callback edge. */
@Serializable
@JsonClassDiscriminator("kind")
sealed interface RelationCallerAttributionCliDocument {
    @Serializable @SerialName("LEXICAL") data object Lexical : RelationCallerAttributionCliDocument

    @Serializable
    @SerialName("CALLBACK_INVOKER")
    data class CallbackInvoker(val rule: QueryCallbackEffectRuleReferenceDocument) :
        RelationCallerAttributionCliDocument

    @Serializable
    @SerialName("CALLBACK_IN_PLACE")
    data class CallbackInPlace(val proof: CallbackInPlaceProofCliDocument) : RelationCallerAttributionCliDocument

    @Serializable @SerialName("CALLBACK_DEFERRED") data object CallbackDeferred : RelationCallerAttributionCliDocument
}

@Serializable
@JsonClassDiscriminator("kind")
sealed interface CallbackInPlaceProofCliDocument {
    /** The one proof kind; its name is this proof's `kind` on the wire. */
    val kind: io.github.amichne.kast.protocol.contract.InPlaceProofKind

    @Serializable
    @SerialName("COMPILER_SCAN")
    data object CompilerScan : CallbackInPlaceProofCliDocument {
        override val kind
            get() = io.github.amichne.kast.protocol.contract.InPlaceProofKind.COMPILER_SCAN
    }

    @Serializable
    @SerialName("BINARY_CONTRACT")
    data object BinaryContract : CallbackInPlaceProofCliDocument {
        override val kind
            get() = io.github.amichne.kast.protocol.contract.InPlaceProofKind.BINARY_CONTRACT
    }

    @Serializable
    @SerialName("DECLARED_EFFECT")
    data class DeclaredEffect(val rule: QueryCallbackEffectRuleReferenceDocument) : CallbackInPlaceProofCliDocument {
        override val kind
            get() = io.github.amichne.kast.protocol.contract.InPlaceProofKind.DECLARED_EFFECT
    }
}

@Serializable
data class RelationOccurrenceCliDocument(
    @SerialName("candidate_selector") val candidateSelector: String,
    @Serializable(with = io.github.amichne.kast.protocol.contract.WorkspaceFileSerializer::class) val file: String,
    val range: SourceRangeCliDocument,
)

fun RelationFactDocument.toCliDocument(): RelationFactCliDocument =
    RelationFactCliDocument(
        meaning.name,
        source.toCliDocument(),
        target.toCliDocument(),
        RelationOccurrenceCliDocument(
            occurrence.candidateSelector.value,
            occurrence.file.value,
            occurrence.range.toReadCliDocument(),
        ),
        provenance.name,
        coverage.name,
        attribution.toCliDocument(),
    )

fun RelationCallerAttributionDocument.toCliDocument(): RelationCallerAttributionCliDocument =
    when (this) {
        RelationCallerAttributionDocument.Lexical -> RelationCallerAttributionCliDocument.Lexical
        is RelationCallerAttributionDocument.CallbackInvoker ->
            RelationCallerAttributionCliDocument.CallbackInvoker(rule)
        is RelationCallerAttributionDocument.CallbackInPlace ->
            RelationCallerAttributionCliDocument.CallbackInPlace(
                when (val proof = proof) {
                    CallbackInPlaceProofDocument.CompilerScan -> CallbackInPlaceProofCliDocument.CompilerScan
                    CallbackInPlaceProofDocument.BinaryContract -> CallbackInPlaceProofCliDocument.BinaryContract
                    is CallbackInPlaceProofDocument.DeclaredEffect ->
                        CallbackInPlaceProofCliDocument.DeclaredEffect(proof.rule)
                }
            )
        RelationCallerAttributionDocument.CallbackDeferred -> RelationCallerAttributionCliDocument.CallbackDeferred
    }

private fun SourceRangeDocument.toReadCliDocument() = SourceRangeCliDocument(startInclusive.value, endExclusive.value)
