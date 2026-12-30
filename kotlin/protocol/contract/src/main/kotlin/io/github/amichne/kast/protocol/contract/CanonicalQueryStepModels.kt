@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class QueryVisibilityDocument {
    PUBLIC,
    PROTECTED,
    INTERNAL,
    PRIVATE,
    LOCAL,
}

@Serializable
sealed interface QueryPredicateDocument {
    @Serializable
    @SerialName("VISIBILITY")
    data class Visibility(
        @ProtocolCollectionConstraint(minimumItems = 1, uniqueItems = true)
        val values: BoundedProtocolList<QueryVisibilityDocument>
    ) : QueryPredicateDocument

    @Serializable
    @SerialName("PRIMITIVE")
    data class Primitive(
        val field: QueryPrimitiveFieldDocument,
        val operator: QueryPrimitiveOperatorDocument,
        val value: ProtocolText,
    ) : QueryPredicateDocument

    /** An annotation of the declaration, by the qualified name of its class. */
    @Serializable @SerialName("ANNOTATION") data class Annotation(val name: ProtocolText) : QueryPredicateDocument

    /** One of the modifiers. Use one step for each modifier that the declaration must have. */
    @Serializable
    @SerialName("MODIFIER")
    data class Modifier(
        @ProtocolCollectionConstraint(minimumItems = 1, uniqueItems = true)
        val values: BoundedProtocolList<QueryModifierDocument>
    ) : QueryPredicateDocument

    /** One of the modalities after compiler plugins. */
    @Serializable
    @SerialName("MODALITY")
    data class Modality(
        @ProtocolCollectionConstraint(minimumItems = 1, uniqueItems = true)
        val values: BoundedProtocolList<QueryModalityDocument>
    ) : QueryPredicateDocument

    /** The class of the type at one position. The type arguments and the null mark do not count. */
    @Serializable
    @SerialName("DECLARED_TYPE")
    data class DeclaredType(val position: QueryTypePositionDocument, val name: ProtocolText) : QueryPredicateDocument

    /**
     * The whole parameter list of a function, such as `(kotlin.String, vararg kotlin.Int?)`. Overloads that differ only
     * in the receiver, the context parameters or the result have the same list.
     */
    @Serializable @SerialName("PARAMETERS") data class Parameters(val list: ProtocolText) : QueryPredicateDocument

    /** The declaration has none of one part. */
    @Serializable @SerialName("NONE") data class None(val fact: QueryAbsentFactDocument) : QueryPredicateDocument

    /** No source in the scope calls the function. A row that Kast cannot decide makes the answer not complete. */
    @Serializable
    @SerialName("NOT_CALLED_IN")
    data class NotCalledIn(@SerialName("expansion_scope") val expansionScope: QueryExpansionScopeDocument) :
        QueryPredicateDocument
}

@Serializable
enum class QueryPrimitiveFieldDocument {
    NAME,
    KIND,
    FILE,
}

@Serializable
enum class QueryPrimitiveOperatorDocument {
    EQUALS,
    NOT_EQUALS,
    STARTS_WITH,
    ENDS_WITH,
}

/**
 * Which calls a CALLERS walk follows at each node. `THROUGH_SUPERS` also walks the node's supers, so a call that binds
 * to an interface or open member that the node overrides joins the walk through one `supers` record.
 */
@Serializable
enum class QueryWalkDispatchDocument {
    DECLARED,
    THROUGH_SUPERS,
}

@Serializable
sealed interface QueryStepDocument {
    @Serializable
    @SerialName("TRACE")
    data class Trace(
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("expansion_scope")
        val expansionScope: QueryExpansionScopeDocument = QueryExpansionScopeDocument.Workspace
    ) : QueryStepDocument

    @Serializable @SerialName("WHERE") data class Where(val predicate: QueryPredicateDocument) : QueryStepDocument

    @Serializable
    @SerialName("RELATED")
    data class Related(
        val relation: RelationKindDocument,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("expansion_scope")
        val expansionScope: QueryExpansionScopeDocument = QueryExpansionScopeDocument.Workspace,
    ) : QueryStepDocument

    @Serializable
    @SerialName("WALK")
    data class Walk(
        val relation: RelationKindDocument,
        @kotlinx.serialization.EncodeDefault val extent: TraversalExtentDocument = TraversalExtentDocument.Exhaustive,
        val strategy: TraversalStrategyDocument = TraversalStrategyDocument.BreadthFirst,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("expansion_scope")
        val expansionScope: QueryExpansionScopeDocument = extent.defaultExpansion(),
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val dispatch: QueryWalkDispatchDocument = QueryWalkDispatchDocument.DECLARED,
    ) : QueryStepDocument {
        constructor(
            relation: RelationKindDocument,
            maximumDepth: ProtocolCount,
            strategy: TraversalStrategyDocument = TraversalStrategyDocument.BreadthFirst,
            expansionScope: QueryExpansionScopeDocument = QueryExpansionScopeDocument.RetainedSeed,
            dispatch: QueryWalkDispatchDocument = QueryWalkDispatchDocument.DECLARED,
        ) : this(relation, TraversalExtentDocument.ThroughDepth(maximumDepth), strategy, expansionScope, dispatch)
    }

    @Serializable @SerialName("DISTINCT") data object Distinct : QueryStepDocument

    @Serializable
    @SerialName("PROJECT_BINDING")
    data class ProjectBinding(val name: QueryBindingNameDocument) : QueryStepDocument

    @Serializable
    @SerialName("JOIN")
    data class Join(val mode: QueryJoinModeDocument, val right: QuerySetOperandDocument) : QueryStepDocument

    @Serializable @SerialName("CONCAT") data class Concat(val input: QueryCompositionInputDocument) : QueryStepDocument

    @Serializable @SerialName("INTERSECT") data class Intersect(val right: QuerySetOperandDocument) : QueryStepDocument

    @Serializable @SerialName("UNION") data class Union(val right: QuerySetOperandDocument) : QueryStepDocument

    @Serializable
    @SerialName("DIFFERENCE")
    data class Difference(val right: QuerySetOperandDocument) : QueryStepDocument
}
