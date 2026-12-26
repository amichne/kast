package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.relation.contract.RelationByteLimit
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.relation.contract.RelationSearchBoundary
import io.github.amichne.kast.relation.contract.ValueCapturedAssignment
import io.github.amichne.kast.relation.contract.ValueExecutionContext
import io.github.amichne.kast.relation.contract.ValueFlowObligationEvidence
import io.github.amichne.kast.relation.contract.ValueFlowRead
import io.github.amichne.kast.relation.contract.ValueFlowRejection
import io.github.amichne.kast.relation.contract.ValueFlowRequest
import io.github.amichne.kast.relation.contract.ValueFlowSuspensionCause
import io.github.amichne.kast.relation.contract.ValueFlowTerminal
import io.github.amichne.kast.relation.contract.ValueFlowUnsupportedCause
import io.github.amichne.kast.relation.contract.ValueLocalVersion
import io.github.amichne.kast.relation.contract.ValueModelSiteRead
import io.github.amichne.kast.relation.contract.ValueProducerSeedRead
import io.github.amichne.kast.relation.contract.ValueProducerSeedRejection
import io.github.amichne.kast.relation.contract.ValueProducerSeedRequest
import io.github.amichne.kast.relation.contract.ValueSite
import io.github.amichne.kast.relation.contract.ValueSiteRoleClaim
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking

class NativeCapturedMutationLifecycleTest : NativeLocalValueVersionFixtureTest() {
    override val fixtureSdkName = "captured-mutation-lifecycle-jdk"

    fun testStoredReplacementStillRequiresInvocationEvidence() {
        val fixture = packetFixture(listOf(CONTROLS))
        val enclosing = owner("capturedLocalPayload")
        val origin = seeded(fixture, enclosing, "originalLocalPayload")
        val initial = binding(fixture, origin, initialBinding(fixture, enclosing).anchor)
        val reads = step(fixture, initial)
        assertEquals(ValueFlowTerminal.Unresolved, reads.terminal)
        assertEquals(ValueFlowUnsupportedCause.MUTABLE_CONTROL_FLOW, reads.obligations.single().cause)
        assertEquals(initial, reads.obligations.single().site)
        assertTrue(reads.transfers.isEmpty() && reads.reviewedTransfers.isEmpty())
        val callee = "replacementLocalPayload"
        val result = runBlocking {
            IntellijValueFlowCompilerAdapter()
                .seed(
                    project = project,
                    current = fixture.lease,
                    request = fixture.selection(enclosing, callee, owner(callee)),
                    model = fixture.model,
                )
        }
        check(result is ValueProducerSeedRead.Rejected) { "Stored callback acquired execution evidence: $result" }
        assertEquals(ValueProducerSeedRejection.NESTED_EXECUTION, result.cause)
    }

    fun testNamedReceiverReadPrecedesTheLexicallyEarlierWrite() {
        val fixture = sourceFixture()
        val enclosing = mutationProducer("namedReceiver")
        val initial = fixture.markedExpression(enclosing, "initial")
        val before = binding(fixture, seeded(fixture, enclosing, "original"), initial.anchor)
        val after = capturedBinding(fixture, enclosing = enclosing)
        val receiver = fixture.markedExpression(enclosing, "receiver")
        assertTrue(after.range.endExclusive < receiver.anchor.startInclusive)
        val _ = assertReads(step(fixture, before), listOf(receiver))
        val _ = assertReads(step(fixture, after), listOf(fixture.markedExpression(enclosing, "after")))
        assertEquals(before.range, (after.localVersion as ValueLocalVersion.Defined).declaration)
    }

    fun testSameProducerInSeparateInvocationsKeepsTwoDefinitions() {
        val fixture = sourceFixture()
        val owner = mutationProducer("twoCalls")
        val expected = fixture.callableDeclaration(mutationProducer("replacement"))
        val selections = listOf(Triple("first", "left", "A"), Triple("second", "right", "B"))
        val versions = selections.map { (occurrence, call, use) ->
            val position = fixture.markedExpression(owner, call)
            val request =
                ValueProducerSeedRequest.create(
                        enclosing = position.enclosing,
                        anchor = position.anchor,
                        expectedCallable = expected,
                        budget = fixture.budget,
                        boundary = RelationSearchBoundary.RETAINED_SUBJECT,
                    )
                    .nativeRefined()
            val seed = runBlocking {
                IntellijValueFlowCompilerAdapter()
                    .seed(project = project, current = fixture.lease, request = request, model = fixture.model)
            }
            check(seed is ValueProducerSeedRead.Seeded) { "Producer selection failed: $seed" }
            val context = seed.seed.site.executionOwner.context as ValueExecutionContext.DeclaredCallback
            assertEquals(fixture.markedExpression(owner, occurrence).anchor, context.binding.contract.occurrence.range)
            val write = step(fixture, seed.seed.site)
            assertEquals(ValueFlowTerminal.SupportedDomainExhausted, write.terminal)
            val binding = write.transfers.single().target
            val _ = assertReads(step(fixture, binding), listOf(fixture.markedExpression(owner, use)))
            binding.localVersion
        }
        assertFalse(versions.first() == versions.last())
    }

    fun testPagedReadsAndRestorationKeepTheCapturedDefinition() {
        val fixture = sourceFixture()
        val binding = capturedBinding(fixture)
        val reads = step(fixture, binding)
        val expected = listOf("A", "B").map { fixture.markedExpression(pagedOwner(), it) }
        val _ = assertReads(reads, expected)
        val restored = restore(fixture, "write", ValueSiteRoleClaim.LocalBinding)
        assertEquals(binding.identity, restored.identity)
        assertEquals(reads.transfers, step(fixture, restored).transfers)
        for ((marker, read) in listOf("A", "B").zip(reads.transfers.sortedBy { it.target.range.startInclusive })) {
            assertEquals(read.target.identity, restore(fixture, marker, ValueSiteRoleClaim.LocalRead).identity)
        }
        val first = firstPage(fixture, binding)
        assertEquals(binding.identity, first.remainder.source.identity)
        assertEquals(first.step.transfers.single().target.identity, first.remainder.emitted.single())
        val resources = fixture.budget.resources as ResourceBudget.Bounded
        val small =
            fixture.budget.copy(resources = resources.copy(workUnitLimit = WorkUnitLimit.parse(5).nativeRefined()))
        val limited = readPage(fixture = fixture, source = restored, budget = small, remainder = first.remainder)
        check(limited is ValueFlowRead.Observed)
        assertEquals(ValueFlowTerminal.Unresolved, limited.step.terminal)
        assertEquals(ValueFlowUnsupportedCause.WORK_LIMIT_REACHED, limited.step.obligations.single().cause)
        assertEquals(ValueFlowObligationEvidence.None, limited.step.obligations.single().evidence)
        assertTrue(limited.step.transfers.isEmpty())
        val next = readPage(fixture = fixture, source = restored, budget = fixture.budget, remainder = first.remainder)
        check(next is ValueFlowRead.Observed) { "Resume failed: $next" }
        assertEquals(ValueFlowTerminal.SupportedDomainExhausted, next.step.terminal)
        assertTrue(first.step.obligations.isEmpty() && next.step.obligations.isEmpty())
        val combined = first.step.transfers + next.step.transfers
        assertEquals(reads.transfers.size, combined.size)
        assertEquals(reads.transfers.toSet(), combined.toSet())
    }

    fun testSameLengthProducerEditInvalidatesTheSuspendedDefinition() {
        val fixture = sourceFixture()
        val binding = capturedBinding(fixture)
        val first = firstPage(fixture, binding)
        val selection = fixture.selection(pagedOwner(), "replacement", mutationProducer("replacement"))
        ApplicationManager.getApplication().invokeAndWait {
            val file = checkNotNull(LocalFileSystem.getInstance().findFileByPath(selection.enclosing.file.stableValue))
            val document = checkNotNull(FileDocumentManager.getInstance().getDocument(file))
            WriteCommandAction.runWriteCommandAction(project) {
                document.replaceString(selection.anchor.startInclusive, selection.anchor.endExclusive, "alternative()")
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        fixture.assertNoFixtureErrors()
        val stale = readPage(fixture = fixture, source = binding, budget = fixture.budget, remainder = first.remainder)
        check(stale is ValueFlowRead.Rejected) { "Edited producer retained its old continuation: $stale" }
        assertEquals(ValueFlowRejection.STALE_SITE, stale.cause)
        val oldRead = first.step.transfers.single().target
        val staleRead = readPage(fixture = fixture, source = oldRead, budget = fixture.budget, remainder = null)
        check(staleRead is ValueFlowRead.Rejected) { "An edited definition must invalidate its previous read" }
        assertEquals(ValueFlowRejection.STALE_SITE, staleRead.cause)
        val fresh = restore(fixture, "write", ValueSiteRoleClaim.LocalBinding)
        assertFalse(binding.identity == fresh.identity)
        assertEquals(fresh.identity, capturedBinding(fixture, "alternative").identity)
    }

    fun testExpiredGrantCannotPublishCapturedReads() {
        val fixture = sourceFixture()
        val binding = capturedBinding(fixture)
        val request = ValueFlowRequest(binding, fixture.budget, RelationSearchBoundary.RETAINED_SUBJECT)
        val domain =
            RelationRequest.start(
                subject = binding.enclosing,
                meaning = RelationMeaning.References,
                budget = fixture.budget,
                boundary = request.boundary,
            )
        val resources = fixture.budget.resources as ResourceBudget.Bounded
        val expired = System.nanoTime() - TimeUnit.MILLISECONDS.toNanos(resources.elapsedTimeLimit.value)
        val read = runBlocking {
            readAction {
                val adapter = IntellijValueFlowCompilerAdapter()
                val prepared = adapter.prepare(project, domain, fixture.model)
                check(prepared is IntellijValueFlowCompilerAdapter.Prepared.Ready)
                val assignment = checkNotNull(prepared.owner.exactRetainedValueElement(binding.range))
                IntellijValueFlowNative(
                        request = request,
                        owner = prepared.owner,
                        scope = prepared.scope,
                        projection = prepared.projection,
                        observation = adapter.observation,
                        started = expired,
                        onWork = {},
                    )
                    .read(assignment)
            }
        }
        check(read is ValueFlowRead.Observed) { "Expected an expired inventory: $read" }
        assertEquals(ValueFlowTerminal.Unresolved, read.step.terminal)
        val obligation = read.step.obligations.single()
        assertEquals(ValueFlowUnsupportedCause.TIME_LIMIT_REACHED, obligation.cause)
        assertEquals(ValueFlowObligationEvidence.None, obligation.evidence)
        assertEquals(binding.identity, obligation.site.identity)
        assertTrue(read.step.transfers.isEmpty() && read.step.reviewedTransfers.isEmpty())
    }

    fun testInsufficientWorkOrBytesCannotExhaustACapturedWrite() {
        val fixture = sourceFixture()
        val producer = seeded(fixture, pagedOwner(), "replacement")
        val resources = fixture.budget.resources as ResourceBudget.Bounded
        val small =
            fixture.budget.copy(resources = resources.copy(workUnitLimit = WorkUnitLimit.parse(5).nativeRefined()))
        val work = readPage(fixture = fixture, source = producer, budget = small, remainder = null)
        check(work is ValueFlowRead.Observed) { "Work grant rejected before reading: $work" }
        assertEquals(ValueFlowTerminal.Unresolved, work.step.terminal)
        assertEquals(ValueFlowUnsupportedCause.WORK_LIMIT_REACHED, work.step.obligations.single().cause)
        assertEquals(ValueFlowObligationEvidence.None, work.step.obligations.single().evidence)
        assertTrue(work.step.transfers.isEmpty())
        val complete = step(fixture, producer)
        assertEquals(ValueFlowTerminal.SupportedDomainExhausted, complete.terminal)
        val edgeLimit = complete.retainedBytes + reservedValueObligationBytes(producer) - 1
        val reduced = fixture.budget.copy(returnedBytes = RelationByteLimit.parse(edgeLimit).nativeRefined())
        val limited = readPage(fixture = fixture, source = producer, budget = reduced, remainder = null)
        check(limited is ValueFlowRead.Observed) { "Expected room for the grant stop: $limited" }
        assertEquals(ValueFlowTerminal.Unresolved, limited.step.terminal)
        assertEquals(ValueFlowUnsupportedCause.BYTE_LIMIT_REACHED, limited.step.obligations.single().cause)
        assertEquals(ValueFlowObligationEvidence.None, limited.step.obligations.single().evidence)
        assertTrue(limited.step.retainedBytes <= edgeLimit && limited.step.transfers.isEmpty())
        val bytes = fixture.budget.copy(returnedBytes = RelationByteLimit.parse(1).nativeRefined())
        val read = readPage(fixture = fixture, source = producer, budget = bytes, remainder = null)
        check(read is ValueFlowRead.Rejected)
        assertEquals(ValueFlowRejection.GRANT_TOO_SMALL, read.cause)
    }

    private fun firstPage(fixture: NativePacketValueFixture, source: ValueSite): ValueFlowRead.Suspended {
        val resources = fixture.budget.resources as ResourceBudget.Bounded
        val budget = fixture.budget.copy(resources = resources.copy(resultLimit = ResultLimit.parse(1).nativeRefined()))
        val read = readPage(fixture = fixture, source = source, budget = budget, remainder = null)
        check(read is ValueFlowRead.Suspended) { "Expected a suspended scan: $read" }
        assertEquals(ValueFlowSuspensionCause.RESULT_LIMIT_REACHED, read.cause)
        return read
    }

    private fun restore(fixture: NativePacketValueFixture, marker: String, claim: ValueSiteRoleClaim): ValueSite {
        val restored = revalidate(fixture, fixture.markedExpression(pagedOwner(), marker), claim)
        check(restored is ValueModelSiteRead.Revalidated) { "Failed to restore $marker: $restored" }
        return restored.position.site
    }

    private fun capturedBinding(
        fixture: NativePacketValueFixture,
        producer: String = "replacement",
        enclosing: PacketDeclaration = pagedOwner(),
    ): ValueSite {
        val write = step(fixture, seeded(fixture, enclosing, producer))
        assertEquals(ValueFlowTerminal.SupportedDomainExhausted, write.terminal)
        assertTrue(write.obligations.isEmpty() && write.reviewedTransfers.isEmpty())
        val transfer = write.transfers.single()
        val proof = transfer.evidence as ValueCapturedAssignment
        assertEquals(fixture.markedExpression(enclosing, "write").anchor, proof.assignment)
        assertEquals(proof, (transfer.target.localVersion as ValueLocalVersion.Defined).origin)
        return transfer.target
    }

    private fun sourceFixture() =
        packetFixture(
            listOf(pagedOwner().path),
            readSource = { _ ->
                checkNotNull(javaClass.getResourceAsStream("/impact-transfers/CapturedMutation.kt")).use {
                    it.readBytes()
                }
            },
        )
}

private fun mutationProducer(name: String) =
    PacketDeclaration("src/main/kotlin/fixture/impact/mutation/CapturedMutation.kt", "", name)

private fun pagedOwner() = mutationProducer("paged")
