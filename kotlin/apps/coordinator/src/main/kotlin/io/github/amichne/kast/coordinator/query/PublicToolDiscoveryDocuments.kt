// Generated from tools.schema.json by packaging/internal/query/generate-public-query.py. Do not edit.
package io.github.amichne.kast.coordinator.query

import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ProtocolText
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
@SerialName("DIRECTORY")
internal data class PublicToolDirectoryScope(
    @SerialName("relative_directory_path") val relativeDirectoryPath: ProtocolText,
    @SerialName("include_subdirectories") val includeSubdirectories: Boolean? = null,
    @SerialName("source_set_names") val sourceSetNames: BoundedProtocolList<ProtocolText>? = null,
) : PublicToolScope

@Serializable
@SerialName("PACKAGE")
internal data class PublicToolPackageScope(
    @SerialName("package_name") val packageName: ProtocolText,
    @SerialName("include_subpackages") val includeSubpackages: Boolean? = null,
    @SerialName("source_set_names") val sourceSetNames: BoundedProtocolList<ProtocolText>? = null,
) : PublicToolScope

@Serializable
@SerialName("SEARCH_DECLARATIONS")
internal data class PublicToolSearchSource(
    @SerialName("declaration_name") val declarationName: ProtocolText,
    @SerialName("name_match") val nameMatch: PublicToolNameMatch? = null,
    @SerialName("local_declarations") val localDeclarations: PublicToolLocalDeclarations? = null,
    @SerialName("declaration_kinds") val declarationKinds: BoundedProtocolList<PublicToolDeclarationKinds>? = null,
    val scope: PublicToolScope? = null,
) : PublicToolSource, PublicToolSubquerySource

@Serializable
@SerialName("ALL_DECLARATIONS")
internal data class PublicToolAllSource(
    @SerialName("declaration_kinds") val declarationKinds: BoundedProtocolList<PublicToolAllDeclarationKinds>? = null,
    val scope: PublicToolScope? = null,
) : PublicToolSource, PublicToolSubquerySource

@Serializable
@SerialName("VISIBILITY")
internal data class PublicToolVisibilityPredicate(
    val values: BoundedProtocolList<PublicToolValues>,
) : PublicToolPredicate

@Serializable
@SerialName("PRIMITIVE")
internal data class PublicToolPrimitivePredicate(
    val field: PublicToolField,
    val operator: PublicToolOperator,
    val value: ProtocolText,
) : PublicToolPredicate

@Serializable
@SerialName("ANNOTATION")
internal data class PublicToolAnnotationPredicate(
    @SerialName("class_name") val className: ProtocolText,
) : PublicToolPredicate

@Serializable
@SerialName("MODIFIER")
internal data class PublicToolModifierPredicate(
    val values: BoundedProtocolList<PublicToolModifier>,
) : PublicToolPredicate

@Serializable
@SerialName("MODALITY")
internal data class PublicToolModalityPredicate(
    val values: BoundedProtocolList<PublicToolModality>,
) : PublicToolPredicate

@Serializable
@SerialName("DECLARED_TYPE")
internal data class PublicToolDeclaredTypePredicate(
    val position: PublicToolTypePosition,
    @SerialName("class_name") val className: ProtocolText,
) : PublicToolPredicate

@Serializable
@SerialName("PARAMETERS")
internal data class PublicToolParametersPredicate(
    val list: ProtocolText,
) : PublicToolPredicate

@Serializable
@SerialName("NONE")
internal data class PublicToolNonePredicate(
    val fact: PublicToolAbsentFact,
) : PublicToolPredicate

@Serializable
@SerialName("NOT_CALLED_IN")
internal data class PublicToolNotCalledInPredicate(
    @SerialName("expansion_scope") val expansionScope: PublicToolExpansionScope,
) : PublicToolPredicate

@Serializable
@SerialName("AT_LOCATION")
internal data class PublicToolLocationSource(
    val file: ProtocolText,
    val offset: Int,
) : PublicToolSource, PublicToolSubquerySource

@Serializable
@SerialName("SEARCH_LIBRARY")
internal data class PublicToolLibrarySource(
    @SerialName("declaration_name") val declarationName: ProtocolText,
    @SerialName("package_name") val packageName: ProtocolText,
) : PublicToolSource, PublicToolSubquerySource

@Serializable
@SerialName("DECLARATION_KEY")
internal data class PublicToolDeclarationKeySource(
    @SerialName("declaration_key") val declarationKey: ProtocolText,
    val scope: PublicToolScope? = null,
) : PublicToolSource, PublicToolSubquerySource

@Serializable
@SerialName("SEARCH_TEXT")
internal data class PublicToolTextSource(
    val word: ProtocolText,
    @SerialName("declaration_kinds") val declarationKinds: BoundedProtocolList<PublicToolDeclarationKinds>? = null,
    val scope: PublicToolScope? = null,
) : PublicToolSource, PublicToolSubquerySource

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

@Serializable
internal enum class PublicToolValues {
    @SerialName("PUBLIC") PUBLIC,
    @SerialName("PROTECTED") PROTECTED,
    @SerialName("INTERNAL") INTERNAL,
    @SerialName("PRIVATE") PRIVATE,
    @SerialName("LOCAL") LOCAL,
}

@Serializable
internal enum class PublicToolField {
    @SerialName("NAME") NAME,
    @SerialName("KIND") KIND,
    @SerialName("FILE") FILE,
}

@Serializable
internal enum class PublicToolOperator {
    @SerialName("EQUALS") EQUALS,
    @SerialName("NOT_EQUALS") NOT_EQUALS,
    @SerialName("STARTS_WITH") STARTS_WITH,
    @SerialName("ENDS_WITH") ENDS_WITH,
}

@Serializable
internal enum class PublicToolModifier {
    @SerialName("ABSTRACT") ABSTRACT,
    @SerialName("ACTUAL") ACTUAL,
    @SerialName("CONST") CONST,
    @SerialName("DATA") DATA,
    @SerialName("EXPECT") EXPECT,
    @SerialName("EXTERNAL") EXTERNAL,
    @SerialName("INFIX") INFIX,
    @SerialName("INLINE") INLINE,
    @SerialName("OPEN") OPEN,
    @SerialName("OPERATOR") OPERATOR,
    @SerialName("OVERRIDE") OVERRIDE,
    @SerialName("SEALED") SEALED,
    @SerialName("SUSPEND") SUSPEND,
    @SerialName("VALUE") VALUE,
}

@Serializable
internal enum class PublicToolModality {
    @SerialName("ABSTRACT") ABSTRACT,
    @SerialName("FINAL") FINAL,
    @SerialName("OPEN") OPEN,
    @SerialName("SEALED") SEALED,
}

@Serializable
internal enum class PublicToolTypePosition {
    @SerialName("RECEIVER") RECEIVER,
    @SerialName("PARAMETER") PARAMETER,
    @SerialName("RETURN") RETURN,
}

@Serializable
internal enum class PublicToolAbsentFact {
    @SerialName("ANNOTATION") ANNOTATION,
    @SerialName("MODIFIER") MODIFIER,
    @SerialName("RECEIVER") RECEIVER,
    @SerialName("CONTEXT_PARAMETER") CONTEXT_PARAMETER,
}

@Serializable
internal sealed interface PublicToolPredicate
