package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.module.JavaModuleType
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.ImpactAccountingDocument
import io.github.amichne.kast.protocol.contract.ImpactAccountingStatusDocument
import io.github.amichne.kast.protocol.contract.ImpactCapturedAssignmentDocument
import io.github.amichne.kast.protocol.contract.ImpactExecutionOwnerDocument
import io.github.amichne.kast.protocol.contract.ImpactFlowUnsupportedDocument
import io.github.amichne.kast.protocol.contract.ImpactInvocationReferenceDocument
import io.github.amichne.kast.protocol.contract.ImpactLocalLifetimeEndDocument
import io.github.amichne.kast.protocol.contract.ImpactLocalVersionDocument
import io.github.amichne.kast.protocol.contract.ImpactPathStepDocument
import io.github.amichne.kast.protocol.contract.ImpactPathTerminalDocument
import io.github.amichne.kast.protocol.contract.ImpactRequiredObligationDocument
import io.github.amichne.kast.protocol.contract.ImpactTransferKindDocument
import io.github.amichne.kast.protocol.contract.ImpactValueRoleDocument
import io.github.amichne.kast.protocol.contract.ImpactValueSiteReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.relation.contract.ValueTransferKind
import kotlinx.coroutines.runBlocking

class NativeCapturedMutationQueryTest : NativeContainerQueryFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testRetainedImpactPathsKeepTheProducerOnItsOwnSideOfRun() = runBlocking {
        val file = queryFixture(mapOf("Direct.kt" to DIRECT)).getValue("Direct.kt")
        val source = file.source
        val host = source.reference(source.declaration("", "direct"))
        val consumer = source.reference(source.declaration("", "consume"))
        val targets =
            listOf("A", "B").map { marker ->
                val argument = source.markedRange(marker)
                ImpactValueSiteReferenceDocument(
                    enclosing = host,
                    range = argument,
                    role =
                        ImpactValueRoleDocument.Argument(
                            ImpactInvocationReferenceDocument(
                                source.invocationWithArgument("direct", "consume", argument),
                                consumer,
                                ImpactExecutionOwnerDocument.Declaration,
                            ),
                            packetQueryOffset(0),
                        ),
                )
            }
        assertProducer(file = file, targets = targets, producer = "original", expected = targets.first())
        assertProducer(file = file, targets = targets, producer = "replacement", expected = targets.last())
    }

    fun testConditionalWriteKeepsBothUnresolvedPaths() = runBlocking {
        val file = queryFixture(mapOf("Conditional.kt" to CONDITIONAL)).getValue("Conditional.kt")
        val source = file.source
        val consumer = source.markedRange("unproven")
        val causes =
            mapOf(
                "original" to ImpactFlowUnsupportedDocument.MUTABLE_CONTROL_FLOW,
                "replacement" to ImpactFlowUnsupportedDocument.NESTED_EXECUTION,
            )
        for ((producer, cause) in causes) {
            val selected = source.producer("", "conditional", producer)
            val result =
                NativePacketQueryCapture(file.services)
                    .capture(
                        producer = selected,
                        targets = emptyList(),
                        outgoing = false,
                        declarations = emptyList(),
                    )
            val outcome = result.outcome
            assertTrue(outcome is OperationOutcome.Rejected && outcome.reason is QueryRunRejection.CompletionUnproven)
            val path = result.paths.single()
            val terminal = path.terminal as ImpactPathTerminalDocument.UnresolvedFlow
            assertEquals(cause, terminal.cause)
            val edges = path.steps.values.filterIsInstance<ImpactPathStepDocument.Compiler>().map { it.transfer }
            assertEquals(selected.anchor, edges.firstOrNull()?.source?.range ?: terminal.site.range)
            assertTrue(edges.none { it.target.range == consumer || it.evidence is ImpactCapturedAssignmentDocument })
            assertEquals(ImpactLocalVersionDocument.Unversioned, terminal.site.localVersion)
        }
    }

    private suspend fun assertProducer(
        file: NativePacketQueryCase,
        targets: List<ImpactValueSiteReferenceDocument>,
        producer: String,
        expected: ImpactValueSiteReferenceDocument,
    ) {
        val source = file.source
        val selection = source.producer("", "direct", producer)
        val declarations = listOf(source.requestedDeclaration("", "direct"), source.requestedDeclaration("", "consume"))
        suspend fun capture(
            checkpoint: NativePacketQueryCheckpoint? = null,
            requested: List<ImpactValueSiteReferenceDocument> = listOf(expected),
        ) =
            NativePacketQueryCapture(file.services, checkpoint)
                .capture(producer = selection, targets = requested, outgoing = false, declarations = declarations)
        val before = file.services.nativeFlowReads
        val result = capture()
        val uninterruptedReads = file.services.nativeFlowReads - before
        val accounting = result.retained.impactAccounting as ImpactAccountingDocument.Investigated
        assertEquals(ImpactAccountingStatusDocument.Conserved, accounting.status)
        assertEquals(listOf(expected), accounting.requestedSites.values)
        assertTrue(file.services.executionSummary(), result.outcome is OperationOutcome.Complete)
        assertRoute(source = source, producer = producer, expected = expected, result = result)
        if (producer == "replacement") {
            val checkpoint = NativePacketQueryCheckpoint { step ->
                step.transfers.any { it.kind == ValueTransferKind.LOCAL_BINDING }
            }
            val resumed = capture(checkpoint)
            checkpoint.assertResumed()
            assertTrue(resumed.outcome is OperationOutcome.Complete)
            assertEquals(uninterruptedReads, file.services.nativeFlowReads - before - uninterruptedReads)
            assertEquals(result.paths.map { it.steps }, resumed.paths.map { it.steps })
            assertEquals(accounting, resumed.retained.impactAccounting)
        }

        // An explicit request for the other site retains a relationship obligation even after exhausting the flow.
        val both = capture(requested = targets)
        val outcome = both.outcome
        assertTrue(outcome is OperationOutcome.Rejected && outcome.reason is QueryRunRejection.CompletionUnproven)
        assertEquals(result.paths.map { it.steps }, both.paths.map { it.steps })
        assertTrue(both.paths.single().terminal is ImpactPathTerminalDocument.SupportedDomainEnd)
        val investigation = both.retained.impactAccounting as ImpactAccountingDocument.Investigated
        assertEquals(targets, investigation.requestedSites.values)
        val unresolved = investigation.status as ImpactAccountingStatusDocument.Unresolved
        assertEquals(listOf(ImpactRequiredObligationDocument.REQUESTED_SITE_RELATIONSHIP), unresolved.required.values)
    }

    private fun assertRoute(
        source: NativePacketQuerySource,
        producer: String,
        expected: ImpactValueSiteReferenceDocument,
        result: NativePacketQueryResult,
    ) {
        assertTrue(result.paths.single().terminal is ImpactPathTerminalDocument.SupportedDomainEnd)
        assertTrue(result.retained.failures.values.isEmpty() && result.retained.omissions.values.isEmpty())
        val edges =
            result.paths
                .flatMap { path -> path.steps.values.filterIsInstance<ImpactPathStepDocument.Compiler>() }
                .map { it.transfer }
        assertTrue(edges.all { it.admitsEvidence() })
        assertEquals(source.invocation("", "direct", producer), edges.first().source.range)
        assertTrue(edges.zipWithNext().all { (first, second) -> first.target == second.source })
        assertEquals(
            listOf(expected),
            edges.filter { it.kind == ImpactTransferKindDocument.ARGUMENT }.map { it.target },
        )
        val write = edges.single { it.kind == ImpactTransferKindDocument.LOCAL_BINDING }
        val version = write.target.localVersion as ImpactLocalVersionDocument.Defined
        assertEquals(source.expressionRange("", "direct", "var value = original()"), version.declaration)
        if (producer == "original") {
            val next = version.end as ImpactLocalLifetimeEndDocument.CapturedWrite
            assertEquals(source.markedRange("write"), next.write.assignment)
        } else {
            val proof = write.evidence as ImpactCapturedAssignmentDocument
            assertEquals(proof, version.origin)
            assertEquals(source.markedRange("write"), write.target.range)
            assertEquals(source.invocation("", "direct", "replacement"), proof.producer.range)
            assertEquals(write.source.executionOwner, proof.producer.executionOwner)
            val read = edges.single { it.kind == ImpactTransferKindDocument.LOCAL_READ }
            assertEquals(write.target, read.source)
            assertEquals(version, read.target.localVersion)
        }
    }
}

private val DIRECT =
    """
    data class Payload(val id: String)
    fun original() = Payload("original")
    fun replacement() = Payload("replacement")
    fun consume(value: Payload) = Unit
    fun direct() {
        var value = original()
        consume(/*<A>*/value/*</A>*/)
        run { /*<write>*/value = replacement()/*</write>*/ }
        consume(/*<B>*/value/*</B>*/)
    }
    """
        .trimIndent()

private val CONDITIONAL =
    """
    data class Payload(val id: String)
    fun original() = Payload("original")
    fun replacement() = Payload("replacement")
    fun consume(value: Payload) = Unit
    fun conditional(enabled: Boolean) {
        var value = original()
        run {
            if (enabled) value = replacement()
        }
        consume(/*<unproven>*/value/*</unproven>*/)
    }
    """
        .trimIndent()
