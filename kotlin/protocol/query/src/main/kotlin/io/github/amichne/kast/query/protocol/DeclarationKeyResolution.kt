package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.DeclarationKeyCandidateDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyRejectionReason
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryAcceptedCompletenessDocument
import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryDirectoryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryLocalDeclarationsDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryQuestionDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryRetentionModeDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.protocol.contract.SymbolDiscoveryMatchDocument
import io.github.amichne.kast.query.contract.QueryBudget
import io.github.amichne.kast.query.contract.QueryExecutionResult
import io.github.amichne.kast.query.contract.QueryRows
import io.github.amichne.kast.query.contract.QuerySymbol
import io.github.amichne.kast.symbol.contract.DeclarationKey
import io.github.amichne.kast.symbol.contract.DeclarationKeyAvailability
import io.github.amichne.kast.symbol.contract.DeclarationKeySearch

private const val MAXIMUM_CANDIDATES = 20
private const val NANOSECONDS_PER_MILLISECOND = 1_000_000L

/** The source that the pages read, and the budget that its resolution left. */
internal data class ResolvedQuerySource(val source: QueryFromDocument, val budget: QueryBudget)

/**
 * Replaces a key source with an exact reference to the one declaration that has the key.
 *
 * The key names a declaration and not a place, so a search by name finds the declarations that could have it, and the
 * compiler identity of each one decides. Only a complete search counts, whatever the run accepts: a partial one can
 * miss a second match, or the only one.
 */
internal class DeclarationKeyResolution(
    private val run: QueryRunRequest.Run,
    private val authority: QueryReferenceAuthority,
    private val allowance: QueryBudget,
    private val nanoTime: () -> Long,
    private val search:
        suspend (QueryRunRequest.Run, QueryBudget) -> Refinement<AccumulatedSymbolQuery, QueryRunRejection>,
) {
    private val started = nanoTime()
    private var consumedWork = 0L

    suspend fun resolve(): Refinement<ResolvedQuerySource, QueryRunRejection> =
        when (val source = run.from) {
            is QueryFromDocument.DeclarationKey -> resolve(source)
            is QueryFromDocument.Impact,
            is QueryFromDocument.TextWord,
            is QueryFromDocument.Library,
            is QueryFromDocument.Location,
            is QueryFromDocument.Symbols,
            is QueryFromDocument.References,
            is QueryFromDocument.Result -> Refinement.Refined(ResolvedQuerySource(source, allowance))
        }

    private suspend fun resolve(
        source: QueryFromDocument.DeclarationKey
    ): Refinement<ResolvedQuerySource, QueryRunRejection> {
        val key = DeclarationKey.parse(source.key.value).required()
        val found =
            when (val declarations = declarations(source, key.search)) {
                is Refinement.Refined -> declarations.value
                is Refinement.Rejected -> return declarations
            }
        val matches = found.filter { it.key == key }
        val match =
            matches.singleOrNull()
                ?: return Refinement.Rejected(
                    if (matches.isEmpty())
                        source.rejection(
                            DeclarationKeyRejectionReason.NOT_FOUND,
                            found.sortedByDescending { it.key.qualifiedName == key.qualifiedName },
                        )
                    else source.rejection(DeclarationKeyRejectionReason.AMBIGUOUS, matches)
                )
        return when (val issued = authority.issueExact(match.symbol.selector)) {
            is ExactSelectorIssuance.Issued ->
                when (val remaining = remainingBudget()) {
                    is Refinement.Refined ->
                        Refinement.Refined(
                            ResolvedQuerySource(
                                QueryFromDocument.References(
                                    bounded(listOf(QueryReferenceDocument.ExactSymbol(issued.selector)))
                                ),
                                remaining.value,
                            )
                        )
                    is Refinement.Rejected -> remaining
                }
            is ExactSelectorIssuance.Rejected ->
                Refinement.Rejected(
                    QueryRunRejection.ExecutionRejected(QueryExecutionRejectionDocument.INTERNAL_CONTRACT_VIOLATION)
                )
        }
    }

    private suspend fun declarations(
        source: QueryFromDocument.DeclarationKey,
        target: DeclarationKeySearch,
    ): Refinement<List<KeyedDeclaration>, QueryRunRejection> =
        when (target) {
            is DeclarationKeySearch.Named ->
                declarations(
                    source = source,
                    scope = source.scope,
                    match = target.simpleName.exactName(),
                    kind = target.kind.document(),
                )
            is DeclarationKeySearch.ConstructorOf -> constructors(source, target.owner)
        }

    /**
     * A constructor has no name to search for, so the search lists the constructors beside each class it could name.
     */
    private suspend fun constructors(
        source: QueryFromDocument.DeclarationKey,
        owner: DeclarationKey,
    ): Refinement<List<KeyedDeclaration>, QueryRunRejection> {
        val classes =
            when (val found = declarations(source, owner.search)) {
                is Refinement.Refined -> found.value
                is Refinement.Rejected -> return found
            }
        val owners = classes.filter { it.key == owner }
        if (owners.isEmpty()) return Refinement.Refined(classes)
        val constructors = mutableListOf<KeyedDeclaration>()
        for (directory in owners.map { it.symbol.directory() }.distinct()) {
            val scope =
                source.scope.copy(directory = QueryDirectoryScopeDocument(directory, QueryContainmentDocument.DIRECT))
            when (
                val found =
                    declarations(
                        source = source,
                        scope = scope,
                        match = QueryMatchDocument.All,
                        kind = QueryDeclarationKindDocument.CONSTRUCTOR,
                    )
            ) {
                is Refinement.Refined ->
                    constructors += found.value.filter { it.key.qualifiedName == owner.qualifiedName }
                is Refinement.Rejected -> return found
            }
        }
        return Refinement.Refined(constructors)
    }

    private suspend fun declarations(
        source: QueryFromDocument.DeclarationKey,
        scope: QueryScopeDocument,
        match: QueryMatchDocument,
        kind: QueryDeclarationKindDocument,
    ): Refinement<List<KeyedDeclaration>, QueryRunRejection> {
        val request =
            QueryRunRequest.Run(
                from = QueryFromDocument.Symbols(match, scope, bounded(listOf(kind))),
                steps = bounded(emptyList()),
                output = QueryOutputDocument.Symbols(bounded(emptyList())),
                execution = run.execution,
                retention = QueryRetentionModeDocument.DISCARD,
                executionBudget = run.executionBudget,
                executionMode = run.executionMode,
                acceptedCompleteness = QueryAcceptedCompletenessDocument.COMPLETE,
            )
        val budget =
            when (val remaining = remainingBudget()) {
                is Refinement.Refined -> remaining.value
                is Refinement.Rejected -> return remaining
            }
        val accumulated =
            when (val searched = search(request, budget)) {
                is Refinement.Refined -> searched.value
                is Refinement.Rejected -> return searched
            }
        consumedWork = consumedWork.saturatedAdd(accumulated.consumedWork)
        val execution = accumulated.execution
        val rows = (execution as? QueryExecutionResult.Complete)?.result?.rows
        val callbacks = QueryCallbackCompletion.from(QueryQuestionDocument.from(request))
        return if (rows is QueryRows.Symbols && completionProof(execution, callbacks) is Refinement.Refined)
            Refinement.Refined(
                rows.values.mapNotNull { it.keyed(authority) }.distinctBy { it.symbol.selector.fingerprint }
            )
        else Refinement.Rejected(source.rejection(DeclarationKeyRejectionReason.SEARCH_INCOMPLETE, emptyList()))
    }

    private fun remainingBudget(): Refinement<QueryBudget, QueryRunRejection> {
        val elapsed = (nanoTime() - started).coerceAtLeast(0L) / NANOSECONDS_PER_MILLISECOND
        val resources = allowance.resources
        return when (val remaining = resources.remainingAfter(consumedWork, elapsed)) {
            is Refinement.Refined -> Refinement.Refined(allowance.copy(resources = remaining.value))
            is Refinement.Rejected ->
                Refinement.Rejected(
                    QueryRunRejection.ExecutionRejected(
                        if (resources.hasTimeRemaining(elapsed)) QueryExecutionRejectionDocument.INVOCATION_WORK_LIMIT
                        else QueryExecutionRejectionDocument.INVOCATION_TIME_LIMIT
                    )
                )
        }
    }
}

/** A source declaration with the key that its compiler identity gives. */
private data class KeyedDeclaration(val key: DeclarationKey, val symbol: QuerySymbol)

private fun QuerySymbol.keyed(authority: QueryReferenceAuthority): KeyedDeclaration? =
    when (val availability = authority.declarationKey(selector)) {
        is DeclarationKeyAvailability.Available -> KeyedDeclaration(availability.key, this)
        is DeclarationKeyAvailability.Unavailable -> null
    }

/** The workspace-relative directory of a declaration that has a key, and so a workspace file. */
private fun QuerySymbol.directory(): ProtocolText {
    val relative = selector.file.stableValue.removePrefix(selector.lease.workspaceRoot.value.removeSuffix("/") + "/")
    return ProtocolText.parse(relative.substringBeforeLast('/', missingDelimiterValue = ".")).required()
}

private fun QueryFromDocument.DeclarationKey.rejection(
    reason: DeclarationKeyRejectionReason,
    declarations: List<KeyedDeclaration>,
): QueryRunRejection.DeclarationKeyRejected =
    QueryRunRejection.DeclarationKeyRejected(
        key = key,
        reason = reason,
        candidates = bounded(declarations.take(MAXIMUM_CANDIDATES).map(KeyedDeclaration::candidate)),
        omittedCandidates = (declarations.size - MAXIMUM_CANDIDATES).coerceAtLeast(0),
    )

private fun KeyedDeclaration.candidate(): DeclarationKeyCandidateDocument =
    DeclarationKeyCandidateDocument(
        DeclarationKeyDocument.from(key),
        ProtocolText.parse(symbol.description.file.stableValue).required(),
        ProtocolOffset.parse(symbol.description.nameOffset?.value ?: symbol.description.range.startInclusive)
            .required(),
    )

private fun String.exactName(): QueryMatchDocument =
    QueryMatchDocument.Name(
        ProtocolText.parse(this).required(),
        SymbolDiscoveryMatchDocument.EXACT_NAME,
        QueryLocalDeclarationsDocument.EXCLUDE,
    )

private fun <Value> bounded(values: List<Value>): BoundedProtocolList<Value> =
    BoundedProtocolList.create(values).required()
