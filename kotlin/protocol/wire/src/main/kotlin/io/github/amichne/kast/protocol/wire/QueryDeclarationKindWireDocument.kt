package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import kotlinx.serialization.Serializable

@Serializable
internal enum class QueryDeclarationKindWireDocument {
    CLASS,
    CONSTRUCTOR,
    ENUM_ENTRY,
    FUNCTION,
    PROPERTY,
    TYPE_ALIAS,
}

internal fun QueryDeclarationKindDocument.toWire() = QueryDeclarationKindWireDocument.valueOf(name)

internal fun QueryDeclarationKindWireDocument.toContract() = QueryDeclarationKindDocument.valueOf(name)
