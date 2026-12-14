package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.module.JavaModuleType
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ImpactCallbackInputFailureDocument
import io.github.amichne.kast.protocol.contract.ImpactFlowUnsupportedDocument
import io.github.amichne.kast.protocol.contract.ImpactProducerExecutionFailureDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectPacksDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackInvocationScanDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryImpactProducerDocument
import io.github.amichne.kast.protocol.contract.QueryImpactSourceFailureCode
import io.github.amichne.kast.protocol.contract.QueryImpactSourceFailureDocument
import io.github.amichne.kast.protocol.contract.QueryOccurrenceProducerDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffects
import io.github.amichne.kast.runtime.hosted.packs.admitCallbackEffectPacks
import io.github.amichne.kast.runtime.hosted.packs.bind
import kotlinx.coroutines.runBlocking

/**
 * A callback effect pack supplies effect proof to CALLERS only; the value-flow adapter has no input for pack rules. A
 * rule that closes CALLERS for a lambda does not make a value produced inside that lambda admissible to IMPACT: the
 * run that selects the pack rejects the producer exactly as the run without packs does.
 */
internal class NativeImpactCallbackEffectPackTest : NativeCallbackEffectPackFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testABoundPackClosesCallersButLeavesTheImpactRejectionOfItsLambdaValueUnchanged(): Unit = runBlocking {
        val fixture = prepare(IMPACT_PACK_FILES, "mocking.json")
        val seed = rulePlacedSeed(fixture)
        val capture = NativePacketQueryCapture(fixture.valueServices())
        val unpacked =
            capture.request(
                producer = seed,
                targets = emptyList(),
                declarations = emptyList(),
                domain = packetQueryDomain(),
            )
        val (packed, effects) = admitPacks(fixture, unpacked)
        assertEquals(listOf("mocking.every"), effects.bound.map { it.identity.rule.value })
        val packedCapture = NativePacketQueryCapture(fixture.valueServices(effects))

        val without = answer(capture, unpacked)
        val selected = answer(packedCapture, packed)

        // IMPACT refuses the producer: the compiler cannot prove when the non-inline `every` runs its lambda.
        val source = without as ImpactAnswer.SourceRejected
        val rejection = source.cause as QueryImpactSourceFailureDocument.ProducerExecution
        assertEquals(QueryImpactSourceFailureCode.NESTED_EXECUTION, rejection.cause)
        val failure = rejection.failure as ImpactProducerExecutionFailureDocument.Unsupported
        assertEquals(ImpactFlowUnsupportedDocument.NESTED_EXECUTION, failure.cause)
        val graph = (failure.callbackFailures.values.single() as ImpactCallbackInputFailureDocument.Graph).cause
        val unresolved = graph as QueryCallbackGraphCauseDocument.Unresolved
        assertEquals(QueryCallbackInvocationScanDocument.INCOMPLETE, unresolved.scan)
        println("IMPACT-PACK obligations=${unresolved.obligations.values}")
        // The bound rule that closed CALLERS for this lambda leaves the IMPACT rejection unchanged.
        assertEquals(without, selected)
    }

    /**
     * The seed for `proof.target()` inside `Mocking.every { ... }`. The same selection closes CALLERS with the rule, so
     * the rule is proven to bind and apply on this read before IMPACT runs.
     */
    private suspend fun rulePlacedSeed(fixture: NativeScopedTraceFixture): QueryImpactProducerDocument {
        val callers = complete(fixture, output = QueryOutputDocument.Occurrences)
        assertEquals(listOf("acme-mocking" to listOf("mocking.every")), appliedRules(callers))
        val row = callers.items.values.single() as QueryResultItemDocument.Occurrence
        val producer = row.producer
        assertTrue(
            "The callers row must issue an IMPACT seed, received $producer",
            producer is QueryOccurrenceProducerDocument.Seed,
        )
        return (producer as QueryOccurrenceProducerDocument.Seed).seed
    }

    /** Production pack admission and K2 binding, applied to the IMPACT request with every pack selected. */
    private suspend fun admitPacks(
        fixture: NativeScopedTraceFixture,
        unpacked: QueryRunRequest.Run,
    ): Pair<QueryRunRequest, DeclaredCallbackEffects> {
        val request = unpacked.copy(packs = QueryCallbackEffectPacksDocument.All)
        val selected =
            when (val admitted = request.admitCallbackEffectPacks(fixture.workspacePath())) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> error("IMPACT pack admission rejected: ${admitted.failure}")
            }
        return when (val bound = selected.bind(project, fixture.lease.workspaceRoot)) {
            is Refinement.Refined -> bound.value.request to bound.value.effects
            is Refinement.Rejected -> error("IMPACT pack binding rejected: ${bound.failure}")
        }
    }

    /** A typed rejection of the IMPACT source, or the run's result rows, read from retained evidence if unproven. */
    private suspend fun answer(capture: NativePacketQueryCapture, request: QueryRunRequest): ImpactAnswer =
        when (val outcome = capture.execute(request)) {
            is OperationOutcome.Complete -> ImpactAnswer.Answered(ImpactShape.COMPLETE, null, outcome.evidence.payload)
            is OperationOutcome.Rejected ->
                when (val reason = outcome.reason) {
                    is QueryRunRejection.ImpactSourceRejected -> ImpactAnswer.SourceRejected(reason.cause)
                    is QueryRunRejection.CompletionUnproven -> {
                        val evidence = reason.evidence
                        check(evidence is QueryCompletionEvidenceDocument.Retained) { "Unproven IMPACT lost evidence" }
                        val read = capture.execute(evidence.readRequest())
                        check(read is OperationOutcome.Qualified) { "Retained IMPACT evidence read failed: $read" }
                        ImpactAnswer.Answered(ImpactShape.UNPROVEN, reason, read.evidence.payload)
                    }
                    else -> error("IMPACT setup rejected: $reason")
                }
            is OperationOutcome.Qualified -> error("Strict IMPACT returned qualified success: $outcome")
        }

    private fun appliedRules(result: QueryRunResult): List<Pair<String, List<String>>> =
        result.question.completion.packs.values.map { pack -> pack.id.value to pack.rules.values.map { it.id.value } }
}

private enum class ImpactShape {
    COMPLETE,
    UNPROVEN,
}

private sealed interface ImpactAnswer {
    data class SourceRejected(val cause: QueryImpactSourceFailureDocument) : ImpactAnswer

    data class Answered(
        val shape: ImpactShape,
        val rejection: QueryRunRejection.CompletionUnproven?,
        val result: QueryRunResult,
    ) : ImpactAnswer
}

/** `every` forwards its lambda to a library callable; the rule says it runs the lambda once before returning. */
private val IMPACT_PACK_FILES =
    listOf(
        "Targets.kt" to
            """
package proof

fun target(): Int = 1
""",
        "Mocking.kt" to
            """
package mocking

class Stubbing<T>(val value: T)

object Mocking {
    fun <T> every(block: () -> T): Stubbing<T> = Stubbing(java.util.Optional.empty<T>().orElseGet(block))
}
""",
        "Caller.kt" to
            """
package consumer

import mocking.Mocking

fun stubTarget() {
    Mocking.every { proof.target() }
}
""",
    )
