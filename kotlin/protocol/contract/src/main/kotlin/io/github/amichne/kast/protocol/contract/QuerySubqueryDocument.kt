@file:OptIn(ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.KeepGeneratedSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** Bounds the reads that one document starts, and the recursion of each reader of the document. */
const val MAX_SUBQUERY_DEPTH: Int = 8

/** The right input of a step that compares two sets of declarations: a retained result, or a query that runs first. */
@Serializable
sealed interface QuerySetOperandDocument {
    @Serializable @SerialName("QUERY") data class Query(val query: QuerySubqueryDocument) : QuerySetOperandDocument
}

/** Why a sub-query cannot give the declarations that its step compares. */
enum class QuerySubqueryFailure {
    TRACE_STEP,
    BINDING_ROWS,
    PROJECTION_WITHOUT_JOIN,
    UNKNOWN_BINDING_NAME,
    NESTED_TOO_DEEPLY,
}

/**
 * A query whose answer is the right input of a step. Construction proves the shape: its rows are declarations, and it
 * nests at most [MAX_SUBQUERY_DEPTH] levels. Only a retained source keeps its row kind unproven until Kast restores it.
 */
@Serializable(with = QuerySubquerySerializer::class)
@KeepGeneratedSerializer
@ConsistentCopyVisibility
data class QuerySubqueryDocument
private constructor(val from: QuerySubquerySourceDocument, val steps: BoundedProtocolList<QueryStepDocument>) {
    internal val depth: Int
        get() = 1 + (steps.values.maxOfOrNull(QueryStepDocument::subqueryDepth) ?: 0)

    companion object {
        fun create(
            from: QuerySubquerySourceDocument,
            steps: BoundedProtocolList<QueryStepDocument>,
        ): Refinement<QuerySubqueryDocument, QuerySubqueryFailure> {
            val subquery = QuerySubqueryDocument(from, steps)
            if (subquery.depth > MAX_SUBQUERY_DEPTH) return Refinement.Rejected(QuerySubqueryFailure.NESTED_TOO_DEEPLY)
            return when (val rows = subquery.answerRows()) {
                is Refinement.Refined -> Refinement.Refined(subquery)
                is Refinement.Rejected -> rows
            }
        }
    }
}

internal object QuerySubquerySerializer : KSerializer<QuerySubqueryDocument> {
    private val delegate = QuerySubqueryDocument.generatedSerializer()

    override val descriptor = delegate.descriptor

    override fun serialize(encoder: Encoder, value: QuerySubqueryDocument) = delegate.serialize(encoder, value)

    override fun deserialize(decoder: Decoder): QuerySubqueryDocument {
        val decoded = delegate.deserialize(decoder)
        return when (val admitted = QuerySubqueryDocument.create(decoded.from, decoded.steps)) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> throw SerializationException("Sub-query rejected: ${admitted.failure}")
        }
    }
}

private fun QueryStepDocument.subqueryDepth(): Int =
    when (val operand = setOperand()) {
        is QuerySetOperandDocument.Query -> operand.query.depth
        is QueryFromDocument.Result,
        null -> 0
    }

/** The right input that this step compares its rows with, or null for a step that has none. */
fun QueryStepDocument.setOperand(): QuerySetOperandDocument? =
    when (this) {
        is QueryStepDocument.Join -> right
        is QueryStepDocument.Intersect -> right
        is QueryStepDocument.Union -> right
        is QueryStepDocument.Difference -> right
        is QueryStepDocument.Trace,
        is QueryStepDocument.Where,
        is QueryStepDocument.Related,
        is QueryStepDocument.Walk,
        QueryStepDocument.Distinct,
        is QueryStepDocument.ProjectBinding,
        is QueryStepDocument.Concat -> null
    }

/** The rows between two steps, as far as the document proves them. */
private sealed interface SubqueryRows {
    data object Declarations : SubqueryRows

    /** An inner join pairs declarations under two names, and only a projection continues from a pair. */
    data class Bindings(val names: Set<QueryBindingNameDocument>) : SubqueryRows

    /** A retained result can hold any rows, and Kast learns which when it restores the result. */
    data object Retained : SubqueryRows
}

/** The rows that the last step leaves. A pair of declarations is not one declaration, so it cannot be an answer. */
private fun QuerySubqueryDocument.answerRows(): Refinement<SubqueryRows, QuerySubqueryFailure> {
    var rows =
        when (from) {
            is QueryFromDocument.Result -> SubqueryRows.Retained
            is QueryFromDocument.TextWord,
            is QueryFromDocument.Library,
            is QueryFromDocument.DeclarationKey,
            is QueryFromDocument.Location,
            is QueryFromDocument.Symbols,
            is QueryFromDocument.References -> SubqueryRows.Declarations
        }
    for (step in steps.values) {
        rows =
            when (val next = rows.after(step)) {
                is Refinement.Refined -> next.value
                is Refinement.Rejected -> return next
            }
    }
    return rows.declarations()
}

private fun SubqueryRows.after(step: QueryStepDocument): Refinement<SubqueryRows, QuerySubqueryFailure> =
    when (step) {
        is QueryStepDocument.ProjectBinding -> project(step.name)
        is QueryStepDocument.Trace -> Refinement.Rejected(QuerySubqueryFailure.TRACE_STEP)
        is QueryStepDocument.Join ->
            when (val mode = step.mode) {
                is QueryJoinModeDocument.Inner ->
                    when (val left = declarations()) {
                        is Refinement.Refined ->
                            Refinement.Refined(SubqueryRows.Bindings(setOf(mode.leftName, mode.rightName)))
                        is Refinement.Rejected -> left
                    }
                QueryJoinModeDocument.Semi,
                QueryJoinModeDocument.Anti -> declarations()
            }
        is QueryStepDocument.Where,
        is QueryStepDocument.Related,
        is QueryStepDocument.Walk,
        QueryStepDocument.Distinct,
        is QueryStepDocument.Concat,
        is QueryStepDocument.Intersect,
        is QueryStepDocument.Union,
        is QueryStepDocument.Difference -> declarations()
    }

private fun SubqueryRows.declarations(): Refinement<SubqueryRows, QuerySubqueryFailure> =
    when (this) {
        SubqueryRows.Declarations,
        SubqueryRows.Retained -> Refinement.Refined(SubqueryRows.Declarations)
        is SubqueryRows.Bindings -> Refinement.Rejected(QuerySubqueryFailure.BINDING_ROWS)
    }

private fun SubqueryRows.project(name: QueryBindingNameDocument): Refinement<SubqueryRows, QuerySubqueryFailure> =
    when (this) {
        SubqueryRows.Declarations -> Refinement.Rejected(QuerySubqueryFailure.PROJECTION_WITHOUT_JOIN)
        SubqueryRows.Retained -> Refinement.Refined(SubqueryRows.Declarations)
        is SubqueryRows.Bindings ->
            if (name in names) Refinement.Refined(SubqueryRows.Declarations)
            else Refinement.Rejected(QuerySubqueryFailure.UNKNOWN_BINDING_NAME)
    }
