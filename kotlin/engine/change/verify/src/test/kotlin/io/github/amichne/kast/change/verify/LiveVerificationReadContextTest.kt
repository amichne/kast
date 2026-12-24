package io.github.amichne.kast.change.verify

import io.github.amichne.kast.change.contract.LiveAddDeclarationPlanCodec
import io.github.amichne.kast.diagnostic.contract.DiagnosticCheckResult
import io.github.amichne.kast.diagnostic.contract.DiagnosticOperations
import io.github.amichne.kast.diagnostic.contract.DiagnosticReadRejection
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationOperations
import io.github.amichne.kast.relation.contract.RelationReadPosition
import io.github.amichne.kast.relation.contract.RelationReadRejection
import io.github.amichne.kast.relation.contract.RelationReadResult
import io.github.amichne.kast.symbol.contract.SymbolSelector
import io.github.amichne.kast.traversal.contract.TraversalOperations
import io.github.amichne.kast.traversal.contract.TraversalRejection
import io.github.amichne.kast.traversal.contract.TraversalResult
import io.github.amichne.kast.workspace.contract.LiveSemanticReadAuthority
import io.github.amichne.kast.workspace.contract.MovingLiveReadAuthorityFixture
import java.util.UUID
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

class LiveVerificationReadContextTest {
    private val plan =
        LiveAddDeclarationPlanCodec.decode(
                checkNotNull(javaClass.getResource("/live-add-declaration-plan-v2.json")).readText()
            )
            .refined()
    private val root = plan.basis.observation.reference.workspaceRoot
    private val host = UUID(0, 1)
    private val events = mutableListOf<String>()

    @Test
    fun `a distinct read with the same detached reference cannot trigger any operation`() {
        val current = MovingLiveReadAuthorityFixture(root, host).admit()
        val foreign = MovingLiveReadAuthorityFixture(root, host).admit()
        assertEquals(current.reference, foreign.reference)
        assertNotSame(current, foreign)
        assertRejected(current, foreign)
    }

    @Test
    fun `moving the original epoch refuses the old selector before reading any evidence`() {
        val fixture = MovingLiveReadAuthorityFixture(root, host)
        val earlier = fixture.admit()
        assertRejected(fixture.advance(), earlier)
    }

    @Test
    fun `the current selector keeps exact scope and budgets and exposes all rejected evidence`() {
        val current = MovingLiveReadAuthorityFixture(root, host).admit()
        val result = runSuspend { replay(current).observe(plan, anchor(current), introduced(current)) }.refined()
        assertEquals(listOf("relations", "traversals", "diagnostics", "captures"), events)
        assertEquals(RelationReadResult.Rejected(RelationReadRejection.WORKSPACE_NOT_READY), result.relations.single())
        assertEquals(RelationReadResult.Rejected(RelationReadRejection.WORKSPACE_NOT_READY), result.captures.single())
        assertEquals(
            TraversalResult.Rejected(TraversalRejection.RequiredEvidenceUnavailable),
            result.traversals.single(),
        )
        assertEquals(
            DiagnosticCheckResult.Rejected(DiagnosticReadRejection.SCOPE_REJECTED),
            result.diagnostics.single(),
        )
    }

    @Test
    fun `an introduced selector of another read cannot trigger any operation`() {
        val current = MovingLiveReadAuthorityFixture(root, host).admit()
        val foreign = MovingLiveReadAuthorityFixture(root, host).admit()
        assertEquals(
            Refinement.Rejected(LiveVerificationFailure.CURRENT_STATE_UNAVAILABLE),
            runSuspend { replay(current).observe(plan, anchor(current), introduced(foreign)) },
        )
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `moving a bound read before replay rejects even the original selector`() {
        val fixture = MovingLiveReadAuthorityFixture(root, host)
        val admitted = fixture.admit()
        val retained = replay(admitted)
        val _ = fixture.advance()
        assertEquals(
            Refinement.Rejected(LiveVerificationFailure.CURRENT_STATE_UNAVAILABLE),
            runSuspend { retained.observe(plan, anchor(admitted), introduced(admitted)) },
        )
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `retiring a bound read cannot grant a replay to the original selector`() {
        val fixture = MovingLiveReadAuthorityFixture(root, host)
        val admitted = fixture.admit()
        val retained = replay(admitted)
        fixture.retire()
        assertEquals(
            Refinement.Rejected(LiveVerificationFailure.CURRENT_STATE_UNAVAILABLE),
            runSuspend { retained.observe(plan, anchor(admitted), introduced(admitted)) },
        )
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `retirement inside each operation blocks all later effects and the final evidence`() {
        val expected = listOf("relations", "traversals", "diagnostics", "captures")
        for (stage in expected.indices) {
            events.clear()
            val fixture = MovingLiveReadAuthorityFixture(root, host)
            val current = fixture.admit()
            val bound =
                replay(current) {
                    if (events.last() == expected[stage]) fixture.retire()
                }
            assertEquals(
                Refinement.Rejected(LiveVerificationFailure.CURRENT_STATE_UNAVAILABLE),
                runSuspend { bound.observe(plan, anchor(current), introduced(current)) },
            )
            assertEquals(expected.take(stage + 1), events)
        }
    }

    private fun assertRejected(current: LiveSemanticReadAuthority, foreign: LiveSemanticReadAuthority) {
        val result = runSuspend { replay(current).observe(plan, anchor(foreign), introduced(foreign)) }
        assertEquals(Refinement.Rejected(LiveVerificationFailure.CURRENT_STATE_UNAVAILABLE), result)
        assertEquals(emptyList<String>(), events)
    }

    private fun anchor(lease: LiveSemanticReadAuthority) =
        SymbolSelector.issue(
            lease = lease,
            scope = plan.target.scope,
            evidence = plan.target.evidence,
            constraints = plan.target.constraints,
        )

    /** The replay reads each selector that it receives. Only the comparison decides what the selector must name. */
    private fun introduced(lease: LiveSemanticReadAuthority) =
        IntroducedDeclarations(
            SymbolSelector.issue(
                lease = lease,
                scope = BindingComparisonScope.WORKSPACE_SOURCES.search,
                evidence = plan.target.evidence,
            ),
            AddedImplicitReceiver.NONE,
            AddedAliasUses.LISTED,
        )

    private fun replay(current: LiveSemanticReadAuthority, during: () -> Unit = {}): LiveAddDeclarationReplay {
        val scope = plan.verificationScope
        val ports =
            LiveAddDeclarationVerificationPorts(
                RelationOperations { request ->
                    // The capture read is the one read over the scope of the comparison.
                    val capture = request.boundary == BindingComparisonScope.WORKSPACE_SOURCES.boundary
                    events += if (capture) "captures" else "relations"
                    during()
                    assertSame(current, request.subject.lease)
                    assertEquals(scope.relations.single().budget, request.budget)
                    if (capture) {
                        assertEquals(RelationMeaning.References, request.meaning)
                        assertEquals(RelationReadPosition.Start, request.position)
                    } else {
                        assertEquals(scope.relations.single().boundary, request.boundary)
                    }
                    RelationReadResult.Rejected(RelationReadRejection.WORKSPACE_NOT_READY)
                },
                TraversalOperations { request ->
                    events += "traversals"
                    during()
                    assertSame(current, request.start.lease)
                    assertEquals(scope.traversals.single().budget, request.budget)
                    assertEquals(scope.traversals.single().expansion, request.expansion)
                    TraversalResult.Rejected(TraversalRejection.RequiredEvidenceUnavailable)
                },
                DiagnosticOperations { request ->
                    events += "diagnostics"
                    during()
                    assertSame(current, request.scope.lease)
                    assertEquals(
                        scope.diagnostics.single().files.map { it.value },
                        request.scope.files.map { it.value },
                    )
                    DiagnosticCheckResult.Rejected(DiagnosticReadRejection.SCOPE_REJECTED)
                },
            )
        return LiveAddDeclarationVerificationReplay.bind(current, ports)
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

    private fun <T, F> Refinement<T, F>.refined(): T = assertInstanceOf<Refinement.Refined<T>>(this).value
}
