package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.relation.contract.CallbackDependencyInvocationKind
import io.github.amichne.kast.relation.contract.ValueCapturedAssignment
import io.github.amichne.kast.relation.contract.ValueExecutionContext
import io.github.amichne.kast.relation.contract.ValueFlowStep
import io.github.amichne.kast.relation.contract.ValueFlowTerminal
import io.github.amichne.kast.relation.contract.ValueFlowUnsupportedCause
import io.github.amichne.kast.relation.contract.ValueLocalVersion
import io.github.amichne.kast.relation.contract.ValueProducerSeedRead
import io.github.amichne.kast.relation.contract.ValueProducerSeedRejection
import io.github.amichne.kast.relation.contract.ValueRole
import io.github.amichne.kast.relation.contract.ValueSite
import io.github.amichne.kast.relation.contract.ValueTransfer
import io.github.amichne.kast.relation.contract.ValueTransferKind
import kotlinx.coroutines.runBlocking

private const val MUTATION = "src/main/kotlin/fixture/impact/mutation/CapturedMutation.kt"
private const val LOOKALIKE = "src/main/kotlin/fixture/impact/lookalike/MutationLookalike.kt"

class NativeCapturedMutationTest : NativeImpactTransferFixture() {
    override val fixtureSdkName = "captured-mutation-jdk"

    fun testDirectReplacement() {
        val fixture = fixture(MUTATION)
        val owner = mutation("direct")
        val replacement = arrivals(fixture, owner, "replacement", "B")
        val original = arrivals(fixture, owner, "original", "A")
        assertEquals(original.range, (replacement.localVersion as ValueLocalVersion.Defined).declaration)
    }

    fun testSubsequentOverwrite() {
        val fixture = fixture(MUTATION)
        val owner = mutation("overwritten")
        val _ = arrivals(fixture, owner, "original")
        val first = arrivals(fixture, owner, "replacement", "A")
        val next = arrivals(fixture, owner, "subsequent", "B")
        assertEquals(next.range, (first.localVersion as ValueLocalVersion.Defined).end.range)
    }

    fun testIndependentBindings() {
        val fixture = fixture(MUTATION)
        val owner = mutation("independent")
        val _ = arrivals(fixture, owner, "original")
        val _ = arrivals(fixture, owner, "replacement", "A")
        val _ = arrivals(fixture, owner, "subsequent", "B")
    }

    fun testIndependentInvocations() {
        val fixture = fixture(MUTATION)
        val owner = mutation("sequential")
        val _ = arrivals(fixture, owner, "original")
        val first = arrivals(fixture, owner, "replacement", "A")
        val second = arrivals(fixture, owner, "subsequent", "B")
        assertFalse(first.identity == second.identity)
        val firstVersion = first.localVersion as ValueLocalVersion.Defined
        val secondVersion = second.localVersion as ValueLocalVersion.Defined
        val firstWrite = firstVersion.origin as ValueCapturedAssignment
        val secondWrite = secondVersion.origin as ValueCapturedAssignment
        assertEquals(ValueLocalVersion.End.CapturedWrite(secondWrite), firstVersion.end)
        assertFalse(firstWrite.occurrence == secondWrite.occurrence)
        assertEquals(fixture.markedExpression(owner, "next").anchor, second.range)
    }

    fun testQualifiedRun() = scope("qualifiedRun")

    fun testReceiverRun() = scope("receiverRun")

    fun testLet() = scope("usingLet")

    fun testAlso() = scope("usingAlso")

    fun testApply() = scope("usingApply")

    fun testWith() = scope("usingWith")

    private fun scope(name: String) {
        val fixture = fixture(MUTATION)
        val owner = mutation(name)
        val _ = arrivals(fixture, owner, "replacement", "A")
        val _ = arrivals(fixture, owner, "original")
    }

    private fun arrivals(
        fixture: NativePacketValueFixture,
        owner: PacketDeclaration,
        producer: String,
        vararg markers: String,
    ): ValueSite {
        val steps = trace(fixture, owner, mutation(producer))
        val expected = markers.map { fixture.markedExpression(owner, it).anchor }
        val consumer = fixture.callableDeclaration(mutation("consume"))
        val arguments = steps.map { it.source }.filter { it.role is ValueRole.Argument }
        val route = "${owner.name}/$producer: ${steps.summary()}"
        assertEquals(route, expected, arguments.map { it.range })
        for (site in arguments) {
            assertEquals(consumer.compilerIdentity, (site.role as ValueRole.Argument).call.callable.compilerIdentity)
            assertEquals(steps.first().source.enclosing, site.enclosing)
        }
        assertTrue(route, steps.all { it.terminal == ValueFlowTerminal.SupportedDomainExhausted })
        assertTrue(route, steps.all { it.obligations.isEmpty() && it.reviewedTransfers.isEmpty() })
        val binding = steps.first().transfers.single()
        assertEquals(ValueTransferKind.LOCAL_BINDING, binding.kind)
        assertEquals(ValueExecutionContext.Declaration, binding.target.executionOwner.context)
        val reads = steps.single { it.source == binding.target }.transfers
        assertEquals(expected, reads.map { it.target.range })
        assertTrue(reads.all { it.kind == ValueTransferKind.LOCAL_READ })
        if (binding.source.executionOwner.context != ValueExecutionContext.Declaration) {
            val assignment = binding.evidence as ValueCapturedAssignment
            val marker = if (producer == "subsequent") "second" else "invocation"
            assertEquals(fixture.markedExpression(owner, marker).anchor, assignment.occurrence)
            assertEquals(fixture.markedExpression(owner, "initial").anchor, assignment.declaration)
            assertEquals(
                fixture.callableDeclaration(mutation(producer)).compilerIdentity,
                assignment.producer.callable.compilerIdentity,
            )
            assertCapturedTransfer(binding, assignment, reads)
            if (producer == "replacement")
                assertEquals(fixture.markedExpression(owner, "write").anchor, assignment.assignment)
            assertTrue(steps.none { it.source.role is ValueRole.Receiver || it.source.range == assignment.occurrence })
        }
        println("CAPTURED_MUTATION $route")
        return binding.target
    }

    private fun assertCapturedTransfer(
        binding: ValueTransfer,
        assignment: ValueCapturedAssignment,
        reads: List<ValueTransfer>,
    ) {
        val version = binding.target.localVersion as ValueLocalVersion.Defined
        val context = binding.source.executionOwner.context as ValueExecutionContext.DeclaredCallback
        assertEquals(context.binding, assignment.binding)
        assertEquals(CallbackDependencyInvocationKind.EXACTLY_ONCE, assignment.binding.contract.invocationKind)
        assertEquals(binding.source, assignment.producer.resultSite())
        assertEquals(assignment, version.origin)
        assertEquals(assignment.declaration, version.declaration)
        assertEquals(binding.source.range, version.rhs)
        assertEquals(binding.target.range, version.definition)
        assertTrue(reads.all { it.target.localVersion == version })
    }

    fun testConditional() = unsupported("conditional")

    fun testEarlyReturn() = unsupported("earlyReturn")

    fun testEarlyReturnFromInsideProducerArgument() {
        val fixture = fixture(MUTATION)
        val owner = mutation("skippedProducer")
        blocked(fixture, owner, "original")
        blocked(fixture, owner, "argumentProducer")
    }

    fun testUnused() = withoutExecutionProof("unused")

    fun testDeferred() = withoutExecutionProof("deferred")

    fun testLookalike() = withoutExecutionProof("lookalike", LOOKALIKE)

    fun testRepeated() = unsupported("repeated")

    fun testGuardedInvocation() = unsupported("guardedCall")

    fun testSafeCall() = unsupported("safeCall")

    fun testCompetingWrites() {
        val fixture = fixture(MUTATION)
        val owner = mutation("competing")
        blocked(fixture, owner, "original")
        blocked(
            fixture = fixture,
            owner = owner,
            producer = "replacement",
            cause = ValueFlowUnsupportedCause.NESTED_EXECUTION,
        )
        rejectedSeed(fixture, owner, "subsequent")
    }

    fun testShadowed() {
        val fixture = fixture(MUTATION)
        val owner = mutation("shadowed")
        val _ = arrivals(fixture, owner, "original", "B")
        blocked(fixture, owner, "replacement")
    }

    fun testHeap() {
        val fixture = fixture(MUTATION)
        val owner = mutation("heap")
        val original = trace(fixture, owner, mutation("original"))
        println("CAPTURED_MUTATION heap/original: ${original.summary()}")
        assertEquals(
            listOf(ValueFlowTerminal.SupportedDomainExhausted, ValueFlowTerminal.Unresolved),
            original.map { it.terminal },
        )
        val constructorArgument = original.last()
        assertTrue(constructorArgument.source.role is ValueRole.Argument)
        assertEquals(original.first().source.range, constructorArgument.source.range)
        assertEquals(ValueFlowUnsupportedCause.UNSUPPORTED_PROPERTY, constructorArgument.obligations.single().cause)
        assertEquals(constructorArgument.source, constructorArgument.obligations.single().site)
        assertTrue(constructorArgument.transfers.isEmpty() && original.all { it.reviewedTransfers.isEmpty() })
        assertTrue(original.none { it.source.localVersion is ValueLocalVersion.Defined })
        val consumer = fixture.callableDeclaration(mutation("consume"))
        assertTrue(
            original.none {
                (it.source.role as? ValueRole.Argument)?.call?.callable?.compilerIdentity == consumer.compilerIdentity
            }
        )
        assertTrue(original.flatMap { it.transfers }.none { it.evidence is ValueCapturedAssignment })
        blocked(fixture, owner, "replacement")
    }

    private fun unsupported(name: String) {
        val fixture = fixture(MUTATION)
        val owner = mutation(name)
        blocked(fixture, owner, "original")
        blocked(
            fixture = fixture,
            owner = owner,
            producer = "replacement",
            cause = ValueFlowUnsupportedCause.NESTED_EXECUTION,
        )
    }

    private fun withoutExecutionProof(name: String, path: String = MUTATION) {
        val fixture = if (path == MUTATION) fixture(MUTATION) else fixture(MUTATION, path)
        val owner = PacketDeclaration(path, "", name)
        blocked(fixture, owner, "original")
        rejectedSeed(fixture, owner, "replacement")
    }

    private fun rejectedSeed(fixture: NativePacketValueFixture, owner: PacketDeclaration, producer: String) {
        val seed = runBlocking {
            IntellijValueFlowCompilerAdapter()
                .seed(
                    project = project,
                    current = fixture.lease,
                    request = fixture.selection(owner, producer, mutation(producer)),
                    model = fixture.model,
                )
        }
        check(seed is ValueProducerSeedRead.Rejected) {
            "Unexpected execution proof for ${owner.name}/$producer: $seed"
        }
        assertEquals(ValueProducerSeedRejection.NESTED_EXECUTION, seed.cause)
    }

    private fun blocked(
        fixture: NativePacketValueFixture,
        owner: PacketDeclaration,
        producer: String,
        cause: ValueFlowUnsupportedCause = ValueFlowUnsupportedCause.MUTABLE_CONTROL_FLOW,
    ) {
        val steps = trace(fixture, owner, mutation(producer))
        val message = "${owner.name}/$producer: ${steps.summary()}"
        assertTrue(message, steps.none { it.source.role is ValueRole.Argument })
        assertTrue(message, steps.none { it.source.localVersion is ValueLocalVersion.Defined })
        assertTrue(message, steps.all { it.reviewedTransfers.isEmpty() })
        val unresolved = steps.single { it.terminal == ValueFlowTerminal.Unresolved }
        assertEquals(message, listOf(cause), steps.flatMap { it.obligations }.map { it.cause })
        assertEquals(unresolved.source, unresolved.obligations.single().site)
        assertTrue(message, unresolved.transfers.isEmpty())
        println("CAPTURED_MUTATION $message")
    }
}

private fun mutation(name: String) = PacketDeclaration(MUTATION, "", name)

private fun List<ValueFlowStep>.summary() = joinToString { step ->
    "${step.source.role.javaClass.simpleName}@${step.source.range} ${step.obligations.map { it.cause }}"
}
