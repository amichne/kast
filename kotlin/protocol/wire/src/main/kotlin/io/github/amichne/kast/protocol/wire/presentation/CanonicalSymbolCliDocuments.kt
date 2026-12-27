@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire.presentation

import io.github.amichne.kast.protocol.contract.CompilerReceiverDocument
import io.github.amichne.kast.protocol.contract.CompilerSignatureDocument
import io.github.amichne.kast.protocol.contract.CompilerSymbolEvidenceDocument
import io.github.amichne.kast.protocol.contract.LocalDeclarationAddressDocument
import io.github.amichne.kast.protocol.contract.LocalDeclarationFileDocument
import io.github.amichne.kast.protocol.contract.LocalDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.LocalPropertyMutabilityDocument
import io.github.amichne.kast.protocol.contract.SourceRangeDocument
import io.github.amichne.kast.protocol.contract.SymbolDocument
import io.github.amichne.kast.protocol.contract.SymbolQualifiedIdentityDocument
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class SymbolCliDocument(
    val selector: String,
    val kind: String,
    val name: String,
    @SerialName("qualified_identity") val qualifiedIdentity: String?,
    @Serializable(with = io.github.amichne.kast.protocol.contract.WorkspaceFileSerializer::class) val file: String,
    val range: SourceRangeCliDocument,
    @SerialName("compiler_evidence") val compilerEvidence: CompilerSymbolEvidenceCliDocument,
)

@Serializable
data class CompilerSymbolEvidenceCliDocument(
    val identity: String,
    val signature: CompilerSignatureCliDocument,
)

@Serializable
sealed interface CompilerSignatureCliDocument {
    @Serializable
    @SerialName("FUNCTION")
    data class Function(
        @SerialName("qualified_identity") val qualifiedIdentity: String,
        val receiver: CompilerReceiverCliDocument,
        @SerialName("context_receivers") val contextReceivers: List<String>,
        @SerialName("value_parameters") val valueParameters: List<String>,
        @SerialName("type_parameter_count") val typeParameterCount: Int,
    ) : CompilerSignatureCliDocument

    @Serializable
    @SerialName("PROPERTY")
    data class Property(
        @SerialName("qualified_identity") val qualifiedIdentity: String,
        val receiver: CompilerReceiverCliDocument,
        @SerialName("context_receivers") val contextReceivers: List<String>,
        @SerialName("return_type") val returnType: String,
    ) : CompilerSignatureCliDocument

    @Serializable
    @SerialName("LOCAL_FUNCTION")
    data class LocalFunction(
        val address: LocalDeclarationAddressCliDocument,
        val receiver: CompilerReceiverCliDocument,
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
    ) : CompilerSignatureCliDocument

    @Serializable
    @SerialName("LOCAL_PROPERTY")
    data class LocalProperty(
        val address: LocalDeclarationAddressCliDocument,
        @io.github.amichne.kast.protocol.contract.ProtocolStringConstraint(minimumLength = 1, maximumLength = 1048576)
        @SerialName("return_type")
        val returnType: String,
        val mutability: LocalPropertyMutabilityCliDocument,
    ) : CompilerSignatureCliDocument

    @Serializable
    @SerialName("ANONYMOUS_OBJECT")
    data class AnonymousObject(
        val address: LocalDeclarationAddressCliDocument,
        @io.github.amichne.kast.protocol.contract.ProtocolCollectionConstraint(maximumItems = 1000)
        val supertypes: List<String>,
    ) : CompilerSignatureCliDocument

    @Serializable
    @SerialName("LOCAL_CLASS")
    data class LocalClass(
        val address: LocalDeclarationAddressCliDocument,
        @io.github.amichne.kast.protocol.contract.ProtocolCollectionConstraint(maximumItems = 1000)
        val supertypes: List<String>,
    ) : CompilerSignatureCliDocument

    @Serializable
    @SerialName("TYPE_ALIAS")
    data class TypeAlias(@SerialName("qualified_identity") val qualifiedIdentity: String) : CompilerSignatureCliDocument

    @Serializable
    @SerialName("CLASS_LIKE")
    data class ClassLike(@SerialName("qualified_identity") val qualifiedIdentity: String) : CompilerSignatureCliDocument

    @Serializable
    @SerialName("ENUM_ENTRY")
    data class EnumEntry(@SerialName("qualified_identity") val qualifiedIdentity: String) : CompilerSignatureCliDocument
}

@Serializable
data class LocalDeclarationAddressCliDocument(
    val file: LocalDeclarationFileCliDocument,
    val kind: LocalDeclarationKindCliDocument,
    val range: SourceRangeCliDocument,
    @io.github.amichne.kast.protocol.contract.ProtocolStringConstraint(
        minimumLength = 1,
        maximumLength = 4096,
        pattern = "^canonical-signature-sha256-v1\\|[0-9a-f]{64}$",
    )
    @SerialName("owner_identity")
    val ownerIdentity: String,
    @SerialName("owner_range") val ownerRange: SourceRangeCliDocument,
    @io.github.amichne.kast.protocol.contract.ProtocolCollectionConstraint(
        maximumItems = io.github.amichne.kast.protocol.contract.MAX_PROTOCOL_ITEMS
    )
    @SerialName("lexical_owners")
    val lexicalOwners: List<SourceRangeCliDocument>,
)

@Serializable
sealed interface LocalDeclarationFileCliDocument {
    @Serializable
    @SerialName("WORKSPACE")
    data class Workspace(
        @Serializable(with = io.github.amichne.kast.protocol.contract.WorkspaceFileSerializer::class) val path: String
    ) : LocalDeclarationFileCliDocument

    @Serializable @SerialName("EXTERNAL") data class External(val url: String) : LocalDeclarationFileCliDocument
}

@Serializable
enum class LocalDeclarationKindCliDocument {
    FUNCTION,
    PROPERTY,
    ANONYMOUS_OBJECT,
    CLASS,
    CONSTRUCTOR,
}

@Serializable
enum class LocalPropertyMutabilityCliDocument {
    VAL,
    VAR,
}

@Serializable
sealed interface CompilerReceiverCliDocument {
    @Serializable @SerialName("ABSENT") data object Absent : CompilerReceiverCliDocument

    @Serializable
    @SerialName("PRESENT")
    data class Present(@SerialName("compiler_type") val compilerType: String) : CompilerReceiverCliDocument
}

@Serializable
data class SourceRangeCliDocument(
    @SerialName("start_inclusive") val startInclusive: Int,
    @SerialName("end_exclusive") val endExclusive: Int,
)

fun SymbolDocument.toCliDocument(): SymbolCliDocument =
    SymbolCliDocument(
        selector = selector.value,
        kind = kind.name,
        name = name.value,
        qualifiedIdentity =
            when (val identity = qualifiedIdentity) {
                is SymbolQualifiedIdentityDocument.Available -> identity.value.value
                SymbolQualifiedIdentityDocument.Unavailable -> null
            },
        file = file.value,
        range = range.toCliDocument(),
        compilerEvidence = compilerEvidence.toCliDocument(),
    )

fun CompilerSymbolEvidenceDocument.toCliDocument(): CompilerSymbolEvidenceCliDocument =
    CompilerSymbolEvidenceCliDocument(identity.value, signature.toCliDocument())

fun CompilerSignatureDocument.toCliDocument(): CompilerSignatureCliDocument =
    when (this) {
        is CompilerSignatureDocument.Function ->
            CompilerSignatureCliDocument.Function(
                qualifiedIdentity.value,
                receiver.toCliDocument(),
                contextReceivers.values.map { it.value },
                valueParameters.values.map { it.value },
                typeParameterCount.value,
            )
        is CompilerSignatureDocument.Property ->
            CompilerSignatureCliDocument.Property(
                qualifiedIdentity.value,
                receiver.toCliDocument(),
                contextReceivers.values.map { it.value },
                returnType.value,
            )
        is CompilerSignatureDocument.LocalFunction ->
            CompilerSignatureCliDocument.LocalFunction(
                address.toCliDocument(),
                receiver.toCliDocument(),
                contextReceivers.values.map { it.value },
                valueParameters.values.map { it.value },
                typeParameterCount.value,
                returnType.value,
            )
        is CompilerSignatureDocument.LocalProperty ->
            CompilerSignatureCliDocument.LocalProperty(
                address.toCliDocument(),
                returnType.value,
                when (mutability) {
                    LocalPropertyMutabilityDocument.VAL -> LocalPropertyMutabilityCliDocument.VAL
                    LocalPropertyMutabilityDocument.VAR -> LocalPropertyMutabilityCliDocument.VAR
                },
            )
        is CompilerSignatureDocument.LocalClass ->
            CompilerSignatureCliDocument.LocalClass(address.toCliDocument(), supertypes.values.map { it.value })
        is CompilerSignatureDocument.AnonymousObject ->
            CompilerSignatureCliDocument.AnonymousObject(address.toCliDocument(), supertypes.values.map { it.value })
        is CompilerSignatureDocument.TypeAlias -> CompilerSignatureCliDocument.TypeAlias(qualifiedIdentity.value)
        is CompilerSignatureDocument.ClassLike -> CompilerSignatureCliDocument.ClassLike(qualifiedIdentity.value)
        is CompilerSignatureDocument.EnumEntry -> CompilerSignatureCliDocument.EnumEntry(qualifiedIdentity.value)
    }

fun LocalDeclarationAddressDocument.toCliDocument(): LocalDeclarationAddressCliDocument =
    LocalDeclarationAddressCliDocument(
        file =
            when (val location = file) {
                is LocalDeclarationFileDocument.Workspace ->
                    LocalDeclarationFileCliDocument.Workspace(location.value.value)
                is LocalDeclarationFileDocument.External ->
                    LocalDeclarationFileCliDocument.External(location.value.value)
            },
        kind =
            when (kind) {
                LocalDeclarationKindDocument.FUNCTION -> LocalDeclarationKindCliDocument.FUNCTION
                LocalDeclarationKindDocument.PROPERTY -> LocalDeclarationKindCliDocument.PROPERTY
                LocalDeclarationKindDocument.ANONYMOUS_OBJECT -> LocalDeclarationKindCliDocument.ANONYMOUS_OBJECT
                LocalDeclarationKindDocument.CLASS -> LocalDeclarationKindCliDocument.CLASS
                LocalDeclarationKindDocument.CONSTRUCTOR -> LocalDeclarationKindCliDocument.CONSTRUCTOR
            },
        range = range.toCliDocument(),
        ownerIdentity = ownerIdentity.value,
        ownerRange = ownerRange.toCliDocument(),
        lexicalOwners = lexicalOwners.values.map { it.toCliDocument() },
    )

private fun CompilerReceiverDocument.toCliDocument(): CompilerReceiverCliDocument =
    when (this) {
        CompilerReceiverDocument.Absent -> CompilerReceiverCliDocument.Absent
        is CompilerReceiverDocument.Present -> CompilerReceiverCliDocument.Present(compilerType.value)
    }

private fun SourceRangeDocument.toCliDocument(): SourceRangeCliDocument =
    SourceRangeCliDocument(startInclusive.value, endExclusive.value)
