@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CompilerReceiverDocument
import io.github.amichne.kast.protocol.contract.CompilerSignatureDocument
import io.github.amichne.kast.protocol.contract.CompilerSymbolEvidenceDocument
import io.github.amichne.kast.protocol.contract.CompilerTypeParameterCountDocument
import io.github.amichne.kast.protocol.contract.LocalDeclarationAddressDocument
import io.github.amichne.kast.protocol.contract.LocalDeclarationFileDocument
import io.github.amichne.kast.protocol.contract.LocalDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.LocalPropertyMutabilityDocument
import io.github.amichne.kast.protocol.contract.ProtocolCount
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.RelationFactCoverageDocument
import io.github.amichne.kast.protocol.contract.RelationFactDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.RelationOccurrenceDocument
import io.github.amichne.kast.protocol.contract.RelationProvenanceDocument
import io.github.amichne.kast.protocol.contract.SourceRangeDocument
import io.github.amichne.kast.protocol.contract.SymbolDocument
import io.github.amichne.kast.protocol.contract.SymbolKindDocument
import io.github.amichne.kast.protocol.contract.SymbolQualifiedIdentityDocument
import io.github.amichne.kast.protocol.contract.TraversalDepthDocument
import io.github.amichne.kast.protocol.contract.TraversalRecordDocument
import io.github.amichne.kast.protocol.contract.WorkspaceFileSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class RelationFactWireDocument(
    val meaning: RelationKindWireDocument,
    val source: SymbolWireDocument,
    val target: SymbolWireDocument,
    val occurrence: RelationOccurrenceWireDocument,
    val provenance: RelationProvenanceWireDocument,
    val coverage: RelationFactCoverageWireDocument,
)

@Serializable
internal data class RelationOccurrenceWireDocument(
    val candidateSelector: String,
    @Serializable(with = WorkspaceFileSerializer::class) val file: String,
    val range: SourceRangeWireDocument,
)

@Serializable
internal enum class RelationProvenanceWireDocument {
    @SerialName("k2-authored-source") K2_AUTHORED_SOURCE,
    @SerialName("k2-generated-source") K2_GENERATED_SOURCE,
    @SerialName("k2-project-library") K2_PROJECT_LIBRARY,
}

@Serializable
internal enum class RelationFactCoverageWireDocument {
    @SerialName("exact-compiler-confirmed") EXACT_COMPILER_CONFIRMED
}

@Serializable
internal data class TraversalRecordWireDocument(
    val depth: Int,
    val relation: RelationFactWireDocument,
)

@Serializable
internal data class SymbolWireDocument(
    val selector: String,
    val kind: SymbolKindWireDocument,
    val name: String,
    val qualifiedIdentity: String?,
    @Serializable(with = WorkspaceFileSerializer::class) val file: String,
    val range: SourceRangeWireDocument,
    val compilerEvidence: CompilerSymbolEvidenceWireDocument,
)

@Serializable
internal data class CompilerSymbolEvidenceWireDocument(
    val identity: String,
    val signature: CompilerSignatureWireDocument,
)

@Serializable
internal sealed interface CompilerSignatureWireDocument {
    @Serializable
    @SerialName("function")
    data class Function(
        val qualifiedIdentity: String,
        val receiver: CompilerReceiverWireDocument,
        val contextReceivers: List<String>,
        val valueParameters: List<String>,
        val typeParameterCount: Int,
    ) : CompilerSignatureWireDocument

    @Serializable
    @SerialName("property")
    data class Property(
        val qualifiedIdentity: String,
        val receiver: CompilerReceiverWireDocument,
        val contextReceivers: List<String>,
        val returnType: String,
    ) : CompilerSignatureWireDocument

    @Serializable
    @SerialName("LOCAL_FUNCTION")
    data class LocalFunction(
        val address: LocalDeclarationAddressWireDocument,
        val receiver: CompilerReceiverWireDocument,
        @io.github.amichne.kast.protocol.contract.ProtocolCollectionConstraint(maximumItems = 1000)
        val contextReceivers: List<String>,
        @io.github.amichne.kast.protocol.contract.ProtocolCollectionConstraint(maximumItems = 1000)
        val valueParameters: List<String>,
        @io.github.amichne.kast.protocol.contract.ProtocolIntegerConstraint(minimum = 0, maximum = 2147483647)
        val typeParameterCount: Int,
        @io.github.amichne.kast.protocol.contract.ProtocolStringConstraint(minimumLength = 1, maximumLength = 1048576)
        val returnType: String,
    ) : CompilerSignatureWireDocument

    @Serializable
    @SerialName("LOCAL_PROPERTY")
    data class LocalProperty(
        val address: LocalDeclarationAddressWireDocument,
        @io.github.amichne.kast.protocol.contract.ProtocolStringConstraint(minimumLength = 1, maximumLength = 1048576)
        val returnType: String,
        val mutability: LocalPropertyMutabilityWireDocument,
    ) : CompilerSignatureWireDocument

    @Serializable
    @SerialName("ANONYMOUS_OBJECT")
    data class AnonymousObject(
        val address: LocalDeclarationAddressWireDocument,
        @io.github.amichne.kast.protocol.contract.ProtocolCollectionConstraint(maximumItems = 1000)
        val supertypes: List<String>,
    ) : CompilerSignatureWireDocument

    @Serializable
    @SerialName("type-alias")
    data class TypeAlias(val qualifiedIdentity: String) : CompilerSignatureWireDocument

    @Serializable
    @SerialName("class-like")
    data class ClassLike(val qualifiedIdentity: String) : CompilerSignatureWireDocument
}

@Serializable
internal data class LocalDeclarationAddressWireDocument(
    val file: LocalDeclarationFileWireDocument,
    val kind: LocalDeclarationKindWireDocument,
    val range: SourceRangeWireDocument,
    @io.github.amichne.kast.protocol.contract.ProtocolStringConstraint(
        minimumLength = 1,
        maximumLength = 4096,
        pattern = "^canonical-signature-sha256-v1\\|[0-9a-f]{64}$",
    )
    val ownerIdentity: String,
    val ownerRange: SourceRangeWireDocument,
    @io.github.amichne.kast.protocol.contract.ProtocolCollectionConstraint(
        maximumItems = io.github.amichne.kast.protocol.contract.MAX_PROTOCOL_ITEMS
    )
    val lexicalOwners: List<SourceRangeWireDocument>,
)

@Serializable
internal sealed interface LocalDeclarationFileWireDocument {
    @Serializable
    @SerialName("WORKSPACE")
    data class Workspace(@Serializable(with = WorkspaceFileSerializer::class) val path: String) :
        LocalDeclarationFileWireDocument

    @Serializable @SerialName("EXTERNAL") data class External(val url: String) : LocalDeclarationFileWireDocument
}

@Serializable
internal enum class LocalDeclarationKindWireDocument {
    FUNCTION,
    PROPERTY,
    ANONYMOUS_OBJECT,
}

@Serializable
internal enum class LocalPropertyMutabilityWireDocument {
    VAL,
    VAR,
}

@Serializable
internal sealed interface CompilerReceiverWireDocument {
    @Serializable @SerialName("absent") data object Absent : CompilerReceiverWireDocument

    @Serializable @SerialName("present") data class Present(val compilerType: String) : CompilerReceiverWireDocument
}

@Serializable
internal data class SourceRangeWireDocument(
    @io.github.amichne.kast.protocol.contract.ProtocolIntegerConstraint(minimum = 0, maximum = 2147483647)
    val startInclusive: Int,
    @io.github.amichne.kast.protocol.contract.ProtocolIntegerConstraint(minimum = 1, maximum = 2147483647)
    val endExclusive: Int,
)

@Serializable
internal enum class SymbolCategoryWireDocument {
    @SerialName("file") FILE,
    @SerialName("class") CLASS,
    @SerialName("symbol") SYMBOL,
}

@Serializable
internal enum class SymbolDiscoveryMatchWireDocument {
    @SerialName("fuzzy") FUZZY,
    @SerialName("exact-name") EXACT_NAME,
}

@Serializable
internal enum class SymbolKindWireDocument {
    @SerialName("classlike") CLASSLIKE,
    @SerialName("constructor") CONSTRUCTOR,
    @SerialName("function") FUNCTION,
    @SerialName("property") PROPERTY,
    @SerialName("type-alias") TYPE_ALIAS,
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
        )
    }

internal fun RelationOccurrenceWireDocument.toContract(): WireDocumentConversion<RelationOccurrenceDocument> =
    combineConverted(
        candidateSelector.toProtocolText(),
        file.toProtocolText(),
        range.toContract(),
        ::RelationOccurrenceDocument,
    )

internal fun TraversalRecordDocument.toWireDocument(): TraversalRecordWireDocument =
    TraversalRecordWireDocument(depth.value, relation.toWireDocument())

internal fun TraversalRecordWireDocument.toContract(): WireDocumentConversion<TraversalRecordDocument> =
    combineConverted(
        TraversalDepthDocument.parse(depth).toWireDocumentConversion(),
        relation.toContract(),
        ::TraversalRecordDocument,
    )

internal fun SymbolDocument.toWireDocument() =
    SymbolWireDocument(
        selector.value,
        kind.toWireDocument(),
        name.value,
        when (val identity = qualifiedIdentity) {
            is SymbolQualifiedIdentityDocument.Available -> identity.value.value
            SymbolQualifiedIdentityDocument.Unavailable -> null
        },
        file.value,
        range.toWireDocument(),
        compilerEvidence.toWireDocument(),
    )

/**
 * Proof transition: `SymbolWireDocument -> WireDocumentConversion<SymbolDocument>`. Establishes an exact symbol with a
 * closed qualified-identity state and valid range; raw symbol primitives exist only at this wire boundary.
 */
internal fun SymbolWireDocument.toContract(): WireDocumentConversion<SymbolDocument> =
    combineConverted(
            selector.toProtocolText(),
            name.toProtocolText(),
            qualifiedIdentity.toQualifiedIdentity(),
            file.toProtocolText(),
            range.toContract(),
        ) { selector, name, qualifiedIdentity, file, range ->
            AdmittedSymbolFields(selector, name, qualifiedIdentity, file, range)
        }
        .flatMapConverted { fields ->
            compilerEvidence.toContract().mapConverted { evidence ->
                SymbolDocument.create(
                        fields.selector,
                        kind.toContract(),
                        fields.name,
                        fields.qualifiedIdentity,
                        fields.file,
                        fields.range,
                        evidence,
                    )
                    .toWireDocumentConversion()
            }
        }
        .flattenConverted()

private data class AdmittedSymbolFields(
    val selector: ProtocolText,
    val name: ProtocolText,
    val qualifiedIdentity: SymbolQualifiedIdentityDocument,
    val file: ProtocolText,
    val range: SourceRangeDocument,
)

internal fun CompilerSymbolEvidenceDocument.toWireDocument(): CompilerSymbolEvidenceWireDocument =
    CompilerSymbolEvidenceWireDocument(identity.value, signature.toWireDocument())

internal fun CompilerSymbolEvidenceWireDocument.toContract(): WireDocumentConversion<CompilerSymbolEvidenceDocument> =
    combineConverted(
            identity.toProtocolText(),
            signature.toContract(),
        ) { identity, signature ->
            identity to signature
        }
        .flatMapConverted { (identity, signature) ->
            CompilerSymbolEvidenceDocument.restore(identity, signature).toWireDocumentConversion()
        }

internal fun CompilerSignatureDocument.toWireDocument(): CompilerSignatureWireDocument =
    when (this) {
        is CompilerSignatureDocument.Function ->
            CompilerSignatureWireDocument.Function(
                qualifiedIdentity.value,
                receiver.toWireDocument(),
                contextReceivers.values.map(ProtocolText::value),
                valueParameters.values.map(ProtocolText::value),
                typeParameterCount.value,
            )
        is CompilerSignatureDocument.Property ->
            CompilerSignatureWireDocument.Property(
                qualifiedIdentity.value,
                receiver.toWireDocument(),
                contextReceivers.values.map(ProtocolText::value),
                returnType.value,
            )
        is CompilerSignatureDocument.LocalFunction ->
            CompilerSignatureWireDocument.LocalFunction(
                address.toWireDocument(),
                receiver.toWireDocument(),
                contextReceivers.values.map(ProtocolText::value),
                valueParameters.values.map(ProtocolText::value),
                typeParameterCount.value,
                returnType.value,
            )
        is CompilerSignatureDocument.LocalProperty ->
            CompilerSignatureWireDocument.LocalProperty(
                address.toWireDocument(),
                returnType.value,
                when (mutability) {
                    LocalPropertyMutabilityDocument.VAL -> LocalPropertyMutabilityWireDocument.VAL
                    LocalPropertyMutabilityDocument.VAR -> LocalPropertyMutabilityWireDocument.VAR
                },
            )
        is CompilerSignatureDocument.AnonymousObject ->
            CompilerSignatureWireDocument.AnonymousObject(
                address.toWireDocument(),
                supertypes.values.map(ProtocolText::value),
            )
        is CompilerSignatureDocument.TypeAlias -> CompilerSignatureWireDocument.TypeAlias(qualifiedIdentity.value)
        is CompilerSignatureDocument.ClassLike -> CompilerSignatureWireDocument.ClassLike(qualifiedIdentity.value)
    }

internal fun CompilerSignatureWireDocument.toContract(): WireDocumentConversion<CompilerSignatureDocument> =
    when (this) {
        is CompilerSignatureWireDocument.Function ->
            combineConverted(
                qualifiedIdentity.toProtocolText(),
                receiver.toContract(),
                contextReceivers.toProtocolTextList(),
                valueParameters.toProtocolTextList(),
                CompilerTypeParameterCountDocument.parse(typeParameterCount).toWireDocumentConversion(),
            ) { qualified, receiver, contexts, parameters, typeParameters ->
                CompilerSignatureDocument.Function(
                    qualified,
                    receiver,
                    contexts,
                    parameters,
                    typeParameters,
                )
            }
        is CompilerSignatureWireDocument.Property ->
            combineConverted(
                qualifiedIdentity.toProtocolText(),
                receiver.toContract(),
                contextReceivers.toProtocolTextList(),
                returnType.toProtocolText(),
            ) { qualified, receiver, contextReceivers, returnType ->
                CompilerSignatureDocument.Property(
                    qualified,
                    receiver,
                    contextReceivers,
                    returnType,
                )
            }
        is CompilerSignatureWireDocument.LocalFunction -> localFunctionContract()
        is CompilerSignatureWireDocument.LocalProperty -> localPropertyContract()
        is CompilerSignatureWireDocument.AnonymousObject ->
            if (address.kind != LocalDeclarationKindWireDocument.ANONYMOUS_OBJECT) WireDocumentConversion.Rejected
            else
                combineConverted(address.toContract(), supertypes.toProtocolTextList()) { address, types ->
                    CompilerSignatureDocument.AnonymousObject(address, types)
                }
        is CompilerSignatureWireDocument.TypeAlias ->
            qualifiedIdentity.toProtocolText().mapConverted {
                CompilerSignatureDocument.TypeAlias(it)
            }
        is CompilerSignatureWireDocument.ClassLike ->
            qualifiedIdentity.toProtocolText().mapConverted {
                CompilerSignatureDocument.ClassLike(it)
            }
    }

private fun CompilerSignatureWireDocument.LocalFunction.localFunctionContract():
    WireDocumentConversion<CompilerSignatureDocument> =
    if (address.kind != LocalDeclarationKindWireDocument.FUNCTION) WireDocumentConversion.Rejected
    else
        returnType.toProtocolText().flatMapConverted { result ->
            combineConverted(
                address.toContract(),
                receiver.toContract(),
                contextReceivers.toProtocolTextList(),
                valueParameters.toProtocolTextList(),
                CompilerTypeParameterCountDocument.parse(typeParameterCount).toWireDocumentConversion(),
            ) { address, receiver, contexts, parameters, count ->
                CompilerSignatureDocument.LocalFunction(address, receiver, contexts, parameters, count, result)
            }
        }

private fun CompilerSignatureWireDocument.LocalProperty.localPropertyContract():
    WireDocumentConversion<CompilerSignatureDocument> =
    if (address.kind != LocalDeclarationKindWireDocument.PROPERTY) WireDocumentConversion.Rejected
    else
        combineConverted(address.toContract(), returnType.toProtocolText()) { address, result ->
            CompilerSignatureDocument.LocalProperty(
                address,
                result,
                when (mutability) {
                    LocalPropertyMutabilityWireDocument.VAL -> LocalPropertyMutabilityDocument.VAL
                    LocalPropertyMutabilityWireDocument.VAR -> LocalPropertyMutabilityDocument.VAR
                },
            )
        }

internal fun LocalDeclarationAddressDocument.toWireDocument(): LocalDeclarationAddressWireDocument =
    LocalDeclarationAddressWireDocument(
        when (val location = file) {
            is LocalDeclarationFileDocument.Workspace ->
                LocalDeclarationFileWireDocument.Workspace(location.value.value)
            is LocalDeclarationFileDocument.External -> LocalDeclarationFileWireDocument.External(location.value.value)
        },
        when (kind) {
            LocalDeclarationKindDocument.FUNCTION -> LocalDeclarationKindWireDocument.FUNCTION
            LocalDeclarationKindDocument.PROPERTY -> LocalDeclarationKindWireDocument.PROPERTY
            LocalDeclarationKindDocument.ANONYMOUS_OBJECT -> LocalDeclarationKindWireDocument.ANONYMOUS_OBJECT
        },
        range.toWireDocument(),
        ownerIdentity.value,
        ownerRange.toWireDocument(),
        lexicalOwners.values.map { it.toWireDocument() },
    )

internal fun LocalDeclarationAddressWireDocument.toContract(): WireDocumentConversion<LocalDeclarationAddressDocument> =
    combineConverted(
            file.toContract(),
            range.toContract(),
            ownerIdentity.toProtocolText(),
            ownerRange.toContract(),
            lexicalOwners.convertEach { it.toContract() }.flatMapConverted { it.toBoundedList() },
        ) { file, range, owner, ownerRange, lexical ->
            LocalDeclarationAddressDocument.create(
                    file,
                    when (kind) {
                        LocalDeclarationKindWireDocument.FUNCTION -> LocalDeclarationKindDocument.FUNCTION
                        LocalDeclarationKindWireDocument.PROPERTY -> LocalDeclarationKindDocument.PROPERTY
                        LocalDeclarationKindWireDocument.ANONYMOUS_OBJECT ->
                            LocalDeclarationKindDocument.ANONYMOUS_OBJECT
                    },
                    range,
                    owner,
                    ownerRange,
                    lexical,
                )
                .toWireDocumentConversion()
        }
        .flattenConverted()

private fun LocalDeclarationFileWireDocument.toContract(): WireDocumentConversion<LocalDeclarationFileDocument> =
    when (this) {
        is LocalDeclarationFileWireDocument.Workspace ->
            path.toProtocolText().mapConverted { LocalDeclarationFileDocument.Workspace(it) }
        is LocalDeclarationFileWireDocument.External ->
            url.toProtocolText().mapConverted { LocalDeclarationFileDocument.External(it) }
    }

private fun CompilerReceiverDocument.toWireDocument(): CompilerReceiverWireDocument =
    when (this) {
        CompilerReceiverDocument.Absent -> CompilerReceiverWireDocument.Absent
        is CompilerReceiverDocument.Present -> CompilerReceiverWireDocument.Present(compilerType.value)
    }

private fun CompilerReceiverWireDocument.toContract(): WireDocumentConversion<CompilerReceiverDocument> =
    when (this) {
        CompilerReceiverWireDocument.Absent -> WireDocumentConversion.Converted(CompilerReceiverDocument.Absent)
        is CompilerReceiverWireDocument.Present ->
            compilerType.toProtocolText().mapConverted {
                CompilerReceiverDocument.Present(it)
            }
    }

private fun List<String>.toProtocolTextList(): WireDocumentConversion<BoundedProtocolList<ProtocolText>> =
    convertEach(String::toProtocolText).flatMapConverted { values -> values.toBoundedList() }

/**
 * `String? -> WireDocumentConversion<SymbolQualifiedIdentityDocument>` establishes explicit absence or refined text;
 * [WireDocumentConversion.Rejected] closes invalid raw wire text.
 */
private fun String?.toQualifiedIdentity(): WireDocumentConversion<SymbolQualifiedIdentityDocument> =
    when (this) {
        null -> WireDocumentConversion.Converted(SymbolQualifiedIdentityDocument.Unavailable)
        else ->
            toProtocolText().mapConverted { value ->
                SymbolQualifiedIdentityDocument.Available(value)
            }
    }

internal fun SourceRangeDocument.toWireDocument() = SourceRangeWireDocument(startInclusive.value, endExclusive.value)

/**
 * Proof transition: `SourceRangeWireDocument -> WireDocumentConversion<SourceRangeDocument>`. Establishes non-negative,
 * ordered offsets; [WireDocumentConversion.Rejected] is the closed expected failure and raw offsets exist only at this
 * wire boundary.
 */
internal fun SourceRangeWireDocument.toContract(): WireDocumentConversion<SourceRangeDocument> =
    combineConverted(startInclusive.toProtocolOffset(), endExclusive.toProtocolOffset()) { start, end ->
            start to end
        }
        .flatMapConverted { (start, end) ->
            SourceRangeDocument.create(start, end).toWireDocumentConversion()
        }

internal fun RelationKindDocument.toRelationWireDocument(): RelationKindWireDocument =
    when (this) {
        RelationKindDocument.REFERENCES -> RelationKindWireDocument.REFERENCES
        RelationKindDocument.CALLERS -> RelationKindWireDocument.CALLERS
        RelationKindDocument.CALLEES -> RelationKindWireDocument.CALLEES
        RelationKindDocument.IMPLEMENTATIONS -> RelationKindWireDocument.IMPLEMENTATIONS
        RelationKindDocument.INHERITORS -> RelationKindWireDocument.INHERITORS
        RelationKindDocument.OVERRIDES -> RelationKindWireDocument.OVERRIDES
        RelationKindDocument.SUPERS -> RelationKindWireDocument.SUPERS
        RelationKindDocument.TYPE_USES -> RelationKindWireDocument.TYPE_USES
    }

internal fun RelationKindWireDocument.toRelationContract(): RelationKindDocument =
    when (this) {
        RelationKindWireDocument.REFERENCES -> RelationKindDocument.REFERENCES
        RelationKindWireDocument.CALLERS -> RelationKindDocument.CALLERS
        RelationKindWireDocument.CALLEES -> RelationKindDocument.CALLEES
        RelationKindWireDocument.IMPLEMENTATIONS -> RelationKindDocument.IMPLEMENTATIONS
        RelationKindWireDocument.INHERITORS -> RelationKindDocument.INHERITORS
        RelationKindWireDocument.OVERRIDES -> RelationKindDocument.OVERRIDES
        RelationKindWireDocument.SUPERS -> RelationKindDocument.SUPERS
        RelationKindWireDocument.TYPE_USES -> RelationKindDocument.TYPE_USES
    }

internal fun RelationProvenanceDocument.toWireDocument(): RelationProvenanceWireDocument =
    when (this) {
        RelationProvenanceDocument.K2_AUTHORED_SOURCE -> RelationProvenanceWireDocument.K2_AUTHORED_SOURCE
        RelationProvenanceDocument.K2_GENERATED_SOURCE -> RelationProvenanceWireDocument.K2_GENERATED_SOURCE
        RelationProvenanceDocument.K2_PROJECT_LIBRARY -> RelationProvenanceWireDocument.K2_PROJECT_LIBRARY
    }

internal fun RelationProvenanceWireDocument.toContract(): RelationProvenanceDocument =
    when (this) {
        RelationProvenanceWireDocument.K2_AUTHORED_SOURCE -> RelationProvenanceDocument.K2_AUTHORED_SOURCE
        RelationProvenanceWireDocument.K2_GENERATED_SOURCE -> RelationProvenanceDocument.K2_GENERATED_SOURCE
        RelationProvenanceWireDocument.K2_PROJECT_LIBRARY -> RelationProvenanceDocument.K2_PROJECT_LIBRARY
    }

internal fun RelationFactCoverageDocument.toWireDocument(): RelationFactCoverageWireDocument =
    when (this) {
        RelationFactCoverageDocument.EXACT_COMPILER_CONFIRMED ->
            RelationFactCoverageWireDocument.EXACT_COMPILER_CONFIRMED
    }

internal fun RelationFactCoverageWireDocument.toContract(): RelationFactCoverageDocument =
    when (this) {
        RelationFactCoverageWireDocument.EXACT_COMPILER_CONFIRMED ->
            RelationFactCoverageDocument.EXACT_COMPILER_CONFIRMED
    }

internal fun SymbolKindDocument.toWireDocument() =
    when (this) {
        SymbolKindDocument.CLASSLIKE -> SymbolKindWireDocument.CLASSLIKE
        SymbolKindDocument.CONSTRUCTOR -> SymbolKindWireDocument.CONSTRUCTOR
        SymbolKindDocument.FUNCTION -> SymbolKindWireDocument.FUNCTION
        SymbolKindDocument.PROPERTY -> SymbolKindWireDocument.PROPERTY
        SymbolKindDocument.TYPE_ALIAS -> SymbolKindWireDocument.TYPE_ALIAS
    }

internal fun SymbolKindWireDocument.toContract() =
    when (this) {
        SymbolKindWireDocument.CLASSLIKE -> SymbolKindDocument.CLASSLIKE
        SymbolKindWireDocument.CONSTRUCTOR -> SymbolKindDocument.CONSTRUCTOR
        SymbolKindWireDocument.FUNCTION -> SymbolKindDocument.FUNCTION
        SymbolKindWireDocument.PROPERTY -> SymbolKindDocument.PROPERTY
        SymbolKindWireDocument.TYPE_ALIAS -> SymbolKindDocument.TYPE_ALIAS
    }

/** `String -> WireDocumentConversion<ProtocolText>`; closes invalid text at the wire boundary. */
private fun String.toProtocolText(): WireDocumentConversion<ProtocolText> =
    ProtocolText.parse(this).toWireDocumentConversion()

/** `Int -> WireDocumentConversion<ProtocolCount>`; closes invalid counts at the wire boundary. */
private fun Int.toProtocolCount(): WireDocumentConversion<ProtocolCount> =
    ProtocolCount.parse(this).toWireDocumentConversion()

/** `Int -> WireDocumentConversion<ProtocolOffset>`; closes invalid offsets at the wire boundary. */
private fun Int.toProtocolOffset(): WireDocumentConversion<ProtocolOffset> =
    ProtocolOffset.parse(this).toWireDocumentConversion()

/** `List<Value> -> WireDocumentConversion<BoundedProtocolList<Value>>`; proves the wire bound. */
private fun <Value> List<Value>.toBoundedList(): WireDocumentConversion<BoundedProtocolList<Value>> =
    BoundedProtocolList.create(this).toWireDocumentConversion()
