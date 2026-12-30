package io.github.amichne.kast.query.service

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.query.contract.QueryAcceptedCompleteness
import io.github.amichne.kast.query.contract.QueryCallAbsenceFailure
import io.github.amichne.kast.query.contract.QueryExecutionRequest
import io.github.amichne.kast.query.contract.QueryExecutionResult
import io.github.amichne.kast.query.contract.QueryItemFailure
import io.github.amichne.kast.query.contract.QueryLimitation
import io.github.amichne.kast.query.contract.QueryPredicate
import io.github.amichne.kast.query.contract.QueryStepSyntax
import io.github.amichne.kast.relation.contract.RelationAcceptedCompleteness
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationByteCount
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationConfirmedReferenceTarget
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationIncompleteCoverage
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationOccurrence
import io.github.amichne.kast.relation.contract.RelationOperations
import io.github.amichne.kast.relation.contract.RelationOwnershipUnavailableCause
import io.github.amichne.kast.relation.contract.RelationProvenance
import io.github.amichne.kast.relation.contract.RelationProviderConsumption
import io.github.amichne.kast.relation.contract.RelationProviderItemDescriptor
import io.github.amichne.kast.relation.contract.RelationProviderLocator
import io.github.amichne.kast.relation.contract.RelationProviderState
import io.github.amichne.kast.relation.contract.RelationReadResult
import io.github.amichne.kast.relation.contract.RelationReferenceContext
import io.github.amichne.kast.relation.contract.RelationReferenceOccurrence
import io.github.amichne.kast.relation.contract.RelationReferenceOwnership
import io.github.amichne.kast.relation.contract.RelationReferenceUsage
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.relation.contract.RelationResultCount
import io.github.amichne.kast.relation.contract.RelationSearchBoundary
import io.github.amichne.kast.relation.contract.RelationWorkCount
import io.github.amichne.kast.source.contract.SourceReadOperations
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.DirectCallGap
import io.github.amichne.kast.symbol.contract.SymbolDescription
import io.github.amichne.kast.symbol.contract.SymbolDescriptionResult
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryCandidateLocation
import io.github.amichne.kast.symbol.contract.SymbolSelector
import io.github.amichne.kast.workspace.contract.assumedImported
import io.github.amichne.kast.workspace.contract.assumedUnimported
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/** A row stays only when a complete search of the callers finds no call of the function. */
class QueryCallAbsenceTest {
    private val fixture = QueryServiceTest()

    @Test
    fun `a complete search without a call keeps the function in a complete answer`() = runTest {
        val result = run(function(), Search(emptyList()))

        val complete = assertInstanceOf(QueryExecutionResult.Complete::class.java, result)
        assertEquals(listOf("charge"), complete.result.symbolRows().map { it.description.name.value })
    }

    @Test
    fun `an import a function value and a documentation link are no calls`() = runTest {
        val others =
            listOf(
                IMPORT,
                Reference(RelationReferenceContext.CALLABLE_REFERENCE, RelationReferenceUsage.FUNCTION_VALUE),
                Reference(RelationReferenceContext.CODE, RelationReferenceUsage.DOCUMENTATION),
            )

        val complete = assertInstanceOf(QueryExecutionResult.Complete::class.java, run(function(), Search(others)))

        assertEquals(listOf("charge"), complete.result.symbolRows().map { it.description.name.value })
    }

    @Test
    fun `one call removes the function from a complete answer although the search has gaps`() = runTest {
        for (gaps in listOf(emptySet(), GAPS)) {
            val result = run(function(), Search(listOf(CALL), gaps))

            val complete = assertInstanceOf(QueryExecutionResult.Complete::class.java, result)
            assertEquals(emptyList<Any>(), complete.result.symbolRows())
        }
    }

    @Test
    fun `a search with a gap and without a call leaves the function undecided and names the gap`() = runTest {
        val qualified =
            assertInstanceOf(QueryExecutionResult.Qualified::class.java, run(function(), Search(emptyList(), GAPS)))

        assertEquals(emptyList<Any>(), qualified.result.symbolRows())
        assertEquals(GAPS, qualified.result.omissions.map { it.evidence.reason }.toSet())
        assertEquals(listOf(QueryLimitation.RELATION_INCOMPLETE), qualified.coverage.limitations)
    }

    @Test
    fun `a gap of an earlier page stays open until a later page has a call`() = runTest {
        val first = Page(listOf(IMPORT), GAPS)

        val silent = run(function(), Search(first, Page(emptyList())))
        val qualified = assertInstanceOf(QueryExecutionResult.Qualified::class.java, silent)
        assertEquals(emptyList<Any>(), qualified.result.symbolRows())
        assertEquals(GAPS, qualified.result.omissions.map { it.evidence.reason }.toSet())

        val called = run(function(), Search(first, Page(listOf(CALL))))
        val complete = assertInstanceOf(QueryExecutionResult.Complete::class.java, called)
        assertEquals(emptyList<Any>(), complete.result.symbolRows())
    }

    @Test
    fun `a call on the first page ends the search`() = runTest {
        val search = Search(Page(listOf(CALL)), Page(emptyList()))

        assertInstanceOf(QueryExecutionResult.Complete::class.java, run(function(), search))
        assertEquals(1, search.reads)
    }

    @Test
    fun `a reference that Kast does not classify can be a call`() = runTest {
        val unknown = Reference(RelationReferenceContext.CODE, RelationReferenceUsage.MENTION)

        assertUndecided(function(), listOf(unknown), QueryCallAbsenceFailure.UnclassifiedReference)
    }

    @Test
    fun `a function whose calls a search can miss never counts as not called`() = runTest {
        val missed = QueryCallAbsenceFailure.CanMissCalls(DirectCallGap.STRING_CONVERSION)
        val toString = function("toString")

        assertUndecided(toString, emptyList(), missed)
        val called = assertInstanceOf(QueryExecutionResult.Complete::class.java, run(toString, Search(listOf(CALL))))
        assertEquals(emptyList<Any>(), called.result.symbolRows())
    }

    @Test
    fun `a class needs no search because source does not call it`() = runTest {
        val search = Search(emptyList())
        val result = run(fixture.selector(fixture.selection()), search)

        val qualified = assertInstanceOf(QueryExecutionResult.Qualified::class.java, result)
        val failure = assertInstanceOf(QueryItemFailure.CallAbsence::class.java, qualified.result.failures.single())
        assertEquals(QueryCallAbsenceFailure.CanMissCalls(DirectCallGap.NOT_A_FUNCTION), failure.reason)
        assertEquals(0, search.reads)
    }

    @Test
    fun `source roots that are not imported reject the query`() = runTest {
        val roots = assumedUnimported("core/src/test/kotlin")
        val result = run(function()) { RelationReadResult.SourceRootsNotImported(roots) }

        assertEquals(QueryExecutionResult.SourceRootsNotImported(roots), result)
    }

    private suspend fun assertUndecided(
        subject: SymbolSelector,
        references: List<Reference>,
        reason: QueryCallAbsenceFailure,
    ) {
        val qualified = assertInstanceOf(QueryExecutionResult.Qualified::class.java, run(subject, Search(references)))
        assertEquals(emptyList<Any>(), qualified.result.symbolRows())
        assertEquals(listOf(QueryItemFailure.CallAbsence(subject, reason)), qualified.result.failures)
    }

    /** Each case asks for a complete answer, as the public command does. */
    private suspend fun run(subject: SymbolSelector, relations: RelationOperations): QueryExecutionResult {
        val steps = listOf(QueryStepSyntax.Where(QueryPredicate.NotCalledIn(RelationSearchBoundary.WORKSPACE_SOURCES)))
        val base = fixture.request(fixture.exactReferencePlan(listOf(subject), steps), 100L)
        val request =
            QueryExecutionRequest.create(
                    plan = base.plan,
                    lease = base.lease,
                    budget = base.budget,
                    acceptedCompleteness = QueryAcceptedCompleteness.COMPLETE,
                )
                .refined()
        return QueryService(
                discovery = fixture.discoveryEmpty(false),
                exact =
                    fixture.exactOperations(
                        describe = { SymbolDescriptionResult.Described(SymbolDescription.from(it)) },
                        resolve = { error("No discovery expected") },
                    ),
                source = SourceReadOperations { error("No source expected") },
                relations = relations,
                traversal = unexpectedQueryTraversal(),
                traversalCeiling = queryTestTraversalCeiling(),
                clock = QueryNanoClock { 0L },
            )
            .run(request)
    }

    private fun function(name: String = "charge"): SymbolSelector {
        val selection = fixture.selection(name)
        val location =
            assertInstanceOf(
                SymbolDiscoveryCandidateLocation.Declaration::class.java,
                selection.candidate.location,
            )
        val identity = "sample.PaymentService.$name"
        val evidence =
            CompilerGroundedSymbolEvidence.fromBoundary(
                    file = location.file,
                    rawStartInclusive = location.offset.value,
                    rawEndExclusive = location.offset.value + 20,
                    rawName = name,
                    rawQualifiedIdentity = identity,
                    kind = CompilerSymbolKind.FUNCTION,
                    signature =
                        CanonicalCompilerSignature.function(
                                rawQualifiedIdentity = identity,
                                rawReceiverType = null,
                                rawContextReceiverTypes = emptyList(),
                                rawValueParameterTypes = emptyList(),
                                rawTypeParameterCount = 0,
                            )
                            .refined(),
                )
                .refined()
        return SymbolSelector.issue(selection, evidence).refined()
    }

    private data class Reference(val context: RelationReferenceContext, val usage: RelationReferenceUsage)

    /** The references of one page, and the limitations that make it incomplete. */
    private data class Page(val references: List<Reference>, val gaps: Set<RelationLimitation> = emptySet())

    /** Each page but the last one has a next page. The last one is complete when it has no gap. */
    private class Search(private vararg val pages: Page) : RelationOperations {
        constructor(
            references: List<Reference>,
            gaps: Set<RelationLimitation> = emptySet(),
        ) : this(Page(references, gaps))

        var reads = 0
            private set

        override suspend fun read(request: RelationRequest): RelationReadResult {
            val page = pages[reads]
            reads += 1
            assertEquals(RelationMeaning.References, request.meaning)
            assertEquals(RelationSearchBoundary.WORKSPACE_SOURCES, request.boundary)
            assertEquals(RelationAcceptedCompleteness.PARTIAL, request.acceptedCompleteness)
            val occurrences =
                page.references.mapIndexed { index, reference ->
                    reference.occurrence(request, reads * 100 + index * 10)
                }
            val batch = batch(request, occurrences)
            return when {
                reads < pages.size -> {
                    val next = progress(occurrences)
                    val limitations = page.gaps + RelationLimitation.RESULT_LIMIT_REACHED
                    val coverage =
                        RelationIncompleteCoverage.resumable(
                                batch = batch,
                                limitations = limitations,
                                nextProviderCursor = next.providerCursor,
                                providerState = next,
                            )
                            .refined()
                    RelationReadResult.Qualified(batch, coverage, assumedImported)
                }
                page.gaps.isEmpty() ->
                    RelationReadResult.Complete(batch, RelationCompilation.complete(batch).coverage, assumedImported)
                else -> {
                    val terminal = RelationCompilation.qualifiedTerminal(batch, page.gaps).refined()
                    RelationReadResult.Qualified(terminal.batch, terminal.coverage, assumedImported)
                }
            }
        }

        /** The provider consumed [occurrences] and still has one candidate. */
        private fun progress(occurrences: List<RelationReferenceOccurrence>): RelationProviderState {
            val file = occurrences.first().occurrence.file
            val pending = RelationOccurrence.fromBoundary(file, 900, 905).refined()
            val locators = (occurrences.map { it.occurrence } + pending).map(::locator)
            return occurrences.fold(RelationProviderState.references(locators)) { state, occurrence ->
                state.consume(RelationProviderConsumption.Confirmed(occurrence))
            }
        }

        private fun locator(occurrence: RelationOccurrence): RelationProviderLocator.Reference =
            RelationProviderLocator.Reference(
                occurrence.file,
                occurrence.range,
                RelationProviderItemDescriptor.parse("reference:${occurrence.range.startInclusive}").refined(),
            )

        private fun batch(request: RelationRequest, occurrences: List<RelationReferenceOccurrence>): RelationBatch =
            RelationBatch.create(
                    request = request,
                    facts = emptyList(),
                    encodedBytes =
                        RelationByteCount.parse(occurrences.sumOf { it.canonicalProjection().utf8Size() }).refined(),
                    examinedWorkUnits = RelationWorkCount.parse(1L).refined(),
                    resultCount = RelationResultCount.parse(occurrences.size).refined(),
                    referenceOccurrences = occurrences,
                )
                .refined()

        private fun Reference.occurrence(request: RelationRequest, offset: Int): RelationReferenceOccurrence {
            val subject = assertInstanceOf(RelationEndpoint.Subject::class.java, request.subject).selector
            return RelationReferenceOccurrence.confirmed(
                    request = request,
                    target =
                        RelationConfirmedReferenceTarget.fromCompiler(
                                request.subject,
                                CompilerGroundedSymbolEvidence.fromSelector(subject),
                            )
                            .refined(),
                    occurrence = RelationOccurrence.fromBoundary(subject.file, offset, offset + 5).refined(),
                    context = context,
                    usage = usage,
                    ownership =
                        RelationReferenceOwnership.Unavailable(RelationOwnershipUnavailableCause.entries.first()),
                    provenance = RelationProvenance.K2_AUTHORED_SOURCE,
                )
                .refined()
        }
    }

    private companion object {
        val IMPORT = Reference(RelationReferenceContext.IMPORT, RelationReferenceUsage.MENTION)
        val CALL = Reference(RelationReferenceContext.CODE, RelationReferenceUsage.CALL)
        val GAPS = setOf(RelationLimitation.UNRESOLVED_TARGET)

        fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
            when (this) {
                is Refinement.Refined -> value
                is Refinement.Rejected -> error("Invalid fixture: $failure")
            }
    }
}
