@file:OptIn(ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Inputs that can be composed after a query has started. Discovery is a source only. */
@Serializable sealed interface QueryCompositionInputDocument

/** Every source but an impact investigation, whose rows are value paths and not declarations. */
@Serializable sealed interface QuerySubquerySourceDocument : QueryFromDocument

@Serializable
sealed interface QueryFromDocument {
    @Serializable
    @SerialName("IMPACT")
    data class Impact(val investigation: QueryImpactSourceDocument) : QueryFromDocument

    /** Case-sensitive indexed whole-word discovery projected to exact containing declarations. */
    @Serializable
    @SerialName("TEXT_WORD")
    data class TextWord(
        @ProtocolStringConstraint(pattern = "^[A-Za-z_][A-Za-z0-9_]*$", maximumLength = 256) val word: ProtocolText,
        val scope: QueryScopeDocument,
        @ProtocolCollectionConstraint(minimumItems = 1, uniqueItems = true)
        @ProtocolAllowedValues("CLASS", "ENUM_ENTRY", "FUNCTION", "PROPERTY", "TYPE_ALIAS")
        @SerialName("declaration_kinds")
        val declarationKinds: BoundedProtocolList<QueryDeclarationKindDocument>,
    ) : QuerySubquerySourceDocument

    /**
     * Compiled declarations with one exact name in one dependency package. Request decoding enforces both grammars; the
     * repeated question schema states only the shape.
     */
    @Serializable
    @SerialName("LIBRARY")
    data class Library(val name: ProtocolText, @SerialName("package") val packageName: ProtocolText) :
        QuerySubquerySourceDocument

    /**
     * The one source declaration in this scope that has the key, or each copy of the library function that has it. A
     * key of a library function admits no scope. The key holds no location and never expires.
     */
    @Serializable
    @SerialName("DECLARATION_KEY")
    data class DeclarationKey(val key: DeclarationKeyDocument, val scope: QueryScopeDocument) :
        QuerySubquerySourceDocument

    /** The nearest named declaration containing a UTF-16 offset in a workspace-relative file. */
    @Serializable
    @SerialName("LOCATION")
    data class Location(
        val file: ProtocolText,
        val offset: ProtocolOffset,
    ) : QuerySubquerySourceDocument

    @Serializable
    @SerialName("SYMBOLS")
    data class Symbols(
        val match: QueryMatchDocument,
        val scope: QueryScopeDocument,
        @ProtocolCollectionConstraint(minimumItems = 1, uniqueItems = true)
        @ProtocolAllowedValues("CLASS", "CONSTRUCTOR", "ENUM_ENTRY", "FUNCTION", "PROPERTY", "TYPE_ALIAS")
        @SerialName("declaration_kinds")
        val declarationKinds: BoundedProtocolList<QueryDeclarationKindDocument>,
    ) : QuerySubquerySourceDocument {
        constructor(
            discovery: QueryDiscoveryDocument
        ) : this(
            discovery.match,
            discovery.scope,
            discovery.declarationKinds,
        )

        val discovery: QueryDiscoveryDocument
            get() = QueryDiscoveryDocument(match, scope, declarationKinds)
    }

    @Serializable
    @SerialName("REFERENCES")
    data class References(
        @ProtocolCollectionConstraint(minimumItems = 1)
        val values: BoundedProtocolList<QueryReferenceDocument.ExactSymbol>
    ) : QuerySubquerySourceDocument, QueryCompositionInputDocument

    @Serializable
    @SerialName("RESULT")
    data class Result(
        val reference: QueryResultReference,
        @ProtocolCollectionConstraint(uniqueItems = true)
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        @SerialName("row_ids")
        val rowIds: BoundedProtocolList<QueryResultRowReference>? = null,
    ) : QuerySubquerySourceDocument, QueryCompositionInputDocument, QuerySetOperandDocument
}
