@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.protocol.contract.CallbackInPlaceProofDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleReferenceDocument
import io.github.amichne.kast.protocol.contract.RelationCallerAttributionDocument
import io.github.amichne.kast.protocol.contract.RelationFactDocument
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
    data class CallbackInvoker(val rule: QueryCallbackEffectRuleReferenceDocument) :
        RelationCallerAttributionWireDocument

    @Serializable
    @SerialName("CALLBACK_IN_PLACE")
    data class CallbackInPlace(val proof: CallbackInPlaceProofWireDocument) : RelationCallerAttributionWireDocument

    @Serializable @SerialName("CALLBACK_DEFERRED") data object CallbackDeferred : RelationCallerAttributionWireDocument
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
        source.toContract(),
        target.toContract(),
        occurrence.toContract(),
    ) { source, target, occurrence ->
        RelationFactDocument(
            meaning = meaning.toRelationContract(),
            source = source,
            target = target,
            occurrence = occurrence,
            provenance = provenance.toContract(),
            coverage = coverage.toContract(),
            attribution = attribution.toContract(),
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
                }
            )
        RelationCallerAttributionDocument.CallbackDeferred -> RelationCallerAttributionWireDocument.CallbackDeferred
    }

internal fun RelationCallerAttributionWireDocument.toContract(): RelationCallerAttributionDocument =
    when (this) {
        RelationCallerAttributionWireDocument.Lexical -> RelationCallerAttributionDocument.Lexical
        is RelationCallerAttributionWireDocument.CallbackInvoker ->
            RelationCallerAttributionDocument.CallbackInvoker(rule)
        is RelationCallerAttributionWireDocument.CallbackInPlace ->
            RelationCallerAttributionDocument.CallbackInPlace(
                when (val proof = proof) {
                    CallbackInPlaceProofWireDocument.CompilerScan -> CallbackInPlaceProofDocument.CompilerScan
                    CallbackInPlaceProofWireDocument.BinaryContract -> CallbackInPlaceProofDocument.BinaryContract
                    is CallbackInPlaceProofWireDocument.DeclaredEffect ->
                        CallbackInPlaceProofDocument.DeclaredEffect(proof.rule)
                }
            )
        RelationCallerAttributionWireDocument.CallbackDeferred -> RelationCallerAttributionDocument.CallbackDeferred
    }
