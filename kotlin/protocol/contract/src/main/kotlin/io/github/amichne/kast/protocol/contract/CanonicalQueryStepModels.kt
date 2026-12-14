@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class QueryVisibilityDocument {
    @SerialName("public") PUBLIC,
    @SerialName("protected") PROTECTED,
    @SerialName("internal") INTERNAL,
    @SerialName("private") PRIVATE,
    @SerialName("local") LOCAL,
}

@Serializable
sealed interface QueryPredicateDocument {
    @Serializable
    @SerialName("visibility")
    data class Visibility(
        @ProtocolCollectionConstraint(minimumItems = 1, uniqueItems = true)
        val values: BoundedProtocolList<QueryVisibilityDocument>
    ) : QueryPredicateDocument

    @Serializable
    @SerialName("primitive")
    data class Primitive(
        val field: QueryPrimitiveFieldDocument,
        val operator: QueryPrimitiveOperatorDocument,
        val value: ProtocolText,
    ) : QueryPredicateDocument
}

@Serializable
enum class QueryPrimitiveFieldDocument {
    @SerialName("name") NAME,
    @SerialName("kind") KIND,
    @SerialName("file") FILE,
}

@Serializable
enum class QueryPrimitiveOperatorDocument {
    @SerialName("equals") EQUALS,
    @SerialName("not_equals") NOT_EQUALS,
    @SerialName("starts_with") STARTS_WITH,
    @SerialName("ends_with") ENDS_WITH,
}

/**
 * Which calls a CALLERS walk follows at each node. `THROUGH_SUPERS` also walks the node's supers, so a call that binds
 * to an interface or open member that the node overrides joins the walk through one `supers` record.
 */
@Serializable
enum class QueryWalkDispatchDocument {
    @SerialName("DECLARED") DECLARED,
    @SerialName("THROUGH_SUPERS") THROUGH_SUPERS,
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

    @Serializable @SerialName("where") data class Where(val predicate: QueryPredicateDocument) : QueryStepDocument

    @Serializable
    @SerialName("related")
    data class Related(
        val relation: RelationKindDocument,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("expansion_scope")
        val expansionScope: QueryExpansionScopeDocument = QueryExpansionScopeDocument.Workspace,
    ) : QueryStepDocument

    @Serializable
    @SerialName("walk")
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

    @Serializable @SerialName("distinct") data object Distinct : QueryStepDocument

    @Serializable
    @SerialName("project_binding")
    data class ProjectBinding(val name: QueryBindingNameDocument) : QueryStepDocument

    @Serializable
    @SerialName("join")
    data class Join(val mode: QueryJoinModeDocument, val right: QueryFromDocument.Result) : QueryStepDocument

    @Serializable @SerialName("concat") data class Concat(val input: QueryCompositionInputDocument) : QueryStepDocument

    @Serializable @SerialName("intersect") data class Intersect(val right: QueryFromDocument.Result) : QueryStepDocument

    @Serializable @SerialName("union") data class Union(val right: QueryFromDocument.Result) : QueryStepDocument

    @Serializable
    @SerialName("difference")
    data class Difference(val right: QueryFromDocument.Result) : QueryStepDocument
}
