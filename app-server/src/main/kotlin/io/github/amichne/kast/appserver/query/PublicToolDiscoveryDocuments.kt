// Generated from tools.schema.json by packaging/internal/query/generate-public-query.py. Do not edit.
package io.github.amichne.kast.appserver.query

import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ProtocolText
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
@SerialName("DIRECTORY")
internal data class PublicToolDirectoryScope(
    val relativeDirectoryPath: ProtocolText,
    val includeSubdirectories: Boolean? = null,
    val sourceSetNames: BoundedProtocolList<ProtocolText>? = null,
) : PublicToolScope

@Serializable
@SerialName("PACKAGE")
internal data class PublicToolPackageScope(
    val packageName: ProtocolText,
    val includeSubpackages: Boolean? = null,
    val sourceSetNames: BoundedProtocolList<ProtocolText>? = null,
) : PublicToolScope

@Serializable
@SerialName("SEARCH_DECLARATIONS")
internal data class PublicToolSearchSource(
    val declarationName: ProtocolText,
    val nameMatch: PublicToolNameMatch? = null,
    val localDeclarations: PublicToolLocalDeclarations? = null,
    val declarationKinds: BoundedProtocolList<PublicToolDeclarationKinds>? = null,
    val scope: PublicToolScope? = null,
) : PublicToolSource

@Serializable
@SerialName("ALL_DECLARATIONS")
internal data class PublicToolAllSource(
    val declarationKinds: BoundedProtocolList<PublicToolAllDeclarationKinds>? = null,
    val scope: PublicToolScope? = null,
) : PublicToolSource

@Serializable
@SerialName("AT_LOCATION")
internal data class PublicToolLocationSource(
    val file: ProtocolText,
    val offset: Int,
) : PublicToolSource

@Serializable
@SerialName("SEARCH_LIBRARY")
internal data class PublicToolLibrarySource(
    val declarationName: ProtocolText,
    val packageName: ProtocolText,
) : PublicToolSource

@Serializable
@SerialName("SEARCH_TEXT")
internal data class PublicToolTextSource(
    val word: ProtocolText,
    val declarationKinds: BoundedProtocolList<PublicToolDeclarationKinds>? = null,
    val scope: PublicToolScope? = null,
) : PublicToolSource

@Serializable
internal enum class PublicToolNameMatch {
    @SerialName("EXACT") EXACT,
    @SerialName("FUZZY") FUZZY,
}

@Serializable
internal enum class PublicToolLocalDeclarations {
    @SerialName("EXCLUDE") EXCLUDE,
    @SerialName("INCLUDE") INCLUDE,
}

@Serializable
internal enum class PublicToolDeclarationKinds {
    @SerialName("CLASS") CLASS,
    @SerialName("ENUM_ENTRY") ENUM_ENTRY,
    @SerialName("FUNCTION") FUNCTION,
    @SerialName("PROPERTY") PROPERTY,
    @SerialName("TYPE_ALIAS") TYPE_ALIAS,
}

@Serializable
internal enum class PublicToolAllDeclarationKinds {
    @SerialName("CLASS") CLASS,
    @SerialName("CONSTRUCTOR") CONSTRUCTOR,
    @SerialName("ENUM_ENTRY") ENUM_ENTRY,
    @SerialName("FUNCTION") FUNCTION,
    @SerialName("PROPERTY") PROPERTY,
    @SerialName("TYPE_ALIAS") TYPE_ALIAS,
}
