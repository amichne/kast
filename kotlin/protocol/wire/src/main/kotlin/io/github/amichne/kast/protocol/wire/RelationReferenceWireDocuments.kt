package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.protocol.contract.RelationOwnershipUnavailableCauseDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceContextDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceOccurrenceDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceOwnershipDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceUsageDocument
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class RelationReferenceOccurrenceWireDocument(
    val target: SymbolWireDocument,
    val meaning: RelationKindWireDocument,
    val occurrence: RelationOccurrenceWireDocument,
    val context: RelationReferenceContextDocument,
    val usage: RelationReferenceUsageDocument,
    val ownership: RelationReferenceOwnershipWireDocument,
    val provenance: RelationProvenanceWireDocument,
    val coverage: RelationFactCoverageWireDocument,
)

@Serializable
internal sealed interface RelationReferenceOwnershipWireDocument {
    @Serializable
    @SerialName("DECLARATION_OWNED")
    data class DeclarationOwned(val declaration: SymbolWireDocument) : RelationReferenceOwnershipWireDocument

    @Serializable
    @SerialName("LOCAL_DECLARATION_OWNED")
    data class LocalDeclarationOwned(val local: SymbolWireDocument, val enclosing: SymbolWireDocument) :
        RelationReferenceOwnershipWireDocument

    @Serializable
    @SerialName("FILE_SCOPED")
    data class FileScoped(val context: RelationReferenceContextDocument) : RelationReferenceOwnershipWireDocument

    @Serializable
    @SerialName("UNAVAILABLE")
    data class Unavailable(val cause: RelationOwnershipUnavailableCauseDocument) :
        RelationReferenceOwnershipWireDocument
}

internal fun RelationReferenceOccurrenceDocument.toWireDocument() =
    RelationReferenceOccurrenceWireDocument(
        target = target.toWireDocument(),
        meaning = meaning.toRelationWireDocument(),
        occurrence =
            RelationOccurrenceWireDocument(
                occurrence.candidateSelector.value,
                occurrence.file.value,
                occurrence.range.toWireDocument(),
            ),
        context = context,
        usage = usage,
        ownership =
            when (val proof = ownership) {
                is RelationReferenceOwnershipDocument.DeclarationOwned ->
                    RelationReferenceOwnershipWireDocument.DeclarationOwned(proof.declaration.toWireDocument())
                is RelationReferenceOwnershipDocument.LocalDeclarationOwned ->
                    RelationReferenceOwnershipWireDocument.LocalDeclarationOwned(
                        proof.local.toWireDocument(),
                        proof.enclosing.toWireDocument(),
                    )
                is RelationReferenceOwnershipDocument.FileScoped ->
                    RelationReferenceOwnershipWireDocument.FileScoped(proof.context)
                is RelationReferenceOwnershipDocument.Unavailable ->
                    RelationReferenceOwnershipWireDocument.Unavailable(proof.cause)
            },
        provenance = provenance.toWireDocument(),
        coverage = coverage.toWireDocument(),
    )

internal fun RelationReferenceOccurrenceWireDocument.toContract():
    WireDocumentConversion<RelationReferenceOccurrenceDocument> =
    combineConverted(target.toContract(), occurrence.toContract(), ownership.toContract()) { target, location, owner ->
        RelationReferenceOccurrenceDocument(
            target = target,
            meaning = meaning.toRelationContract(),
            occurrence = location,
            context = context,
            usage = usage,
            ownership = owner,
            provenance = provenance.toContract(),
            coverage = coverage.toContract(),
        )
    }

private fun RelationReferenceOwnershipWireDocument.toContract():
    WireDocumentConversion<RelationReferenceOwnershipDocument> =
    when (this) {
        is RelationReferenceOwnershipWireDocument.DeclarationOwned ->
            declaration.toContract().mapConverted {
                RelationReferenceOwnershipDocument.DeclarationOwned(it)
            }
        is RelationReferenceOwnershipWireDocument.LocalDeclarationOwned ->
            combineConverted(local.toContract(), enclosing.toContract()) { local, enclosing ->
                RelationReferenceOwnershipDocument.LocalDeclarationOwned(local, enclosing)
            }
        is RelationReferenceOwnershipWireDocument.FileScoped ->
            WireDocumentConversion.Converted(RelationReferenceOwnershipDocument.FileScoped(context))
        is RelationReferenceOwnershipWireDocument.Unavailable ->
            WireDocumentConversion.Converted(RelationReferenceOwnershipDocument.Unavailable(cause))
    }
