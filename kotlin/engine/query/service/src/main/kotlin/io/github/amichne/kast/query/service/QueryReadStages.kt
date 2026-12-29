package io.github.amichne.kast.query.service

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.query.contract.QueryContainingDeclaration
import io.github.amichne.kast.query.contract.QueryDeclarationKinds
import io.github.amichne.kast.query.contract.QueryDiscoverySyntax
import io.github.amichne.kast.query.contract.QueryExecutionRejection
import io.github.amichne.kast.query.contract.QueryExecutionResult
import io.github.amichne.kast.query.contract.QueryItemFailure
import io.github.amichne.kast.query.contract.QueryLimitation
import io.github.amichne.kast.query.contract.QueryMatch
import io.github.amichne.kast.query.contract.QueryPredicate
import io.github.amichne.kast.query.contract.QuerySourceFailure
import io.github.amichne.kast.query.contract.QuerySymbol
import io.github.amichne.kast.query.contract.QuerySymbolSource
import io.github.amichne.kast.query.contract.QueryTextDiscoverySyntax
import io.github.amichne.kast.query.contract.QueryTextMatches
import io.github.amichne.kast.source.contract.SourceDeclarationVisibility
import io.github.amichne.kast.source.contract.SourceReadOperations
import io.github.amichne.kast.source.contract.SourceReadResult
import io.github.amichne.kast.source.contract.SourceTextProjection
import io.github.amichne.kast.symbol.contract.DeclarationFactsOperations
import io.github.amichne.kast.symbol.contract.ExactSymbolRequest
import io.github.amichne.kast.symbol.contract.SymbolDescription
import io.github.amichne.kast.symbol.contract.SymbolDescriptionResult
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryBatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryOutcome
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryProgress
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryRemainder
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryRequest
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryResult
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySelection
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryTarget
import io.github.amichne.kast.symbol.contract.SymbolExactOperations
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolResolutionRequest
import io.github.amichne.kast.symbol.contract.SymbolResolutionResult
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSearchScopeRequest
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy

internal class QueryReadStages(
    private val discovery: io.github.amichne.kast.symbol.contract.SymbolDiscoveryOperations,
    private val exact: SymbolExactOperations,
    private val source: SourceReadOperations,
    facts: DeclarationFactsOperations = DeclarationFactsOperations.Unavailable,
) {
    val facts = QueryFactsStage(facts)
    private val textDiscovery = QueryTextDiscoveryStage(discovery)

    /** The native target selects the containing named declaration; exact resolution stays inside the query. */
    suspend fun discoverLocation(target: QueryContainingDeclaration, state: QueryExecutionState): DiscoveryExecution {
        val remainingResults = state.remainingResultCapacity(0) ?: return DiscoveryExecution.NotStarted
        val budget = state.discoveryBudget(remainingResults) ?: return DiscoveryExecution.NotStarted
        val request =
            SymbolDiscoveryRequest(
                scope =
                    SymbolSearchScopeRequest(
                        state.request.lease,
                        SymbolSearchScope.ExactFile(
                            target.file,
                            SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
                            SymbolGeneratedSourcePolicy.EXCLUDE,
                        ),
                    ),
                target = SymbolDiscoveryTarget.Location(target.file, target.offset),
                budget = budget,
            )
        val outcome =
            when (val result = discovery.discover(request)) {
                is SymbolDiscoveryResult.Discovered -> result.outcome
                is SymbolDiscoveryResult.Rejected ->
                    return DiscoveryExecution.Rejected(QueryExecutionResult.Rejected.discovery(result.reason))
                is SymbolDiscoveryResult.SourceRootsNotImported ->
                    return DiscoveryExecution.Rejected(QueryExecutionResult.SourceRootsNotImported(result.roots))
            }
        val _ = state.observeTime()
        val batch = outcome.batch()
        state.consume(batch.examinedWorkUnits.value)
        if (batch.candidates.size > 1) {
            return DiscoveryExecution.Rejected(
                QueryExecutionResult.Rejected(QueryExecutionRejection.INTERNAL_CONTRACT_VIOLATION)
            )
        }
        if (outcome is SymbolDiscoveryOutcome.Qualified) state.discoveryLimited(outcome.qualifications.values)
        return DiscoveryExecution.Discovered(batch.selections(state))
    }

    suspend fun discover(
        syntax: QueryDiscoverySyntax,
        state: QueryExecutionState,
        remainder: SymbolDiscoveryRemainder? = null,
    ): DiscoveryExecution {
        val selections = mutableListOf<SymbolDiscoverySelection>()
        var progress: DiscoveryExecution = DiscoveryExecution.NotStarted
        for (kind in discoveryKinds(syntax)) {
            val remainingResults = state.remainingResultCapacity(selections.size) ?: return progress
            val childBudget = state.discoveryBudget(syntax.match, remainingResults) ?: return progress
            val request =
                SymbolDiscoveryRequest(
                    scope =
                        SymbolSearchScopeRequest(
                            state.request.lease,
                            SymbolSearchScope.Workspace(
                                SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
                                SymbolGeneratedSourcePolicy.EXCLUDE,
                                syntax.scope.libraryPolicy(),
                            ),
                        ),
                    target =
                        when (val match = syntax.match) {
                            QueryMatch.All -> SymbolDiscoveryTarget.All(kind)
                            is QueryMatch.Name ->
                                SymbolDiscoveryTarget.Name(
                                    kind = kind,
                                    pattern = match.pattern,
                                    match = match.policy,
                                    locals = match.locals,
                                )
                            is QueryMatch.LibraryFunction -> SymbolDiscoveryTarget.LibraryFunction(match.member)
                        },
                    budget = childBudget,
                    constraints = constraints(syntax, kind),
                    remainder = remainder,
                )
            val outcome =
                when (val result = discovery.discover(request)) {
                    is SymbolDiscoveryResult.Discovered -> result.outcome
                    is SymbolDiscoveryResult.Rejected ->
                        return DiscoveryExecution.Rejected(QueryExecutionResult.Rejected.discovery(result.reason))
                    is SymbolDiscoveryResult.SourceRootsNotImported ->
                        return DiscoveryExecution.Rejected(QueryExecutionResult.SourceRootsNotImported(result.roots))
                }
            val _ = state.observeTime()
            val batch = outcome.batch()
            state.consume(batch.examinedWorkUnits.value)
            observeDiscoveryLimitations(outcome, state)
            val found = batch.selections(state)
            val admitted = found.filter(syntax.scope::admits)
            if (syntax.match.admitsEachCandidate() && admitted.size < found.size)
                state.limit(QueryLimitation.REFINEMENT_INCOMPLETE)
            selections += admitted
            progress =
                DiscoveryExecution.Discovered(
                    selections.toList(),
                    outcome.progress,
                    io.github.amichne.kast.query.contract.QueryDiscoveryObservation.from(request, outcome),
                )
        }
        return progress
    }

    /** A search by name also finds source, and the scope removes it. Each copy of a library function counts. */
    private fun QueryMatch.admitsEachCandidate(): Boolean =
        when (this) {
            QueryMatch.All,
            is QueryMatch.Name -> false
            is QueryMatch.LibraryFunction -> true
        }

    private fun SymbolDiscoveryBatch.selections(state: QueryExecutionState): List<SymbolDiscoverySelection> =
        candidates.indices.mapNotNull { ordinal ->
            when (val selected = SymbolDiscoverySelection.select(this, ordinal)) {
                is Refinement.Refined -> selected.value
                is Refinement.Rejected -> {
                    state.contractViolation = true
                    null
                }
            }
        }

    suspend fun discoverText(syntax: QueryTextDiscoverySyntax, state: QueryExecutionState): DiscoveryExecution =
        textDiscovery.discover(syntax, state)

    suspend fun refine(
        candidate: SymbolDiscoverySelection,
        declarationKinds: QueryDeclarationKinds?,
        state: QueryExecutionState,
    ): List<QuerySymbol> = buildList {
        when (val result = exact.resolve(SymbolResolutionRequest(candidate))) {
            is SymbolResolutionResult.Resolved -> {
                val selector = result.symbol.selector
                val textMatches =
                    candidate.candidate.textMatch?.let(QueryTextMatches::singleton) ?: QueryTextMatches.Empty
                if (!textMatches.belongsTo(selector)) {
                    state.failure(
                        QueryItemFailure.Refinement(
                            candidate,
                            io.github.amichne.kast.symbol.contract.SymbolExactRejection.COMPILER_CONTRACT_VIOLATION,
                        )
                    )
                    state.limit(QueryLimitation.REFINEMENT_INCOMPLETE)
                    state.contractViolation = true
                } else if (declarationKinds == null || selector.kind in declarationKinds.values) {
                    add(QuerySymbol(result.symbol.description, emptyList(), textMatches = textMatches))
                }
            }
            is SymbolResolutionResult.Rejected -> {
                state.failure(QueryItemFailure.Refinement(candidate, result.reason))
                state.limit(QueryLimitation.REFINEMENT_INCOMPLETE)
            }
        }
        val _ = state.observeTime()
    }

    suspend fun revalidate(
        selector: io.github.amichne.kast.symbol.contract.SymbolSelector,
        state: QueryExecutionState,
    ): List<QuerySymbol> = buildList {
        when (val result = exact.describe(ExactSymbolRequest(selector))) {
            is SymbolDescriptionResult.Described -> add(QuerySymbol(result.description, emptyList()))
            is SymbolDescriptionResult.Rejected -> {
                state.failure(QueryItemFailure.ExactReference(selector, result.reason))
                state.limit(QueryLimitation.REFINEMENT_INCOMPLETE)
                if (
                    result.reason ==
                        io.github.amichne.kast.symbol.contract.SymbolExactRejection.COMPILER_CONTRACT_VIOLATION
                ) {
                    state.contractViolation = true
                }
            }
        }
        val _ = state.observeTime()
    }

    suspend fun whereVisibility(
        symbol: QuerySymbol,
        predicate: QueryPredicate.Visibility,
        state: QueryExecutionState,
        resources: io.github.amichne.kast.kernel.ResourceBudget,
    ): List<QuerySymbol> = buildList {
        when (val result = source.read(visibilityRequest(symbol.selector, state, resources))) {
            is SourceReadResult.Complete ->
                when (val evidence = SourceDeclarationVisibility.admit(symbol.selector, result)) {
                    is Refinement.Refined -> if (evidence.value.visibility in predicate.values.values) add(symbol)
                    is Refinement.Rejected -> {
                        state.failure(QueryItemFailure.PredicateUnproven(symbol.selector))
                        state.limit(QueryLimitation.VISIBILITY_INCOMPLETE)
                    }
                }
            is SourceReadResult.Qualified -> {
                state.failure(QueryItemFailure.PredicateUnproven(symbol.selector))
                state.limit(QueryLimitation.VISIBILITY_INCOMPLETE)
            }
            is SourceReadResult.Rejected -> {
                state.failure(QueryItemFailure.Visibility(symbol.selector, result.reason))
                state.limit(QueryLimitation.VISIBILITY_INCOMPLETE)
            }
        }
        val _ = state.observeTime()
    }

    fun matchesPrimitive(symbol: QuerySymbol, predicate: QueryPredicate.Primitive): Boolean =
        with(symbol) {
            val primitive =
                when (predicate.field) {
                    io.github.amichne.kast.query.contract.QueryPrimitiveField.NAME -> description.name.value
                    io.github.amichne.kast.query.contract.QueryPrimitiveField.KIND ->
                        when (description.kind) {
                            io.github.amichne.kast.symbol.contract.CompilerSymbolKind.CLASSLIKE -> "class"
                            io.github.amichne.kast.symbol.contract.CompilerSymbolKind.CONSTRUCTOR -> "constructor"
                            io.github.amichne.kast.symbol.contract.CompilerSymbolKind.ENUM_ENTRY -> "enum_entry"
                            io.github.amichne.kast.symbol.contract.CompilerSymbolKind.FUNCTION -> "function"
                            io.github.amichne.kast.symbol.contract.CompilerSymbolKind.PROPERTY -> "property"
                            io.github.amichne.kast.symbol.contract.CompilerSymbolKind.TYPE_ALIAS -> "type_alias"
                        }
                    io.github.amichne.kast.query.contract.QueryPrimitiveField.FILE ->
                        fileFieldValue(description, predicate.value.text)
                }
            when (predicate.operator) {
                io.github.amichne.kast.query.contract.QueryPrimitiveOperator.EQUALS -> primitive == predicate.value.text
                io.github.amichne.kast.query.contract.QueryPrimitiveOperator.NOT_EQUALS ->
                    primitive != predicate.value.text
                io.github.amichne.kast.query.contract.QueryPrimitiveOperator.STARTS_WITH ->
                    primitive.startsWith(predicate.value.text)
                io.github.amichne.kast.query.contract.QueryPrimitiveOperator.ENDS_WITH ->
                    primitive.endsWith(predicate.value.text)
            }
        }

    suspend fun sourceWindow(
        symbol: QuerySymbol,
        state: QueryExecutionState,
        resources: io.github.amichne.kast.kernel.ResourceBudget,
    ): QuerySymbol {
        val result = source.read(sourceWindowRequest(symbol.selector, state, resources))
        val _ = state.observeTime()
        val projection =
            when (result) {
                is SourceReadResult.Complete -> result.text
                is SourceReadResult.Qualified -> result.text
                is SourceReadResult.Rejected -> {
                    state.failure(QueryItemFailure.Source(symbol.selector, QuerySourceFailure.Rejected(result.reason)))
                    state.limit(QueryLimitation.SOURCE_INCOMPLETE)
                    return symbol.copy(source = QuerySymbolSource.Rejected(result.reason))
                }
            }
        return when (projection) {
            is SourceTextProjection.Returned -> symbol.copy(source = QuerySymbolSource.Returned(projection))
            is SourceTextProjection.Withheld -> {
                state.failure(QueryItemFailure.Source(symbol.selector, QuerySourceFailure.Withheld(projection.reason)))
                state.limit(QueryLimitation.SOURCE_INCOMPLETE)
                symbol.copy(source = QuerySymbolSource.Withheld(projection.reason))
            }
            SourceTextProjection.NotRequested -> {
                state.contractViolation = true
                symbol
            }
        }
    }
}

internal sealed interface DiscoveryExecution {
    data object NotStarted : DiscoveryExecution

    data class Discovered(
        val values: List<SymbolDiscoverySelection>,
        val progress: SymbolDiscoveryProgress = SymbolDiscoveryProgress.Exhausted,
        val observation: io.github.amichne.kast.query.contract.QueryDiscoveryObservation? = null,
    ) : DiscoveryExecution

    data class Rejected(val result: QueryExecutionResult.Rejection) : DiscoveryExecution
}

/**
 * The FILE value that a literal compares with. Results present workspace files relative to the root, and discovery and
 * expansion scopes take relative directories, so a relative literal compares with the workspace-relative path. An
 * absolute literal compares with the canonical path. An external file has no relative form and keeps its URL.
 */
private fun fileFieldValue(description: SymbolDescription, literal: String): String =
    when (val file = description.file) {
        is io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity.External -> file.stableValue
        is io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity.Workspace ->
            if (java.nio.file.Path.of(literal).isAbsolute) {
                file.stableValue
            } else {
                java.nio.file.Path.of(description.selector.lease.workspaceRoot.value)
                    .relativize(java.nio.file.Path.of(file.stableValue))
                    .joinToString("/")
            }
    }
