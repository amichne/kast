package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.CompilerSignatureDocument
import io.github.amichne.kast.protocol.contract.QueryCallableObservationDocument
import io.github.amichne.kast.protocol.contract.QueryCallableReferenceReasonDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionUnprovenReason
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.protocol.contract.QueryStaticModelDocument
import io.github.amichne.kast.protocol.contract.RelationCallerAttributionDocument
import io.github.amichne.kast.protocol.contract.RelationLimitationDocument
import io.github.amichne.kast.protocol.contract.originalEvidenceSummaryDocument
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.budget
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.policy
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.request
import kotlin.reflect.KClass

/**
 * A callers read of a callable reference either credits the function that encloses it, as a caller row, or lists the
 * reference in the evidence summary with the reason no row credits it. Never both, and never neither.
 */
// JUnit must discover the concrete cases only, never this fixture as an empty test class.
@Suppress("AbstractClassCanBeConcreteClass")
internal abstract class NativeCallableReferenceFixtureTest : NativeDeclaredEffectSetFixtureTest() {
    /** A complete answer whose one row is `consumer.caller`, at the name that the reference `::` names. */
    protected suspend fun assertCredited(
        source: String,
        targets: Pair<String, String>,
        query: QueryRunRequest = request(),
    ) {
        val fixture = prepare(caller(source), targets)
        val outcome =
            fixture.protocol().execute(request = query, lease = fixture.lease, budget = budget, policy = policy)
        assertTrue("Expected a complete answer, received $outcome", outcome is OperationOutcome.Complete)
        val result = (outcome as OperationOutcome.Complete).evidence.payload
        assertEquals(QueryStaticModelDocument.COMPILER_RESOLVED_STATIC_V1, result.question.proofModel.id)
        assertTrue(result.question.proofModel.declaredEffectSets.values.isEmpty())
        val row = result.items.values.single() as QueryResultItemDocument.ExactSymbol
        assertEquals("consumer.caller", (row.signature as CompilerSignatureDocument.Function).qualifiedIdentity.value)
        val connection = row.connections.values.single()
        assertEquals(RelationCallerAttributionDocument.Lexical, connection.attribution)
        val start = callerText(source).indexOf("::") + 2
        assertEquals("The row names the referenced callable", start, connection.occurrence.range.startInclusive.value)
        assertTrue("A credited reference is a caller row, not a callable observation", references(result).isEmpty())
        val summary = checkNotNull(result.originalEvidenceSummaryDocument)
        assertTrue("A credited reference is not listed", summary.callableReferences.listed.values.isEmpty())
    }

    /**
     * The reference keeps its callable observation, which names why it is not a call, and no caller row names it. The
     * evidence summary lists it once, at the observation, with that reason.
     */
    protected suspend fun assertUncredited(
        fixture: NativeScopedTraceFixture,
        unproven: Boolean,
        reason: KClass<out QueryCallableReferenceReasonDocument>,
        query: QueryRunRequest = request(),
    ) {
        val protocol = fixture.protocol()
        val result =
            if (unproven) {
                val rejection = assertCallbackGraphUnproven(fixture, query, protocol)
                assertEquals(QueryCompletionUnprovenReason.CALLBACK_GRAPH_UNPROVEN, rejection.reason)
                val retained = rejection.evidence as QueryCompletionEvidenceDocument.Retained
                val read =
                    protocol.execute(
                        request = retained.readRequest(),
                        lease = fixture.lease,
                        budget = budget,
                        policy = policy,
                    )
                (read as OperationOutcome.Qualified).evidence.payload
            } else {
                val outcome = protocol.execute(request = query, lease = fixture.lease, budget = budget, policy = policy)
                assertTrue("Expected a complete answer, received $outcome", outcome is OperationOutcome.Complete)
                (outcome as OperationOutcome.Complete).evidence.payload
            }
        assertTrue("No caller row names an uncredited reference: ${result.items}", result.items.values.isEmpty())
        val observed = references(result).single().occurrence
        val listed = checkNotNull(result.originalEvidenceSummaryDocument).callableReferences.listed.values.single()
        assertEquals(observed.file, listed.file)
        assertEquals(observed.range.startInclusive, listed.start)
        assertTrue("Expected $reason, listed ${listed.reason}", reason.isInstance(listed.reason))
    }

    /**
     * A reference outside any callable body, such as a top-level property initializer, has no body to own its callable
     * observation. The answer is incomplete, never complete: no row credits the reference, nothing lists it, and one
     * unsupported-item omission samples it at the `::` of [source].
     */
    protected suspend fun assertOmitted(
        source: String,
        targets: Pair<String, String>,
        query: QueryRunRequest = request(),
    ) {
        val fixture = prepare(caller(source), targets)
        val protocol = fixture.protocol()
        val outcome = protocol.execute(request = query, lease = fixture.lease, budget = budget, policy = policy)
        assertTrue("Expected a typed rejection, received $outcome", outcome is OperationOutcome.Rejected)
        val rejection = (outcome as OperationOutcome.Rejected).reason as QueryRunRejection.CompletionUnproven
        assertEquals(QueryCompletionUnprovenReason.INCOMPLETE_EXECUTION, rejection.reason)
        val retained = rejection.evidence as QueryCompletionEvidenceDocument.Retained
        val read =
            protocol.execute(request = retained.readRequest(), lease = fixture.lease, budget = budget, policy = policy)
        val result = (read as OperationOutcome.Qualified).evidence.payload
        assertTrue("No caller row names an omitted reference: ${result.items}", result.items.values.isEmpty())
        assertTrue("An omitted reference has no callable observation", references(result).isEmpty())
        val summary = checkNotNull(result.originalEvidenceSummaryDocument)
        assertTrue("An omitted reference is not listed", summary.callableReferences.listed.values.isEmpty())
        val omission = result.omissions.values.single().evidence
        assertEquals(RelationLimitationDocument.UNSUPPORTED_ITEM, omission.reason)
        val start = callerText(source).indexOf("::")
        assertTrue(
            "The omission samples the reference: ${omission.samples}",
            omission.samples.locations.values.any { location ->
                location.file.value.endsWith("Caller.kt") &&
                    location.range.startInclusive.value <= start + 2 &&
                    start < location.range.endExclusive.value
            },
        )
    }

    protected fun references(result: QueryRunResult): List<QueryCallableObservationDocument> =
        result.relationObservations.values.flatMap { it.callableObservations.values }

    protected fun prepare(caller: Pair<String, String>, targets: Pair<String, String>): NativeScopedTraceFixture =
        prepare(listOf(targets, caller), "stdlib-run-catching.json")

    protected fun caller(source: String) = "Caller.kt" to callerText(source)

    protected fun callerText(source: String) = "package consumer\nimport proof.*\n$source\n"
}
