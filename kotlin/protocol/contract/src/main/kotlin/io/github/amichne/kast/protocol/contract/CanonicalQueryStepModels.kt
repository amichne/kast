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
    data class Join(val mode: QueryJoinModeDocument, val right: QueryFromDocument.Result) : QueryStepDocument

    @Serializable @SerialName("CONCAT") data class Concat(val input: QueryCompositionInputDocument) : QueryStepDocument

    @Serializable @SerialName("INTERSECT") data class Intersect(val right: QueryFromDocument.Result) : QueryStepDocument

    @Serializable @SerialName("UNION") data class Union(val right: QueryFromDocument.Result) : QueryStepDocument

    @Serializable
    @SerialName("DIFFERENCE")
    data class Difference(val right: QueryFromDocument.Result) : QueryStepDocument
}
