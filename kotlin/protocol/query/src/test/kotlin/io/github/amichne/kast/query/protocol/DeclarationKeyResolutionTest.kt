package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyRejectionReason
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryAcceptedCompletenessDocument
import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryDirectoryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.query.contract.AdmittedQueryPlan
import io.github.amichne.kast.query.contract.QueryContinuationState
import io.github.amichne.kast.query.contract.QueryCount
import io.github.amichne.kast.query.contract.QueryCoverage
import io.github.amichne.kast.query.contract.QueryExecutionRequest
import io.github.amichne.kast.query.contract.QueryExecutionResult
import io.github.amichne.kast.query.contract.QueryItemFailure
import io.github.amichne.kast.query.contract.QueryLimitation
import io.github.amichne.kast.query.contract.QueryMatch
import io.github.amichne.kast.query.contract.QueryOperations
import io.github.amichne.kast.query.contract.QueryResult
import io.github.amichne.kast.query.contract.QueryRows
import io.github.amichne.kast.query.contract.QuerySymbol
import io.github.amichne.kast.query.contract.QueryTerminalReason
import io.github.amichne.kast.query.contract.QueryWorkCount
import io.github.amichne.kast.symbol.contract.DeclarationKey
import io.github.amichne.kast.symbol.contract.LibraryMember
import io.github.amichne.kast.symbol.contract.SymbolDescription
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryCandidate
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySelection
import io.github.amichne.kast.symbol.contract.SymbolExactRejection
import java.nio.file.Path
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/** NativeDeclarationKeyTest proves the keys against the compiler. These cases own budget and completeness. */
internal class DeclarationKeyResolutionTest : AutomaticSymbolQueryCase(WITHOUT_PARAMETERS) {
    private val source =
        QueryFromDocument.DeclarationKey(
            DeclarationKeyDocument.parse("v1:function:sample.subject:()").refined(),
            QueryScopeDocument(sourceSets = null, directory = null, packageName = null),
        )
    private val result = QueryResult(QueryRows.Symbols.of(listOf(row)), emptyList())
    private val one = QueryCount.parse(1).refined()
    private val complete = QueryExecutionResult.Complete.create(result, QueryCoverage.Complete(one))
    private val partial =
        QueryExecutionResult.Qualified(
            result,
            QueryCoverage.Qualified.create(one, setOf(QueryLimitation.DISCOVERY_INCOMPLETE)).refined(),
            QueryContinuationState.Terminal(QueryTerminalReason.UPSTREAM_INCOMPLETE),
        )

    @Test
    fun `the question reads the declaration that the search found, with the budget that the search left`() = runTest {
        val executions = mutableListOf<QueryExecutionRequest>()
        val outcome =
            protocol(executions, complete)
                .execute(request = keyed(), lease = fixture.authority, budget = budget, policy = policy())

        assertEquals(source, (outcome as OperationOutcome.Complete).evidence.payload.question.from)
        assertInstanceOf(AdmittedQueryPlan.Symbols::class.java, executions[0].plan)
        val question = assertInstanceOf(AdmittedQueryPlan.ExactReferences::class.java, executions[1].plan)
        assertEquals(listOf(fixture.selector.fingerprint), question.source.values.map { it.fingerprint })
        assertEquals(
            listOf(99L, 91L),
            executions.map { (it.budget.resources as ResourceBudget.Bounded).workUnitLimit.value },
        )
    }

    @Test
    fun `a partial search selects nothing, even for a run that accepts a partial answer`() = runTest {
        val executions = mutableListOf<QueryExecutionRequest>()
        val request = keyed().copy(acceptedCompleteness = QueryAcceptedCompletenessDocument.PARTIAL)
        val outcome =
            protocol(executions, partial)
                .execute(request = request, lease = fixture.authority, budget = budget, policy = policy())

        assertEquals(
            OperationOutcome.Rejected(
                QueryRunRejection.DeclarationKeyRejected(
                    key = source.key,
                    reason = DeclarationKeyRejectionReason.SEARCH_INCOMPLETE,
                    candidates = bounded(emptyList()),
                    omittedCandidates = 0,
                )
            ),
            outcome,
        )
        assertEquals(1, executions.size)
    }

    @Test
    fun `a search that spends the budget names the limit`() = runTest {
        val resources = budget.resources as ResourceBudget.Bounded
        val spent = budget.copy(resources = resources.copy(workUnitLimit = WorkUnitLimit.parse(8).refined()))
        assertEquals(
            OperationOutcome.Rejected(
                QueryRunRejection.ExecutionRejected(QueryExecutionRejectionDocument.INVOCATION_WORK_LIMIT)
            ),
            protocol(mutableListOf(), complete)
                .execute(request = keyed(), lease = fixture.authority, budget = spent, policy = policy()),
        )
        var now = 0L
        val clock = policy(nanoTime = { now })
        val protocol =
            CanonicalQueryProtocol(
                QueryOperations {
                    now += resources.elapsedTimeLimit.value * 1_000_000L
                    complete.observedWork(QueryWorkCount.parse(7).refined())
                },
                fixture.references,
            )
        assertEquals(
            OperationOutcome.Rejected(
                QueryRunRejection.ExecutionRejected(QueryExecutionRejectionDocument.INVOCATION_TIME_LIMIT)
            ),
            protocol.execute(request = keyed(), lease = fixture.authority, budget = budget, policy = clock),
        )
    }

    @Test
    fun `a library key reads the copies of its function, and no scope of source narrows it`() = runTest {
        val library = DeclarationKeyDocument.parse("v1:library:function:sample.subject:()").refined()
        val scoped = source.within(library, src)
        val rootFiles = root.copy(containment = QueryContainmentDocument.DIRECT)

        for ((from, reason, searches) in
            listOf(
                Triple(source.copy(key = library), DeclarationKeyRejectionReason.NOT_FOUND, 1),
                Triple(source.within(library, root), DeclarationKeyRejectionReason.NOT_FOUND, 1),
                Triple(source.within(library, rootFiles), DeclarationKeyRejectionReason.SCOPE_WITHOUT_LIBRARIES, 0),
                Triple(scoped, DeclarationKeyRejectionReason.SCOPE_WITHOUT_LIBRARIES, 0),
            )) {
            val executions = mutableListOf<QueryExecutionRequest>()
            val outcome =
                protocol(executions, complete)
                    .execute(
                        request = request.copy(from = from),
                        lease = fixture.authority,
                        budget = budget,
                        policy = policy(),
                    )

            assertEquals(reason, rejection(outcome).reason)
            val matches = executions.map { (it.plan as? AdmittedQueryPlan.Symbols)?.source?.match }
            assertEquals(
                List(searches) { library.member() },
                matches.map { (it as? QueryMatch.LibraryFunction)?.member },
            )
        }
    }

    /** A copy without a key can be the one that a call binds to, so the other copies prove nothing. */
    @Test
    fun `a copy whose signature does not resolve has no key, so the search proves nothing`() = runTest {
        val unresolved = RelationPagingFixture.published()
        val copies = listOf(row, QuerySymbol(SymbolDescription.from(unresolved.selector), emptyList()))
        val answer =
            QueryExecutionResult.Complete.create(
                QueryResult(QueryRows.Symbols.of(copies), emptyList()),
                QueryCoverage.Complete(QueryCount.parse(2).refined()),
            )
        val library = DeclarationKeyDocument.parse("v1:library:function:sample.subject:()").refined()
        val outcome =
            protocol(mutableListOf(), answer)
                .execute(
                    request = request.copy(from = source.copy(key = library)),
                    lease = fixture.authority,
                    budget = budget,
                    policy = policy(),
                )

        assertEquals(DeclarationKeyRejectionReason.DECLARATION_WITHOUT_KEY, rejection(outcome).reason)
    }

    /**
     * Only a search that ended says that a function has no key. The scope can also drop a file without a failure, and a
     * search for a constructor reads each other constructor of the directory.
     */
    @Test
    fun `an open search names a function without a key only when nothing else is open`() = runTest {
        val library = source.copy(key = DeclarationKeyDocument.parse("v1:library:function:sample.subject:()").refined())
        val unidentified = failure(SymbolExactRejection.COMPILER_IDENTITY_UNAVAILABLE)
        val refinement = QueryLimitation.REFINEMENT_INCOMPLETE
        val withoutKey = DeclarationKeyRejectionReason.DECLARATION_WITHOUT_KEY
        val incomplete = DeclarationKeyRejectionReason.SEARCH_INCOMPLETE

        for ((expected, from, open) in
            listOf(
                Triple(withoutKey, library, open(setOf(refinement), unidentified)),
                Triple(incomplete, source, open(setOf(refinement), unidentified)),
                Triple(incomplete, library, open(setOf(refinement))),
                Triple(incomplete, library, open(setOf(refinement, QueryLimitation.WORK_LIMIT_REACHED), unidentified)),
                Triple(
                    incomplete,
                    library,
                    open(setOf(refinement), unidentified, failure(SymbolExactRejection.STALE_LOCATION)),
                ),
            )) {
            val outcome =
                protocol(mutableListOf(), open)
                    .execute(
                        request = request.copy(from = from),
                        lease = fixture.authority,
                        budget = budget,
                        policy = policy(),
                    )

            assertEquals(expected, rejection(outcome).reason, "$from $open")
        }
    }

    private fun open(limitations: Set<QueryLimitation>, vararg failures: QueryItemFailure) =
        QueryExecutionResult.Qualified(
            QueryResult(QueryRows.Symbols.of(listOf(row)), failures.toList()),
            QueryCoverage.Qualified.create(one, limitations).refined(),
            QueryContinuationState.Terminal(QueryTerminalReason.UPSTREAM_INCOMPLETE),
        )

    private fun failure(reason: SymbolExactRejection): QueryItemFailure {
        val lease = fixture.authority
        val file = Path.of(lease.workspaceRoot.value).resolve("Subject.kt")
        val candidate =
            SymbolDiscoveryCandidate.fromBoundary(
                kind = SymbolDiscoveryKind.SYMBOL,
                rawName = "subject",
                lease = lease,
                nativePath = file,
                virtualFileUrl = "file://$file",
                rawOffset = 0,
            )
        val selection = SymbolDiscoverySelection.restore(lease, fixture.selector.scope, candidate.refined())
        return QueryItemFailure.Refinement(selection.refined(), reason)
    }

    private fun QueryFromDocument.DeclarationKey.within(
        key: DeclarationKeyDocument,
        directory: QueryDirectoryScopeDocument,
    ) = copy(key = key, scope = scope.copy(directory = directory))

    /** A public request without a scope arrives with this directory. */
    private val root =
        QueryDirectoryScopeDocument(ProtocolText.parse(".").refined(), QueryContainmentDocument.DESCENDANTS)

    private val src =
        QueryDirectoryScopeDocument(ProtocolText.parse("src").refined(), QueryContainmentDocument.DESCENDANTS)

    private fun rejection(outcome: QueryPublishedPage): QueryRunRejection.DeclarationKeyRejected =
        assertInstanceOf(
            QueryRunRejection.DeclarationKeyRejected::class.java,
            assertInstanceOf(OperationOutcome.Rejected::class.java, outcome).reason,
        )

    private fun DeclarationKeyDocument.member(): LibraryMember =
        when (val key = DeclarationKey.parse(value).refined()) {
            is DeclarationKey.Library -> key.member
            is DeclarationKey.Source -> error("$key names no library function")
        }

    private fun keyed() = request.copy(from = source)

    private fun protocol(executions: MutableList<QueryExecutionRequest>, answer: QueryExecutionResult) =
        CanonicalQueryProtocol(
            QueryOperations { execution ->
                executions += execution
                answer.observedWork(QueryWorkCount.parse(7).refined())
            },
            fixture.references,
        )
}
