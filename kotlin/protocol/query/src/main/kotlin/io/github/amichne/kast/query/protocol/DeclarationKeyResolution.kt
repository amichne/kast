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
import io.github.amichne.kast.query.contract.QueryItemFailure
import io.github.amichne.kast.query.contract.QueryLimitation
import io.github.amichne.kast.query.contract.QueryRows
import io.github.amichne.kast.query.contract.QuerySymbol
import io.github.amichne.kast.symbol.contract.DeclarationKey
import io.github.amichne.kast.symbol.contract.DeclarationKeyAvailability
import io.github.amichne.kast.symbol.contract.DeclarationKeySearch
import io.github.amichne.kast.symbol.contract.SymbolExactRejection

private const val MAXIMUM_CANDIDATES = 20

/**
 * Replaces a key source with an exact reference to the one source declaration that has the key, or to each copy of the
 * library function that has it.
 *
 * The key names a declaration and not a place, so a search by name finds the declarations that could have it, and the
 * compiler identity of each one decides. Only a complete search counts, whatever the run accepts: a partial one can
 * miss a second match, or the only one.
 */
internal class DeclarationKeyResolution(
    private val run: QueryRunRequest.Run,
    private val authority: QueryReferenceAuthority,
    private val meter: QueryInvocationMeter,
    private val search:
        suspend (QueryRunRequest.Run, QueryBudget) -> Refinement<AccumulatedSymbolQuery, QueryRunRejection>,
) {
    suspend fun resolve(): Refinement<QueryFromDocument, QueryRunRejection> =
        when (val source = run.from) {
            is QueryFromDocument.DeclarationKey -> resolve(source)
            is QueryFromDocument.Impact,
            is QueryFromDocument.TextWord,
            is QueryFromDocument.Library,
            is QueryFromDocument.Location,
            is QueryFromDocument.Symbols,
            is QueryFromDocument.References,
            is QueryFromDocument.Result -> Refinement.Refined(source)
        }

    private suspend fun resolve(
        source: QueryFromDocument.DeclarationKey
    ): Refinement<QueryFromDocument, QueryRunRejection> {
        val matches =
            when (val key = DeclarationKey.parse(source.key.value).required()) {
                is DeclarationKey.Source -> declaration(source, key)
                is DeclarationKey.Library -> copies(source, key)
            }
        return when (matches) {
            is Refinement.Refined -> references(matches.value)
            is Refinement.Rejected -> matches
        }
    }

    private fun references(matches: List<KeyedDeclaration>): Refinement<QueryFromDocument, QueryRunRejection> {
        val references = mutableListOf<QueryReferenceDocument.ExactSymbol>()
        for (match in matches) {
            when (val issued = authority.issueExact(match.symbol.selector)) {
                is ExactSelectorIssuance.Issued -> references += QueryReferenceDocument.ExactSymbol(issued.selector)
                is ExactSelectorIssuance.Rejected ->
                    return Refinement.Rejected(
                        QueryRunRejection.ExecutionRejected(QueryExecutionRejectionDocument.INTERNAL_CONTRACT_VIOLATION)
                    )
            }
        }
        return Refinement.Refined(QueryFromDocument.References(bounded(references)))
    }

    /** The one declaration of the source that has [key]. */
    private suspend fun declaration(
        source: QueryFromDocument.DeclarationKey,
        key: DeclarationKey.Source,
    ): Refinement<List<KeyedDeclaration>, QueryRunRejection> {
        val found =
            when (val declarations = declarations(source, key.search)) {
                is Refinement.Refined -> declarations.value
                is Refinement.Rejected -> return declarations
            }
        val matches = found.filter { it.key == key }
        return when (matches.size) {
            0 -> source.absent(key, found)
            1 -> Refinement.Refined(matches)
            else -> Refinement.Rejected(source.rejection(DeclarationKeyRejectionReason.AMBIGUOUS, matches))
        }
    }

    /**
     * Each library of the build that declares the function has its own copy, and a call binds to one of them. So a key
     * means all copies, and one that the compiler gives no key can be the copy that some call binds to.
     */
    private suspend fun copies(
        source: QueryFromDocument.DeclarationKey,
        key: DeclarationKey.Library,
    ): Refinement<List<KeyedDeclaration>, QueryRunRejection> {
        if (!source.scope.isWholeWorkspace)
            return Refinement.Rejected(
                source.rejection(DeclarationKeyRejectionReason.SCOPE_WITHOUT_LIBRARIES, emptyList())
            )
        val symbols =
            when (val declared = symbols(source, source, QueryExecutionResult::openLibraryReason)) {
                is Refinement.Refined -> declared.value
                is Refinement.Rejected -> return declared
            }
        val found = symbols.mapNotNull { it.keyed(authority) }
        val copies = found.filter { it.key == key }
        return when {
            found.size < symbols.size ->
                Refinement.Rejected(
                    source.rejection(DeclarationKeyRejectionReason.DECLARATION_WITHOUT_KEY, emptyList())
                )
            copies.isEmpty() -> source.absent(key, found.distinctBy { it.key })
            else -> Refinement.Refined(copies)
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
        owner: DeclarationKey.Source,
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
    ): Refinement<List<KeyedDeclaration>, QueryRunRejection> =
        when (
            val found =
                symbols(source, QueryFromDocument.Symbols(match, scope, bounded(listOf(kind)))) {
                    DeclarationKeyRejectionReason.SEARCH_INCOMPLETE
                }
        ) {
            is Refinement.Refined -> Refinement.Refined(found.value.mapNotNull { it.keyed(authority) })
            is Refinement.Rejected -> found
        }

    private suspend fun symbols(
        source: QueryFromDocument.DeclarationKey,
        from: QueryFromDocument,
        openReason: (QueryExecutionResult) -> DeclarationKeyRejectionReason,
    ): Refinement<List<QuerySymbol>, QueryRunRejection> {
        val request =
            QueryRunRequest.Run(
                from = from,
                steps = bounded(emptyList()),
                output = QueryOutputDocument.Symbols(bounded(emptyList())),
                execution = run.execution,
                retention = QueryRetentionModeDocument.DISCARD,
                executionBudget = run.executionBudget,
                executionMode = run.executionMode,
                acceptedCompleteness = QueryAcceptedCompletenessDocument.COMPLETE,
            )
        val budget =
            when (val remaining = meter.remaining()) {
                is Refinement.Refined -> remaining.value
                is Refinement.Rejected -> return remaining
            }
        val accumulated =
            when (val searched = search(request, budget)) {
                is Refinement.Refined -> searched.value
                is Refinement.Rejected -> return searched
            }
        meter.consume(accumulated.consumedWork)
        val execution = accumulated.execution
        val rows = (execution as? QueryExecutionResult.Complete)?.result?.rows
        val callbacks = QueryCallbackCompletion.from(QueryQuestionDocument.from(request))
        return if (rows is QueryRows.Symbols && completionProof(execution, callbacks) is Refinement.Refined)
            Refinement.Refined(rows.values.distinctBy { it.selector.fingerprint })
        else Refinement.Rejected(source.rejection(openReason(execution), emptyList()))
    }
}

/**
 * Why a search for a library function that is not complete proves neither one match nor none. A larger budget helps a
 * search that stopped, but not one that ended with a function that the compiler cannot identify.
 */
private fun QueryExecutionResult.openLibraryReason(): DeclarationKeyRejectionReason =
    when (this) {
        is QueryExecutionResult.Qualified ->
            if (
                coverage.limitations == listOf(QueryLimitation.REFINEMENT_INCOMPLETE) &&
                    result.failures.isNotEmpty() &&
                    result.failures.all(QueryItemFailure::withoutIdentity)
            )
                DeclarationKeyRejectionReason.DECLARATION_WITHOUT_KEY
            else DeclarationKeyRejectionReason.SEARCH_INCOMPLETE
        is QueryExecutionResult.Complete,
        is QueryExecutionResult.ImpactRejected,
        is QueryExecutionResult.Rejected,
        is QueryExecutionResult.SourceRootsNotImported -> DeclarationKeyRejectionReason.SEARCH_INCOMPLETE
    }

private val withoutIdentity =
    setOf(SymbolExactRejection.UNSUPPORTED_DECLARATION, SymbolExactRejection.COMPILER_IDENTITY_UNAVAILABLE)

private fun QueryItemFailure.withoutIdentity(): Boolean =
    this is QueryItemFailure.Refinement && reason in withoutIdentity

/** A declaration with the key that its compiler identity gives. */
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

/** The declarations with the name of [key] come first, because another signature is the likely mistake. */
private fun QueryFromDocument.DeclarationKey.absent(
    key: DeclarationKey,
    found: List<KeyedDeclaration>,
): Refinement.Rejected<QueryRunRejection> =
    Refinement.Rejected(
        rejection(
            DeclarationKeyRejectionReason.NOT_FOUND,
            found.sortedByDescending { it.key.qualifiedName == key.qualifiedName },
        )
    )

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
