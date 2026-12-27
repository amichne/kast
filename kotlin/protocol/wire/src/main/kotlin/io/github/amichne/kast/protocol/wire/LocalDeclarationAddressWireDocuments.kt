package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.protocol.contract.LocalDeclarationAddressDocument
import io.github.amichne.kast.protocol.contract.LocalDeclarationFileDocument
import io.github.amichne.kast.protocol.contract.LocalDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.WorkspaceFileSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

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
