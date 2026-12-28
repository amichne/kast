@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.protocol.contract.CallbackDeclaredRuleEvidenceDocument
import io.github.amichne.kast.protocol.contract.CallbackEvidenceClassDocument
import io.github.amichne.kast.protocol.contract.CallbackInPlaceProofDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleReferenceDocument
import io.github.amichne.kast.protocol.contract.RelationCallerAttributionDocument
import io.github.amichne.kast.protocol.contract.RelationFactDocument
import io.github.amichne.kast.protocol.contract.admits
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

@Serializable
internal data class RelationFactWireDocument(
    val meaning: RelationKindWireDocument,
    val source: SymbolWireDocument,
    val target: SymbolWireDocument,
    val occurrence: RelationOccurrenceWireDocument,
    val provenance: RelationProvenanceWireDocument,
    val coverage: RelationFactCoverageWireDocument,
    val attribution: RelationCallerAttributionWireDocument,
)

/** Why the source of a call fact is a caller of its target; `lexical` for every fact that is not a callback edge. */
@Serializable
@JsonClassDiscriminator("kind")
internal sealed interface RelationCallerAttributionWireDocument {
    @Serializable @SerialName("LEXICAL") data object Lexical : RelationCallerAttributionWireDocument

    @Serializable
    @SerialName("CALLBACK_INVOKER")
    data class CallbackInvoker(
        val rule: QueryCallbackEffectRuleReferenceDocument,
        @Required
        @EncodeDefault(EncodeDefault.Mode.ALWAYS)
        @SerialName("evidence_class")
        val evidence: CallbackDeclaredRuleEvidenceDocument = CallbackDeclaredRuleEvidenceDocument.DECLARED_RULE,
    ) : RelationCallerAttributionWireDocument

    @Serializable
    @SerialName("CALLBACK_IN_PLACE")
    data class CallbackInPlace(
        val proof: CallbackInPlaceProofWireDocument,
        @SerialName("evidence_class") val evidence: CallbackEvidenceClassDocument,
    ) : RelationCallerAttributionWireDocument

    @Serializable
    @SerialName("CALLBACK_DEFERRED")
    data class CallbackDeferred(@SerialName("evidence_class") val evidence: CallbackEvidenceClassDocument) :
        RelationCallerAttributionWireDocument
}

@Serializable
@JsonClassDiscriminator("kind")
internal sealed interface CallbackInPlaceProofWireDocument {
    /** The one proof kind; its name is this proof's `kind` on the wire. */
    val kind: io.github.amichne.kast.protocol.contract.InPlaceProofKind

    @Serializable
    @SerialName("COMPILER_SCAN")
    data object CompilerScan : CallbackInPlaceProofWireDocument {
        override val kind
            get() = io.github.amichne.kast.protocol.contract.InPlaceProofKind.COMPILER_SCAN
    }

    @Serializable
    @SerialName("BINARY_CONTRACT")
    data object BinaryContract : CallbackInPlaceProofWireDocument {
        override val kind
            get() = io.github.amichne.kast.protocol.contract.InPlaceProofKind.BINARY_CONTRACT
    }

    @Serializable
    @SerialName("DECLARED_EFFECT")
    data class DeclaredEffect(val rule: QueryCallbackEffectRuleReferenceDocument) : CallbackInPlaceProofWireDocument {
        override val kind
            get() = io.github.amichne.kast.protocol.contract.InPlaceProofKind.DECLARED_EFFECT
    }
}

internal fun RelationFactDocument.toWireDocument(): RelationFactWireDocument =
    RelationFactWireDocument(
        meaning = meaning.toRelationWireDocument(),
        source = source.toWireDocument(),
        target = target.toWireDocument(),
        occurrence =
            RelationOccurrenceWireDocument(
                occurrence.candidateSelector.value,
                occurrence.file.value,
                occurrence.range.toWireDocument(),
            ),
        provenance = provenance.toWireDocument(),
        coverage = coverage.toWireDocument(),
        attribution = attribution.toWireDocument(),
    )

internal fun RelationFactWireDocument.toContract(): WireDocumentConversion<RelationFactDocument> =
    combineConverted(
        first = source.toContract(),
        second = target.toContract(),
        third = occurrence.toContract(),
        fourth = attribution.toContract(),
    ) { source, target, occurrence, attribution ->
        RelationFactDocument(
            meaning = meaning.toRelationContract(),
            source = source,
            target = target,
            occurrence = occurrence,
            provenance = provenance.toContract(),
            coverage = coverage.toContract(),
            attribution = attribution,
        )
    }

internal fun RelationCallerAttributionDocument.toWireDocument(): RelationCallerAttributionWireDocument =
    when (this) {
        RelationCallerAttributionDocument.Lexical -> RelationCallerAttributionWireDocument.Lexical
        is RelationCallerAttributionDocument.CallbackInvoker ->
            RelationCallerAttributionWireDocument.CallbackInvoker(rule)
        is RelationCallerAttributionDocument.CallbackInPlace ->
            RelationCallerAttributionWireDocument.CallbackInPlace(
                when (val proof = proof) {
                    CallbackInPlaceProofDocument.CompilerScan -> CallbackInPlaceProofWireDocument.CompilerScan
                    CallbackInPlaceProofDocument.BinaryContract -> CallbackInPlaceProofWireDocument.BinaryContract
                    is CallbackInPlaceProofDocument.DeclaredEffect ->
                        CallbackInPlaceProofWireDocument.DeclaredEffect(proof.rule)
                },
                evidence,
            )
        is RelationCallerAttributionDocument.CallbackDeferred ->
            RelationCallerAttributionWireDocument.CallbackDeferred(evidence)
    }

/** A row that claims stronger evidence than its proof gives is not a row that Kast produces. */
internal fun RelationCallerAttributionWireDocument.toContract():
    WireDocumentConversion<RelationCallerAttributionDocument> =
    when (this) {
        RelationCallerAttributionWireDocument.Lexical ->
            WireDocumentConversion.Converted(RelationCallerAttributionDocument.Lexical)
        is RelationCallerAttributionWireDocument.CallbackInvoker ->
            WireDocumentConversion.Converted(RelationCallerAttributionDocument.CallbackInvoker(rule))
        is RelationCallerAttributionWireDocument.CallbackInPlace -> {
            val proof = proof.toContract()
            if (proof.admits(evidence))
                WireDocumentConversion.Converted(RelationCallerAttributionDocument.CallbackInPlace(proof, evidence))
            else WireDocumentConversion.Rejected
        }
        is RelationCallerAttributionWireDocument.CallbackDeferred ->
            WireDocumentConversion.Converted(RelationCallerAttributionDocument.CallbackDeferred(evidence))
    }

private fun CallbackInPlaceProofWireDocument.toContract(): CallbackInPlaceProofDocument =
    when (this) {
        CallbackInPlaceProofWireDocument.CompilerScan -> CallbackInPlaceProofDocument.CompilerScan
        CallbackInPlaceProofWireDocument.BinaryContract -> CallbackInPlaceProofDocument.BinaryContract
        is CallbackInPlaceProofWireDocument.DeclaredEffect -> CallbackInPlaceProofDocument.DeclaredEffect(rule)
    }
