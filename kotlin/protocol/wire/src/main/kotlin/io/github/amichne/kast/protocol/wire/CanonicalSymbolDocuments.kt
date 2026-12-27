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
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.RelationOccurrenceDocument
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
internal data class RelationOccurrenceWireDocument(
    @SerialName("candidate_selector") val candidateSelector: String,
    @Serializable(with = WorkspaceFileSerializer::class) val file: String,
    val range: SourceRangeWireDocument,
)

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
    @SerialName("qualified_identity") val qualifiedIdentity: String?,
    @Serializable(with = WorkspaceFileSerializer::class) val file: String,
    val range: SourceRangeWireDocument,
    @SerialName("compiler_evidence") val compilerEvidence: CompilerSymbolEvidenceWireDocument,
)

@Serializable
internal data class CompilerSymbolEvidenceWireDocument(
    val identity: String,
    val signature: CompilerSignatureWireDocument,
)

@Serializable
internal sealed interface CompilerSignatureWireDocument {
    @Serializable
    @SerialName("FUNCTION")
    data class Function(
        @SerialName("qualified_identity") val qualifiedIdentity: String,
        val receiver: CompilerReceiverWireDocument,
        @SerialName("context_receivers") val contextReceivers: List<String>,
        @SerialName("value_parameters") val valueParameters: List<String>,
        @SerialName("type_parameter_count") val typeParameterCount: Int,
    ) : CompilerSignatureWireDocument

    @Serializable
    @SerialName("PROPERTY")
    data class Property(
        @SerialName("qualified_identity") val qualifiedIdentity: String,
        val receiver: CompilerReceiverWireDocument,
        @SerialName("context_receivers") val contextReceivers: List<String>,
        @SerialName("return_type") val returnType: String,
    ) : CompilerSignatureWireDocument

    @Serializable
    @SerialName("LOCAL_FUNCTION")
    data class LocalFunction(
        val address: LocalDeclarationAddressWireDocument,
        val receiver: CompilerReceiverWireDocument,
        @io.github.amichne.kast.protocol.contract.ProtocolCollectionConstraint(maximumItems = 1000)
        @SerialName("context_receivers")
        val contextReceivers: List<String>,
        @io.github.amichne.kast.protocol.contract.ProtocolCollectionConstraint(maximumItems = 1000)
        @SerialName("value_parameters")
        val valueParameters: List<String>,
        @io.github.amichne.kast.protocol.contract.ProtocolIntegerConstraint(minimum = 0, maximum = 2147483647)
        @SerialName("type_parameter_count")
        val typeParameterCount: Int,
        @io.github.amichne.kast.protocol.contract.ProtocolStringConstraint(minimumLength = 1, maximumLength = 1048576)
        @SerialName("return_type")
        val returnType: String,
    ) : CompilerSignatureWireDocument

    @Serializable
    @SerialName("LOCAL_PROPERTY")
    data class LocalProperty(
        val address: LocalDeclarationAddressWireDocument,
        @io.github.amichne.kast.protocol.contract.ProtocolStringConstraint(minimumLength = 1, maximumLength = 1048576)
        @SerialName("return_type")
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
    @SerialName("LOCAL_CLASS")
    data class LocalClass(
        val address: LocalDeclarationAddressWireDocument,
        @io.github.amichne.kast.protocol.contract.ProtocolCollectionConstraint(maximumItems = 1000)
        val supertypes: List<String>,
    ) : CompilerSignatureWireDocument

    @Serializable
    @SerialName("TYPE_ALIAS")
    data class TypeAlias(@SerialName("qualified_identity") val qualifiedIdentity: String) :
        CompilerSignatureWireDocument

    @Serializable
    @SerialName("CLASS_LIKE")
    data class ClassLike(@SerialName("qualified_identity") val qualifiedIdentity: String) :
        CompilerSignatureWireDocument

    @Serializable
    @SerialName("ENUM_ENTRY")
    data class EnumEntry(@SerialName("qualified_identity") val qualifiedIdentity: String) :
        CompilerSignatureWireDocument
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
    @SerialName("owner_identity")
    val ownerIdentity: String,
    @SerialName("owner_range") val ownerRange: SourceRangeWireDocument,
    @io.github.amichne.kast.protocol.contract.ProtocolCollectionConstraint(
        maximumItems = io.github.amichne.kast.protocol.contract.MAX_PROTOCOL_ITEMS
    )
    @SerialName("lexical_owners")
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
    CLASS,
    CONSTRUCTOR,
}

@Serializable
internal enum class LocalPropertyMutabilityWireDocument {
    VAL,
    VAR,
}

@Serializable
internal sealed interface CompilerReceiverWireDocument {
    @Serializable @SerialName("ABSENT") data object Absent : CompilerReceiverWireDocument

    @Serializable
    @SerialName("PRESENT")
    data class Present(@SerialName("compiler_type") val compilerType: String) : CompilerReceiverWireDocument
}

@Serializable
internal data class SourceRangeWireDocument(
    @io.github.amichne.kast.protocol.contract.ProtocolIntegerConstraint(minimum = 0, maximum = 2147483647)
    @SerialName("start_inclusive")
    val startInclusive: Int,
    @io.github.amichne.kast.protocol.contract.ProtocolIntegerConstraint(minimum = 1, maximum = 2147483647)
    @SerialName("end_exclusive")
    val endExclusive: Int,
)

@Serializable
internal enum class SymbolKindWireDocument {
    CLASSLIKE,
    CONSTRUCTOR,
    ENUM_ENTRY,
    FUNCTION,
    PROPERTY,
    TYPE_ALIAS,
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
        is CompilerSignatureDocument.LocalClass ->
            CompilerSignatureWireDocument.LocalClass(
                address.toWireDocument(),
                supertypes.values.map(ProtocolText::value),
            )
        is CompilerSignatureDocument.AnonymousObject ->
            CompilerSignatureWireDocument.AnonymousObject(
                address.toWireDocument(),
                supertypes.values.map(ProtocolText::value),
            )
        is CompilerSignatureDocument.TypeAlias -> CompilerSignatureWireDocument.TypeAlias(qualifiedIdentity.value)
        is CompilerSignatureDocument.ClassLike -> CompilerSignatureWireDocument.ClassLike(qualifiedIdentity.value)
        is CompilerSignatureDocument.EnumEntry -> CompilerSignatureWireDocument.EnumEntry(qualifiedIdentity.value)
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
        is CompilerSignatureWireDocument.LocalClass -> localClassContract()
        is CompilerSignatureWireDocument.AnonymousObject ->
            if (address.kind != LocalDeclarationKindWireDocument.ANONYMOUS_OBJECT) WireDocumentConversion.Rejected
            else
                combineConverted(address.toContract(), supertypes.toProtocolTextList()) { address, types ->
                    CompilerSignatureDocument.AnonymousObject(address, types)
                }
        is CompilerSignatureWireDocument.TypeAlias ->
            qualifiedIdentity.toProtocolText().mapConverted(CompilerSignatureDocument::TypeAlias)
        is CompilerSignatureWireDocument.ClassLike ->
            qualifiedIdentity.toProtocolText().mapConverted(CompilerSignatureDocument::ClassLike)
        is CompilerSignatureWireDocument.EnumEntry ->
            qualifiedIdentity.toProtocolText().mapConverted(CompilerSignatureDocument::EnumEntry)
    }

private fun CompilerSignatureWireDocument.LocalFunction.localFunctionContract():
    WireDocumentConversion<CompilerSignatureDocument> =
    if (!address.kind.isCallable()) WireDocumentConversion.Rejected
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

private fun CompilerSignatureWireDocument.LocalClass.localClassContract():
    WireDocumentConversion<CompilerSignatureDocument> =
    if (address.kind != LocalDeclarationKindWireDocument.CLASS) WireDocumentConversion.Rejected
    else
        combineConverted(address.toContract(), supertypes.toProtocolTextList()) { address, types ->
            CompilerSignatureDocument.LocalClass(address, types)
        }

private fun LocalDeclarationKindWireDocument.isCallable(): Boolean =
    when (this) {
        LocalDeclarationKindWireDocument.FUNCTION,
        LocalDeclarationKindWireDocument.CONSTRUCTOR -> true
        LocalDeclarationKindWireDocument.PROPERTY,
        LocalDeclarationKindWireDocument.ANONYMOUS_OBJECT,
        LocalDeclarationKindWireDocument.CLASS -> false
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
        file =
            when (val location = file) {
                is LocalDeclarationFileDocument.Workspace ->
                    LocalDeclarationFileWireDocument.Workspace(location.value.value)
                is LocalDeclarationFileDocument.External ->
                    LocalDeclarationFileWireDocument.External(location.value.value)
            },
        kind =
            when (kind) {
                LocalDeclarationKindDocument.FUNCTION -> LocalDeclarationKindWireDocument.FUNCTION
                LocalDeclarationKindDocument.PROPERTY -> LocalDeclarationKindWireDocument.PROPERTY
                LocalDeclarationKindDocument.ANONYMOUS_OBJECT -> LocalDeclarationKindWireDocument.ANONYMOUS_OBJECT
                LocalDeclarationKindDocument.CLASS -> LocalDeclarationKindWireDocument.CLASS
                LocalDeclarationKindDocument.CONSTRUCTOR -> LocalDeclarationKindWireDocument.CONSTRUCTOR
            },
        range = range.toWireDocument(),
        ownerIdentity = ownerIdentity.value,
        ownerRange = ownerRange.toWireDocument(),
        lexicalOwners = lexicalOwners.values.map { it.toWireDocument() },
    )

internal fun LocalDeclarationAddressWireDocument.toContract(): WireDocumentConversion<LocalDeclarationAddressDocument> =
    combineConverted(
            first = file.toContract(),
            second = range.toContract(),
            third = ownerIdentity.toProtocolText(),
            fourth = ownerRange.toContract(),
            fifth = lexicalOwners.convertEach { it.toContract() }.flatMapConverted { it.toBoundedList() },
        ) { file, range, owner, ownerRange, lexical ->
            LocalDeclarationAddressDocument.create(
                    file = file,
                    kind =
                        when (kind) {
                            LocalDeclarationKindWireDocument.FUNCTION -> LocalDeclarationKindDocument.FUNCTION
                            LocalDeclarationKindWireDocument.PROPERTY -> LocalDeclarationKindDocument.PROPERTY
                            LocalDeclarationKindWireDocument.ANONYMOUS_OBJECT ->
                                LocalDeclarationKindDocument.ANONYMOUS_OBJECT
                            LocalDeclarationKindWireDocument.CLASS -> LocalDeclarationKindDocument.CLASS
                            LocalDeclarationKindWireDocument.CONSTRUCTOR -> LocalDeclarationKindDocument.CONSTRUCTOR
                        },
                    range = range,
                    ownerIdentity = owner,
                    ownerRange = ownerRange,
                    lexicalOwners = lexical,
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

internal fun SymbolKindDocument.toWireDocument() =
    when (this) {
        SymbolKindDocument.CLASSLIKE -> SymbolKindWireDocument.CLASSLIKE
        SymbolKindDocument.CONSTRUCTOR -> SymbolKindWireDocument.CONSTRUCTOR
        SymbolKindDocument.ENUM_ENTRY -> SymbolKindWireDocument.ENUM_ENTRY
        SymbolKindDocument.FUNCTION -> SymbolKindWireDocument.FUNCTION
        SymbolKindDocument.PROPERTY -> SymbolKindWireDocument.PROPERTY
        SymbolKindDocument.TYPE_ALIAS -> SymbolKindWireDocument.TYPE_ALIAS
    }

internal fun SymbolKindWireDocument.toContract() =
    when (this) {
        SymbolKindWireDocument.CLASSLIKE -> SymbolKindDocument.CLASSLIKE
        SymbolKindWireDocument.CONSTRUCTOR -> SymbolKindDocument.CONSTRUCTOR
        SymbolKindWireDocument.ENUM_ENTRY -> SymbolKindDocument.ENUM_ENTRY
        SymbolKindWireDocument.FUNCTION -> SymbolKindDocument.FUNCTION
        SymbolKindWireDocument.PROPERTY -> SymbolKindDocument.PROPERTY
        SymbolKindWireDocument.TYPE_ALIAS -> SymbolKindDocument.TYPE_ALIAS
    }

/** `String -> WireDocumentConversion<ProtocolText>`; closes invalid text at the wire boundary. */
private fun String.toProtocolText(): WireDocumentConversion<ProtocolText> =
    ProtocolText.parse(this).toWireDocumentConversion()

/** `Int -> WireDocumentConversion<ProtocolOffset>`; closes invalid offsets at the wire boundary. */
private fun Int.toProtocolOffset(): WireDocumentConversion<ProtocolOffset> =
    ProtocolOffset.parse(this).toWireDocumentConversion()

/** `List<Value> -> WireDocumentConversion<BoundedProtocolList<Value>>`; proves the wire bound. */
private fun <Value> List<Value>.toBoundedList(): WireDocumentConversion<BoundedProtocolList<Value>> =
    BoundedProtocolList.create(this).toWireDocumentConversion()
