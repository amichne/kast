package io.github.amichne.kast.traversal.service

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationOperations
import io.github.amichne.kast.relation.contract.RelationReadPosition
import io.github.amichne.kast.relation.contract.RelationReadResult
import io.github.amichne.kast.traversal.contract.TraversalDepthLimit
import io.github.amichne.kast.traversal.contract.TraversalLimitation
import io.github.amichne.kast.traversal.contract.TraversalPendingState
import io.github.amichne.kast.traversal.contract.TraversalPlan
import io.github.amichne.kast.traversal.contract.TraversalQualification
import io.github.amichne.kast.traversal.contract.TraversalResult
import io.github.amichne.kast.traversal.contract.TraversalStrategy
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.UnimportedSourceRoots
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import java.nio.file.Path
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TraversalServiceTest {
    private val fixture = TraversalTestFixture()
    private val a = fixture.selector("a", 10)
    private val b = fixture.selector("b", 20)
    private val c = fixture.selector("c", 30)

    @Test
    fun `public factory preserves exact related endpoint authority across hops`() {
        val requests = mutableListOf<io.github.amichne.kast.relation.contract.RelationRequest>()
        var related: RelationEndpoint.Resolved? = null
        val relations = RelationOperations { request ->
            requests += request
            val targets =
                if (request.subject.fingerprint.value == a.fingerprint.value) {
                    listOf(fixture.endpoint(request.subject, b).also { related = it })
                } else {
                    assertSame(related, request.subject)
                    emptyList()
                }
            fixture.completeRelationResult(request, targets)
        }

        val result = runSuspend { traversalOperations(relations, TraversalNanoClock { 0L }).run(fixture.plan(a)) }

        assertInstanceOf(TraversalResult.Complete::class.java, result)
        assertEquals(2, requests.size)
        assertSame(a, (requests.first().subject as RelationEndpoint.Subject).selector)
        assertSame(related, requests.last().subject)
    }

    @Test
    fun `fast relation reads reach the second depth within one request budget`() {
        val requests = mutableListOf<io.github.amichne.kast.relation.contract.RelationRequest>()
        val relations = RelationOperations { request ->
            requests += request
            val targets =
                when (request.subject.fingerprint.value) {
                    a.fingerprint.value -> listOf(fixture.endpoint(request.subject, b))
                    b.fingerprint.value -> listOf(fixture.endpoint(request.subject, c))
                    else -> emptyList()
                }
            fixture.completeRelationResult(request, targets)
        }
        val plan =
            fixture.plan(
                a,
                aggregateTime = 60_000L,
                oneHop = fixture.relationBudget(time = 60_000L),
            )

        val result =
            assertInstanceOf(
                TraversalResult.Complete::class.java,
                runSuspend { traversalOperations(relations, TraversalNanoClock { 0L }).run(plan) },
            )

        assertTrue(result.page.partialExpansions.isEmpty())
        assertEquals(listOf(1, 2), result.page.records.map { it.depth.value })
        assertEquals(3, requests.size)
    }

    @Test
    fun `a hop over an unimported source root rejects the walk with every named root`() {
        val model =
            (WorkspaceSearchScopeModel.compile(
                    a.lease.workspaceRoot,
                    ImportedWorkspaceModelState.COMPLETE,
                    listOf(
                        WorkspaceSourceRootBoundary(
                            ideaModuleName = "core.main",
                            linkedBuildRoot = Path.of(a.lease.workspaceRoot.value),
                            gradleProjectPath = ":core",
                            sourceSetName = "main",
                            sourceRoot = Path.of(a.lease.workspaceRoot.value, "core/src/main/java"),
                            sourceKind = WorkspaceSourceRootKind.PRODUCTION,
                            provenance = WorkspaceSourceRootProvenance.AUTHORED,
                        )
                    ),
                ) as WorkspaceSearchScopeModelCompilation.Compiled)
                .model
        val roots = UnimportedSourceRoots.of(model, model.sourceRoots.single(), emptyList())
        val operations =
            traversalOperations(
                { request ->
                    if (request.subject.fingerprint.value == a.fingerprint.value)
                        fixture.completeRelationResult(request, listOf(fixture.endpoint(request.subject, b)))
                    else RelationReadResult.SourceRootsNotImported(roots)
                },
                TraversalNanoClock { 0L },
            )

        val result = runSuspend { operations.run(fixture.plan(a, oneHop = fixture.relationBudget())) }

        assertEquals(TraversalResult.SourceRootsNotImported(roots), result)
    }

    @Test
    fun `resumes use fresh clocks and publish cumulative committed progress`() {
        var nanos = 0L
        val relations = RelationOperations { request ->
            nanos += 5_000_000L
            val targets =
                when (request.subject.fingerprint.value) {
                    a.fingerprint.value -> listOf(fixture.endpoint(request.subject, b))
                    b.fingerprint.value -> listOf(fixture.endpoint(request.subject, c))
                    else -> emptyList()
                }
            fixture.completeRelationResult(request, targets)
        }
        val operations = traversalOperations(relations, TraversalNanoClock { nanos })
        var plan = fixture.plan(a, aggregateTime = 5L, oneHop = fixture.relationBudget(time = 5L))
        for (sequence in 1L..3L) {
            val result = runSuspend { operations.run(plan) }
            val page =
                when (result) {
                    is TraversalResult.Complete -> result.page
                    is TraversalResult.Qualified -> result.page
                    is TraversalResult.Rejected -> error("unexpected rejection: ${result.reason}")
                    is TraversalResult.SourceRootsNotImported -> error("unexpected unimported roots: ${result.roots}")
                }
            assertEquals(sequence, page.progress.checkpointSequence)
            assertEquals(sequence, page.progress.totalReads)
            assertEquals(minOf(sequence, 2L), page.progress.totalEdges)
            assertEquals(minOf(sequence.toInt(), 2), page.progress.maximumDepthReached)
            if (sequence < 3L) {
                val qualified = assertInstanceOf(TraversalResult.Qualified::class.java, result)
                val resume = assertInstanceOf(TraversalQualification.Resumable::class.java, qualified.qualification)
                assertEquals(page.progress, resume.continuation.checkpoint.progress)
                plan =
                    TraversalPlan.resume(
                            selector = a,
                            meaning = RelationMeaning.Callees,
                            budget = plan.budget,
                            continuation = resume.continuation,
                        )
                        .refined()
            } else {
                assertInstanceOf(TraversalResult.Complete::class.java, result)
            }
        }
    }

    @Test
    fun `bounded fan out reaches deeper evidence without exhausting the root provider`() {
        val visited = mutableListOf<String>()
        val reader = OneHopRelationReader { request ->
            visited += request.node.fingerprint.value
            assertEquals(1, request.budget.resources.bounded().resultLimit.value)
            when (request.node.fingerprint.value) {
                a.fingerprint.value ->
                    fixture.qualifiedRead(request, listOf(b), RelationLimitation.RESULT_LIMIT_REACHED)
                b.fingerprint.value -> fixture.completeRead(request, listOf(c))
                else -> fixture.completeRead(request, emptyList())
            }
        }
        val ordinary = fixture.plan(a)
        val strategy = TraversalStrategy.BoundedFanOut(ResultLimit.parse(1).refined())
        val plan =
            TraversalPlan.start(
                    selector = a,
                    meaning = RelationMeaning.Callees,
                    budget = ordinary.budget,
                    strategy = strategy,
                )
                .refined()
        val result =
            assertInstanceOf(TraversalResult.Qualified::class.java, runSuspend { TraversalService(reader).run(plan) })
        assertEquals(listOf(1, 2), result.page.records.map { it.depth.value })
        assertEquals(listOf(a.fingerprint.value, b.fingerprint.value, c.fingerprint.value), visited)
        assertInstanceOf(TraversalQualification.TerminalIncomplete::class.java, result.qualification)
        assertEquals(setOf(RelationLimitation.RESULT_LIMIT_REACHED), result.qualification.relationLimitations)
        assertEquals(strategy, result.page.plan.strategy)
        val partial = result.page.partialExpansions.single()
        assertEquals(a.fingerprint.value, partial.entry.node.fingerprint.value)
        assertEquals(0, partial.entry.depth.value)
        assertEquals(setOf(RelationLimitation.RESULT_LIMIT_REACHED), partial.limitations)
        assertEquals("NOT_EXPLORED", partial.remainder.name)
    }

    @Test
    fun `continuation cannot change depth or exploration strategy`() {
        val reader = InMemoryRelationReader(linkedMapOf(a to listOf(b), b to emptyList()), fixture)
        val plan = fixture.plan(a, aggregateRecords = 1, oneHop = fixture.relationBudget(records = 1))
        val result =
            assertInstanceOf(TraversalResult.Qualified::class.java, runSuspend { TraversalService(reader).run(plan) })
        val continuation =
            assertInstanceOf(TraversalQualification.Resumable::class.java, result.qualification).continuation
        assertInstanceOf(
            Refinement.Rejected::class.java,
            TraversalPlan.resume(
                selector = a,
                meaning = RelationMeaning.Callees,
                budget =
                    plan.budget
                        .bounded()
                        .copy(
                            extent =
                                io.github.amichne.kast.traversal.contract.TraversalExtent.ThroughDepth(
                                    TraversalDepthLimit.parse(3).refined()
                                )
                        ),
                continuation = continuation,
            ),
        )
        assertInstanceOf(
            Refinement.Rejected::class.java,
            TraversalPlan.resume(
                selector = a,
                meaning = RelationMeaning.Callees,
                budget = plan.budget,
                continuation = continuation,
                strategy = TraversalStrategy.BoundedFanOut(ResultLimit.parse(1).refined()),
            ),
        )
    }

    @Test
    fun `public factory resumes the exact relation continuation`() {
        val requests = mutableListOf<io.github.amichne.kast.relation.contract.RelationRequest>()
        val relations = RelationOperations { request ->
            requests += request
            when (request.position) {
                RelationReadPosition.Start -> fixture.qualifiedRelationResult(request)
                is RelationReadPosition.Resume -> fixture.completeRelationResult(request, emptyList())
            }
        }
        val plan = fixture.plan(a)
        val stopped =
            assertInstanceOf(
                TraversalResult.Qualified::class.java,
                runSuspend { traversalOperations(relations, TraversalNanoClock { 0L }).run(plan) },
            )
        val stoppedQualification =
            assertInstanceOf(
                TraversalQualification.Resumable::class.java,
                stopped.qualification,
            )
        assertEquals(
            io.github.amichne.kast.relation.contract.RelationOmissionMeasurement.UnmeasuredOnPage,
            stopped.page.partialExpansions.single().omissions.single().measurement,
        )
        assertTrue(stoppedQualification.continuation.checkpoint.retainedOmissions.isEmpty())
        val resumed =
            TraversalPlan.resume(
                    a,
                    RelationMeaning.Callees,
                    plan.budget,
                    stoppedQualification.continuation,
                )
                .refined()

        val exhausted =
            assertInstanceOf(
                TraversalResult.Complete::class.java,
                runSuspend { traversalOperations(relations, TraversalNanoClock { 0L }).run(resumed) },
            )
        assertTrue(exhausted.page.inheritedOmissions.isEmpty())

        assertExactContinuation(stoppedQualification, requests.last().position)
    }

    private fun assertExactContinuation(
        qualification: TraversalQualification.Resumable,
        position: RelationReadPosition,
    ) {
        val resumedPosition = assertInstanceOf(RelationReadPosition.Resume::class.java, position)
        val pending = qualification.continuation.checkpoint.pending as TraversalPendingState.Active
        assertEquals(pending.read.relationContinuation.fingerprint, resumedPosition.continuation.fingerprint)
    }

    @Test
    fun `cycles terminate once and equivalent graph insertion orders are deterministic`() {
        val firstReader =
            InMemoryRelationReader(
                linkedMapOf(a to listOf(c, b), b to listOf(c, a), c to listOf(a)),
                fixture,
            )
        val secondReader =
            InMemoryRelationReader(
                linkedMapOf(c to listOf(a), b to listOf(a, c), a to listOf(b, c)),
                fixture,
            )
        val plan = fixture.plan(a)

        val first =
            assertInstanceOf(
                TraversalResult.Complete::class.java,
                runSuspend { TraversalService(firstReader).run(plan) },
            )
        val second =
            assertInstanceOf(
                TraversalResult.Complete::class.java,
                runSuspend { TraversalService(secondReader).run(plan) },
            )

        assertEquals(5, first.coverage.exactRecordCount.value)
        assertEquals(
            first.page.records.map { it.canonicalProjection() },
            second.page.records.map { it.canonicalProjection() },
        )
        assertEquals(3, firstReader.requests.size)
        assertEquals(
            3,
            firstReader.requests.map { it.node.fingerprint }.distinct().size,
        )
        assertTrue(firstReader.requests.all { it.meaning == RelationMeaning.Callees })
        assertTrue(firstReader.requests.all { it.scope == plan.scope })
        assertTrue(firstReader.requests.all { it.budget == plan.budget.oneHop })
    }

    @Test
    fun `every resumable aggregate bound qualifies with a continuation`() {
        val graph = linkedMapOf(a to listOf(b, c), b to emptyList(), c to emptyList())
        val baseline =
            assertInstanceOf(
                TraversalResult.Complete::class.java,
                runSuspend { TraversalService(InMemoryRelationReader(graph, fixture)).run(fixture.plan(a)) },
            )
        val exactBytes = baseline.page.encodedBytes.value
        val cases =
            listOf(
                TraversalLimitation.RECORD_LIMIT_REACHED to
                    fixture.plan(
                        a,
                        aggregateRecords = 2,
                        oneHop = fixture.relationBudget(records = 2),
                    ),
                TraversalLimitation.BYTE_LIMIT_REACHED to
                    fixture.plan(
                        a,
                        aggregateBytes = exactBytes,
                        oneHop = fixture.relationBudget(bytes = exactBytes),
                    ),
                TraversalLimitation.WORK_LIMIT_REACHED to
                    fixture.plan(
                        a,
                        aggregateWork = 2L,
                        oneHop = fixture.relationBudget(work = 2L),
                    ),
                TraversalLimitation.TIME_LIMIT_REACHED to
                    fixture.plan(
                        a,
                        aggregateTime = 1L,
                        oneHop = fixture.relationBudget(time = 1L),
                    ),
                TraversalLimitation.FRONTIER_LIMIT_REACHED to
                    fixture.plan(
                        a,
                        frontier = 1,
                    ),
            )

        cases.forEach { (expected, plan) ->
            val result =
                assertInstanceOf(
                    TraversalResult.Qualified::class.java,
                    runSuspend { TraversalService(InMemoryRelationReader(graph, fixture)).run(plan) },
                    expected.name,
                )
            assertEquals(setOf(expected), result.qualification.limitations, expected.name)
            val qualification =
                assertInstanceOf(
                    TraversalQualification.Resumable::class.java,
                    result.qualification,
                    expected.name,
                )
            assertEquals(plan.identity, qualification.continuation.identity, expected.name)
        }
    }

    @Test
    fun depthBoundIsExhaustiveUniverse() {
        val d = fixture.selector("d", 40)
        val graph = linkedMapOf(a to listOf(b), b to listOf(c), c to listOf(d), d to emptyList())
        val reader = InMemoryRelationReader(graph, fixture)
        val result =
            assertInstanceOf(
                TraversalResult.Complete::class.java,
                runSuspend { TraversalService(reader).run(fixture.plan(a, depth = 2)) },
            )

        assertEquals(
            listOf(Triple("a", "b", 1), Triple("b", "c", 2)),
            result.page.records.map { Triple(it.fact.source.name.value, it.related.name.value, it.depth.value) },
        )
        assertEquals(listOf("a", "b"), reader.requests.map { it.node.endpoint.name.value })
        assertEquals(2, result.coverage.exactRecordCount.value)
        assertTrue(result.page.partialExpansions.isEmpty())
    }

    @Test
    fun `bounded fan out completes at requested depth without expanding boundary nodes`() {
        val fixture = TraversalTestFixture()
        val a = fixture.selector("a", 10)
        val b = fixture.selector("b", 20)
        val reader = InMemoryRelationReader(linkedMapOf(a to listOf(b), b to emptyList()), fixture)
        val plan =
            TraversalPlan.start(
                    a,
                    RelationMeaning.Callees,
                    fixture.plan(a, depth = 1).budget,
                    TraversalStrategy.BoundedFanOut(ResultLimit.parse(1).refined()),
                )
                .refined()

        val result =
            assertInstanceOf(
                TraversalResult.Complete::class.java,
                runSuspend { TraversalService(reader).run(plan) },
            )

        assertEquals(listOf("a"), reader.requests.map { it.node.endpoint.name.value })
        assertEquals(listOf("b"), result.page.records.map { it.related.name.value })
        assertEquals(1, result.coverage.exactRecordCount.value)
        assertTrue(result.page.partialExpansions.isEmpty())
    }

    @Test
    fun `unused one hop capacity remains available to prove frontier exhaustion`() {
        val graph = linkedMapOf(a to listOf(b), b to emptyList())
        val budget = fixture.relationBudget(records = 2, bytes = 100_000L, work = 10L, time = 10L)

        val result = runSuspend {
            TraversalService(InMemoryRelationReader(graph, fixture))
                .run(fixture.plan(a, aggregateRecords = 2, oneHop = budget))
        }

        val complete = assertInstanceOf(TraversalResult.Complete::class.java, result)
        assertEquals(1, complete.coverage.exactRecordCount.value)
    }

    @Test
    fun `incomplete one hop evidence remains qualified with relation continuation`() {
        val reader =
            InMemoryRelationReader(
                linkedMapOf(a to listOf(b), b to emptyList()),
                fixture,
                qualified = setOf(a.fingerprint.value),
            )

        val result =
            assertInstanceOf(
                TraversalResult.Qualified::class.java,
                runSuspend { TraversalService(reader).run(fixture.plan(a)) },
            )

        assertEquals(
            setOf(TraversalLimitation.ONE_HOP_INCOMPLETE),
            result.qualification.limitations,
        )
        assertEquals(
            setOf(RelationLimitation.PROVIDER_INCOMPLETE),
            result.qualification.relationLimitations,
        )
        val qualification =
            assertInstanceOf(
                TraversalQualification.Resumable::class.java,
                result.qualification,
            )
        val pending =
            assertInstanceOf(
                TraversalPendingState.Active::class.java,
                qualification.continuation.checkpoint.pending,
            )
        assertEquals(a.fingerprint.value, pending.read.entry.node.fingerprint.value)
        val partial = result.page.partialExpansions.single()
        assertEquals(a.fingerprint.value, partial.entry.node.fingerprint.value)
        assertEquals("CONTINUATION_RETAINED", partial.remainder.name)
        assertEquals(setOf(RelationLimitation.PROVIDER_INCOMPLETE), partial.limitations)
    }

    @Test
    fun `terminal incomplete one hop has no traversal continuation`() {
        val relations = RelationOperations { request -> fixture.terminalRelationResult(request) }

        val result =
            assertInstanceOf(
                TraversalResult.Qualified::class.java,
                runSuspend { traversalOperations(relations, TraversalNanoClock { 0L }).run(fixture.plan(a)) },
            )

        assertInstanceOf(
            TraversalQualification.TerminalIncomplete::class.java,
            result.qualification,
        )
        assertEquals(
            setOf(RelationLimitation.UNRESOLVED_TARGET),
            result.qualification.relationLimitations,
        )
    }

    @Test
    fun `terminal incomplete one hop does not hide remaining frontier work`() {
        val requests = mutableListOf<io.github.amichne.kast.relation.contract.RelationRequest>()
        val relations = RelationOperations { request ->
            requests += request
            if (request.subject.fingerprint.value == a.fingerprint.value) {
                fixture.terminalRelationResult(
                    request,
                    listOf(fixture.endpoint(request.subject, b)),
                )
            } else {
                fixture.completeRelationResult(request, emptyList())
            }
        }

        val observed = runSuspend { traversalOperations(relations, TraversalNanoClock { 0L }).run(fixture.plan(a)) }
        val result = assertInstanceOf(TraversalResult.Qualified::class.java, observed, observed.toString())

        assertInstanceOf(
            TraversalQualification.TerminalIncomplete::class.java,
            result.qualification,
        )
        assertEquals(2, requests.size)
        assertEquals(
            listOf(a.fingerprint.value, b.fingerprint.value),
            requests.map { it.subject.fingerprint.value },
        )
        assertEquals(1, result.page.records.size)
    }

    @Test
    fun `terminal incomplete evidence survives an aggregate continuation`() {
        val relations = RelationOperations { request ->
            if (request.subject.fingerprint.value == a.fingerprint.value) {
                fixture.terminalRelationResult(
                    request,
                    listOf(fixture.endpoint(request.subject, b)),
                )
            } else {
                fixture.completeRelationResult(request, emptyList())
            }
        }
        val limited =
            fixture.plan(
                a,
                aggregateRecords = 1,
                oneHop = fixture.relationBudget(records = 1),
            )

        val first =
            assertInstanceOf(
                TraversalResult.Qualified::class.java,
                runSuspend { traversalOperations(relations, TraversalNanoClock { 0L }).run(limited) },
            )
        val resumable =
            assertInstanceOf(
                TraversalQualification.Resumable::class.java,
                first.qualification,
            )
        assertEquals(
            setOf(
                TraversalLimitation.RECORD_LIMIT_REACHED,
                TraversalLimitation.ONE_HOP_INCOMPLETE,
            ),
            resumable.limitations,
        )

        val wider = fixture.plan(a)
        val resumed =
            TraversalPlan.resume(
                    a,
                    RelationMeaning.Callees,
                    wider.budget,
                    resumable.continuation,
                )
                .refined()
        val terminal =
            assertInstanceOf(
                TraversalResult.Qualified::class.java,
                runSuspend { traversalOperations(relations, TraversalNanoClock { 0L }).run(resumed) },
            )

        assertInstanceOf(
            TraversalQualification.TerminalIncomplete::class.java,
            terminal.qualification,
        )
        assertEquals(
            setOf(RelationLimitation.UNRESOLVED_TARGET),
            terminal.qualification.relationLimitations,
        )
    }

    private fun <T> runSuspend(block: suspend () -> T): T {
        var outcome: Result<T>? = null
        block.startCoroutine(
            object : Continuation<T> {
                override val context = EmptyCoroutineContext

                override fun resumeWith(result: Result<T>) {
                    outcome = result
                }
            }
        )
        return checkNotNull(outcome).getOrThrow()
    }
}
