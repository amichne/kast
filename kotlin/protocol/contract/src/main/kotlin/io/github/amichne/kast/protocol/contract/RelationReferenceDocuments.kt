package io.github.amichne.kast.protocol.contract

@kotlinx.serialization.Serializable
enum class RelationReferenceContextDocument {
    IMPORT,
    ALIASED_IMPORT,
    TYPE,
    CODE,
    CALLABLE_REFERENCE,
    LABEL,
    COMPANION,
    FILE_ANNOTATION,
}

@kotlinx.serialization.Serializable
enum class RelationReferenceUsageDocument {
    CALL,
    FUNCTION_VALUE,
    DOCUMENTATION,
    MENTION,
}

@kotlinx.serialization.Serializable
enum class RelationOwnershipUnavailableCauseDocument {
    UNSUPPORTED_DECLARATION,
    UNRESOLVED_DECLARATION,
    ENCLOSING_DECLARATION_UNAVAILABLE,
}

sealed interface RelationReferenceOwnershipDocument {
    data class DeclarationOwned(val declaration: SymbolDocument) : RelationReferenceOwnershipDocument

    /** [local] owns the occurrence and has no qualified identity; [enclosing] is the nearest qualified container. */
    data class LocalDeclarationOwned(val local: SymbolDocument, val enclosing: SymbolDocument) :
        RelationReferenceOwnershipDocument

    data class FileScoped(val context: RelationReferenceContextDocument) : RelationReferenceOwnershipDocument

    data class Unavailable(val cause: RelationOwnershipUnavailableCauseDocument) : RelationReferenceOwnershipDocument
}

data class RelationReferenceOccurrenceDocument(
    val target: SymbolDocument,
    val meaning: RelationKindDocument,
    val occurrence: RelationOccurrenceDocument,
    val context: RelationReferenceContextDocument,
    val usage: RelationReferenceUsageDocument,
    val ownership: RelationReferenceOwnershipDocument,
    val provenance: RelationProvenanceDocument,
    val coverage: RelationFactCoverageDocument,
)

val EmptyReferenceObservations: BoundedProtocolList<RelationReferenceOccurrenceDocument> =
    (BoundedProtocolList.create(emptyList<RelationReferenceOccurrenceDocument>())
            as io.github.amichne.kast.kernel.Refinement.Refined)
        .value
