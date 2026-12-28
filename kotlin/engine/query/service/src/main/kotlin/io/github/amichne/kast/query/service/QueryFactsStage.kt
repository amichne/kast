package io.github.amichne.kast.query.service

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.query.contract.AdmittedQueryPlan
import io.github.amichne.kast.query.contract.ExactQueryStage
import io.github.amichne.kast.query.contract.QueryExecutionRejection
import io.github.amichne.kast.query.contract.QueryExecutionRequest
import io.github.amichne.kast.query.contract.QueryExecutionResult
import io.github.amichne.kast.query.contract.QueryFactEvaluation
import io.github.amichne.kast.query.contract.QueryFactPredicate
import io.github.amichne.kast.query.contract.QueryFactsFailure
import io.github.amichne.kast.query.contract.QueryItemFailure
import io.github.amichne.kast.query.contract.QueryLimitation
import io.github.amichne.kast.query.contract.QueryPredicate
import io.github.amichne.kast.query.contract.QuerySymbol
import io.github.amichne.kast.query.contract.QuerySymbolFacts
import io.github.amichne.kast.query.contract.evaluate
import io.github.amichne.kast.symbol.contract.DeclarationClassName
import io.github.amichne.kast.symbol.contract.DeclarationClassNamesRequest
import io.github.amichne.kast.symbol.contract.DeclarationClassNamesResult
import io.github.amichne.kast.symbol.contract.DeclarationClassPresence
import io.github.amichne.kast.symbol.contract.DeclarationFactsOperations
import io.github.amichne.kast.symbol.contract.DeclarationFactsResult
import io.github.amichne.kast.symbol.contract.ExactSymbolRequest

/** Reads the facts of one row at most once, and decides each fact predicate from them. */
internal class QueryFactsStage(private val operations: DeclarationFactsOperations) {
    /** A misspelled class name matches nothing, so it is refused before an empty answer can look like a proof. */
    suspend fun admitClassNames(
        request: QueryExecutionRequest,
        run: suspend () -> QueryExecutionResult,
    ): QueryExecutionResult {
        val uses = request.plan.predicates().filterIsInstance<QueryFactPredicate>().flatMap { it.classNames() }
        if (uses.isEmpty()) return run()
        val names = uses.mapTo(linkedSetOf()) { it.name }
        return when (val result = operations.classify(DeclarationClassNamesRequest(request.lease, names))) {
            is DeclarationClassNamesResult.Rejected ->
                QueryExecutionResult.Rejected(QueryExecutionRejection.PREDICATE_CLASS_UNPROVEN)
            is DeclarationClassNamesResult.Absent ->
                QueryExecutionResult.Rejected(QueryExecutionRejection.PREDICATE_CLASS_ABSENT)
            is DeclarationClassNamesResult.SourceRootsNotImported ->
                QueryExecutionResult.SourceRootsNotImported(result.roots)
            is DeclarationClassNamesResult.Classified ->
                when (val rejected = uses.map { it.admit(result.names) }.firstOrNull { it is Refinement.Rejected }) {
                    is Refinement.Rejected -> QueryExecutionResult.Rejected(rejected.failure)
                    is Refinement.Refined,
                    null -> run()
                }
        }
    }

    suspend fun read(symbol: QuerySymbol): QuerySymbol =
        when (symbol.facts) {
            QuerySymbolFacts.Pending ->
                symbol.copy(
                    facts =
                        when (val result = operations.read(ExactSymbolRequest(symbol.selector))) {
                            is DeclarationFactsResult.Read -> QuerySymbolFacts.Returned(result.facts)
                            is DeclarationFactsResult.Rejected -> QuerySymbolFacts.Rejected(result.reason)
                        }
                )
            is QuerySymbolFacts.Returned,
            is QuerySymbolFacts.Rejected -> symbol
        }

    /** The rows that pass. A row whose fact is unknown leaves the rows and stays in the failures. */
    fun where(symbol: QuerySymbol, predicate: QueryFactPredicate, state: QueryExecutionState): List<QuerySymbol> =
        when (val facts = symbol.facts) {
            is QuerySymbolFacts.Returned ->
                when (val evaluation = predicate.evaluate(facts.value)) {
                    QueryFactEvaluation.Matches -> listOf(symbol)
                    QueryFactEvaluation.Differs -> emptyList()
                    is QueryFactEvaluation.Unproven -> {
                        state.factsFailure(symbol, QueryFactsFailure.Unproven(evaluation.gap))
                        emptyList()
                    }
                }
            is QuerySymbolFacts.Rejected -> {
                state.factsFailure(symbol, QueryFactsFailure.Rejected(facts.reason))
                emptyList()
            }
            QuerySymbolFacts.Pending -> {
                state.contractViolation = true
                emptyList()
            }
        }
}

internal fun QueryExecutionState.factsFailure(symbol: QuerySymbol, reason: QueryFactsFailure) {
    failure(QueryItemFailure.Facts(symbol.selector, reason))
    limit(QueryLimitation.FACTS_INCOMPLETE)
}

/** One class name that a predicate uses, with what the predicate compares it to. */
private sealed interface PredicateClassName {
    val name: DeclarationClassName

    /** The facts hold the written alias and the class, so either name selects. */
    data class OfAnnotation(override val name: DeclarationClassName) : PredicateClassName

    /** A compiler type holds only its own class name. */
    data class OfType(override val name: DeclarationClassName) : PredicateClassName
}

private fun PredicateClassName.admit(
    presences: Map<DeclarationClassName, DeclarationClassPresence>
): Refinement<Unit, QueryExecutionRejection> =
    when (presences[name]) {
        DeclarationClassPresence.CLASS -> Refinement.Refined(Unit)
        DeclarationClassPresence.OTHER_NAME ->
            when (this) {
                is PredicateClassName.OfAnnotation -> Refinement.Refined(Unit)
                is PredicateClassName.OfType ->
                    Refinement.Rejected(QueryExecutionRejection.PREDICATE_CLASS_NOT_CANONICAL)
            }
        null -> Refinement.Rejected(QueryExecutionRejection.PREDICATE_CLASS_UNPROVEN)
    }

private fun QueryFactPredicate.classNames(): List<PredicateClassName> =
    when (this) {
        is QueryFactPredicate.Annotation -> listOf(PredicateClassName.OfAnnotation(name))
        is QueryFactPredicate.TypeClass -> listOf(PredicateClassName.OfType(name))
        is QueryFactPredicate.Parameters ->
            values.flatMap { parameter -> parameter.type.classNames().map { PredicateClassName.OfType(it) } }
        is QueryFactPredicate.Modifier,
        is QueryFactPredicate.Modality -> emptyList()
    }

private fun AdmittedQueryPlan.predicates(): List<QueryPredicate> =
    when (this) {
        is AdmittedQueryPlan.Impact -> stage.predicates()
        is AdmittedQueryPlan.Symbols -> stage.predicates()
        is AdmittedQueryPlan.Text -> stage.predicates()
        is AdmittedQueryPlan.Location -> stage.predicates()
        is AdmittedQueryPlan.ExactReferences -> stage.predicates()
        is AdmittedQueryPlan.Retained -> stage.predicates()
    }

private fun ExactQueryStage.predicates(): List<QueryPredicate> =
    when (this) {
        is ExactQueryStage.Trace -> next.predicates()
        is ExactQueryStage.ProjectBinding -> next.predicates()
        is ExactQueryStage.Concat -> next.predicates()
        is ExactQueryStage.Set -> next.predicates()
        is ExactQueryStage.Distinct -> next.predicates()
        is ExactQueryStage.Join -> next.predicates()
        is ExactQueryStage.Where -> listOf(predicate) + next.predicates()
        is ExactQueryStage.Related -> next.predicates()
        is ExactQueryStage.Walk -> next.predicates()
        is ExactQueryStage.Emit -> emptyList()
    }
