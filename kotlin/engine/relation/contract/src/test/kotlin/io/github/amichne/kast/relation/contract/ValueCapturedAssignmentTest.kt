package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.evidence.read.CanonicalMaterial
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CanonicalCompilerType
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ValueCapturedAssignmentTest {
    @Test
    fun `only the selected callback result can bind this captured declaration`() {
        val f = MutationFixture()
        val write = f.write()
        val target = f.binding(write)
        val source = write.producer.resultSite()
        assertEquals(
            write,
            ValueTransfer.fromCompiler(
                    source = source,
                    target = target,
                    kind = ValueTransferKind.LOCAL_BINDING,
                    evidence = write,
                )
                .flowRefined()
                .evidence,
        )
        f.reject(source, target, ValueTransferEvidence.Direct)
        val outer = ValueSite.fromCompiler(f.owner, source.range, source.role).flowRefined()
        f.reject(outer, target, ValueTransferEvidence.Direct)
        f.reject(outer, target, write)
        f.reject(source, target, f.write(declaration = flowRange(363, 365)))
        f.reject(source, target, f.write(binding = f.callback(start = 382)))
        f.reject(source, target, f.write(binding = f.callback(bodyStart = 393)))
        f.reject(source, target, f.write(callee = "different"))
        f.reject(source, target, MutationFixture(2).write())
        val shorter =
            ValueSite.fromCompiler(
                    enclosing = f.owner,
                    range = flowRange(402, 404),
                    role = source.role,
                    executionOwner = source.executionOwner,
                )
                .flowRefined()
        f.reject(shorter, target, write)
    }

    @Test
    fun `a straight line binding cannot discharge a captured assignment`() {
        val f = MutationFixture()
        val write = f.write()
        val source = write.producer.resultSite()
        val target = f.binding(write)
        val straight =
            ValueLocalVersion.Defined.fromCompiler(
                    execution = f.outer,
                    declaration = write.declaration,
                    block = f.block,
                    definition = write.assignment,
                    rhs = source.range,
                    end = f.end,
                )
                .flowRefined()
        val weaker =
            ValueSite.fromCompiler(
                    enclosing = f.owner,
                    range = write.assignment,
                    role = ValueRole.LocalBinding,
                    localVersion = straight,
                )
                .flowRefined()
        f.reject(source, weaker, write)
        f.reject(source, weaker, ValueTransferEvidence.Direct)
        assertNotEquals(CanonicalMaterial.build { site(target) }, CanonicalMaterial.build { site(weaker) })
        assertTrue(target.retainedBytes > weaker.retainedBytes)
    }

    @Test
    fun `only an exact binary scope contract can establish the invocation`() {
        val f = MutationFixture()
        for (kind in
            listOf(
                CallbackDependencyInvocationKind.UNKNOWN,
                CallbackDependencyInvocationKind.AT_MOST_ONCE,
                CallbackDependencyInvocationKind.AT_LEAST_ONCE,
            )) {
            assertTrue(f.admit(f.callback(kind = kind)) is Refinement.Rejected)
        }
        assertTrue(
            f.admit(
                f.callback(
                    kind = CallbackDependencyInvocationKind.UNKNOWN,
                    provenance = CallbackDependencyContractProvenance.KOTLIN_INLINE_PARAMETER,
                )
            ) is Refinement.Rejected
        )
        assertTrue(f.admit(f.callback(operation = ReviewedEagerAdmissionCase.ITERABLE_FILTER)) is Refinement.Rejected)
        val plain = ValueInvocation.fromCompiler(f.owner, f.rhs, f.callee).flowRefined()
        assertTrue(ValueCapturedAssignment.fromCompiler(f.declaration, f.assignment, plain) is Refinement.Rejected)
        val contradictory = f.contract(provenance = CallbackDependencyContractProvenance.KOTLIN_INLINE_PARAMETER)
        assertEquals(Refinement.Rejected(CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT), contradictory)
    }

    @Test
    fun `assignment and lifetime require one host and normal completion of the exact occurrence`() {
        val f = MutationFixture()
        val write = f.write()
        assertTrue(
            ValueCapturedAssignment.fromCompiler(f.declaration, flowRange(388, 414), write.producer)
                is Refinement.Rejected
        )
        assertTrue(
            ValueCapturedAssignment.fromCompiler(f.declaration, flowRange(395, 400), write.producer)
                is Refinement.Rejected
        )
        assertTrue(f.version(write, execution = MutationFixture(2).outer) is Refinement.Rejected)
        assertTrue(f.version(write, execution = write.producer.executionOwner) is Refinement.Rejected)
        assertTrue(
            f.version(write, end = ValueLocalVersion.End.NextWrite(flowRange(416, 425), flowRange(420, 425)))
                is Refinement.Rejected
        )
        assertTrue(f.version(write, end = ValueLocalVersion.End.CapturedWrite(write)) is Refinement.Rejected)
        assertTrue(
            f.version(write, end = ValueLocalVersion.End.CapturedWrite(MutationFixture(2).write()))
                is Refinement.Rejected
        )
    }

    @Test
    fun `only reads after completion and before the next write retain the captured version`() {
        val f = MutationFixture()
        val write = f.write()
        val version = f.version(write).flowRefined()
        val binding = f.binding(write)
        for (range in listOf(flowRange(379, 380), flowRange(415, 417), flowRange(426, 429), flowRange(451, 452))) {
            assertFalse(version.admitsRead(range))
            val read = ValueSite.fromCompiler(f.owner, range, ValueRole.LocalRead).flowRefined()
            assertTrue(ValueTransfer.fromCompiler(binding, read, ValueTransferKind.LOCAL_READ) is Refinement.Rejected)
            assertTrue(
                ValueSite.fromCompiler(
                    enclosing = f.owner,
                    range = range,
                    role = ValueRole.LocalRead,
                    localVersion = version,
                ) is Refinement.Rejected
            )
        }
        val use = flowRange(431, 432)
        val read =
            ValueSite.fromCompiler(enclosing = f.owner, range = use, role = ValueRole.LocalRead, localVersion = version)
                .flowRefined()
        assertTrue(ValueTransfer.fromCompiler(binding, read, ValueTransferKind.LOCAL_READ) is Refinement.Refined)
        val erased = ValueSite.fromCompiler(f.owner, use, ValueRole.LocalRead).flowRefined()
        assertTrue(ValueTransfer.fromCompiler(binding, erased, ValueTransferKind.LOCAL_READ) is Refinement.Rejected)
        assertTrue(
            LocalBindingReadRemainder.admit(
                source = binding,
                boundary = RelationSearchBoundary.RETAINED_SUBJECT,
                consumed = emptySet(),
                emitted = setOf(erased.identity),
            ) is Refinement.Rejected
        )
    }

    @Test
    fun `the overwritten local cannot lend its stable refinement to a replacement`() {
        val f = MutationFixture()
        val write = f.write()
        val previous =
            ValueLocalVersion.Defined.fromCompiler(
                    execution = f.outer,
                    declaration = f.declaration,
                    block = f.block,
                    definition = f.declaration,
                    rhs = flowRange(365, 370),
                    end = ValueLocalVersion.End.CapturedWrite(write),
                )
                .flowRefined()
        val original =
            ValueSite.fromCompiler(
                    enclosing = f.owner,
                    range = f.declaration,
                    role = ValueRole.LocalBinding,
                    localVersion = previous,
                )
                .flowRefined()
        val fact =
            ValueCondition.StableLocal.fromCompiler(
                    source = original,
                    useRange = flowRange(373, 374),
                    originalType = CanonicalCompilerType.fromCompiler("kotlin.Any").flowRefined(),
                    refinedType = CanonicalCompilerType.fromCompiler("fixture.Payload").flowRefined(),
                )
                .flowRefined()
        val conditions = ValueConditions.Unconditional.requiring(fact).flowRefined()
        val replacement = f.binding(write)
        assertTrue(replacement.withState(conditions = conditions) is Refinement.Rejected)
        assertTrue(
            ValueSite.fromCompiler(
                enclosing = f.owner,
                range = write.assignment,
                role = ValueRole.LocalBinding,
                conditions = conditions,
                localVersion = replacement.localVersion,
            ) is Refinement.Rejected
        )
        assertTrue(previous.admitsRead(flowRange(381, 385)))
        assertTrue(previous.admitsRead(flowRange(423, 425)))
        assertFalse(previous.admitsRead(f.rhs))
        assertFalse(previous.admitsRead(flowRange(431, 432)))
    }
}

private class MutationFixture(generation: Long = 1) {
    val base = ReviewedValueFixture(generation)
    val owner = base.enclosing
    val outer = ValueExecutionOwner.declaration(owner)
    val declaration = flowRange(360, 370)
    val block = flowRange(358, 458)
    val assignment = flowRange(395, 414)
    val rhs = flowRange(401, 414)
    val callee = flowEndpoint(name = "replacement", start = 15, end = 40, generation = generation)
    val end = ValueLocalVersion.End.NextWrite(flowRange(440, 450), flowRange(445, 450))

    fun contract(
        start: Int = 380,
        kind: CallbackDependencyInvocationKind = CallbackDependencyInvocationKind.EXACTLY_ONCE,
        provenance: CallbackDependencyContractProvenance = CallbackDependencyContractProvenance.KOTLIN_BINARY_CONTRACT,
        operation: ReviewedEagerAdmissionCase = ReviewedEagerAdmissionCase.RUN_TOP_LEVEL,
    ) =
        CallbackDependencyContract.fromCompiler(
            basis = owner.lease.identity,
            occurrence = base.occurrence(start, 430),
            owner = base.supplier,
            target = operation.target(base),
            position = base.position(0),
            classDigest = DependencyClassDigest.parse(operation.facadeHash).flowRefined(),
            provenance = provenance,
            invocationKind = kind,
        )

    fun callback(
        start: Int = 380,
        bodyStart: Int = 390,
        kind: CallbackDependencyInvocationKind = CallbackDependencyInvocationKind.EXACTLY_ONCE,
        provenance: CallbackDependencyContractProvenance = CallbackDependencyContractProvenance.KOTLIN_BINARY_CONTRACT,
        operation: ReviewedEagerAdmissionCase = ReviewedEagerAdmissionCase.RUN_TOP_LEVEL,
    ) =
        DeclaredCallbackValueBinding.admit(
                enclosing = owner,
                body = body(bodyStart),
                contract = contract(start, kind, provenance, operation).flowRefined(),
                resultEffect = DeclaredCallbackResultEffect.UNSPECIFIED,
            )
            .flowRefined()

    private fun body(start: Int): RelationCallableBody.Anonymous {
        val range = flowRange(start, 420)
        val signature =
            CanonicalCompilerSignature.function(
                    rawQualifiedIdentity = RelationCallableBody.Anonymous.sourceIdentity(owner.file, range),
                    rawReceiverType = null,
                    rawContextReceiverTypes = emptyList(),
                    rawValueParameterTypes = emptyList(),
                    rawTypeParameterCount = 0,
                )
                .flowRefined() as CanonicalCompilerSignature.Function
        return RelationCallableBody.Anonymous.fromCompiler(owner.file, range, signature).flowRefined()
    }

    fun admit(
        binding: DeclaredCallbackValueBinding,
        declaration: ExactDeclarationTextRange = this.declaration,
        producer: RelationEndpoint = callee,
    ) =
        ValueCapturedAssignment.fromCompiler(
            declaration,
            assignment,
            ValueInvocation.fromCompiler(
                    enclosing = owner,
                    range = rhs,
                    callable = producer,
                    executionOwner = ValueExecutionOwner.declaredCallback(binding),
                )
                .flowRefined(),
        )

    fun write(
        binding: DeclaredCallbackValueBinding = callback(),
        declaration: ExactDeclarationTextRange = this.declaration,
        callee: String = "replacement",
    ) =
        admit(binding, declaration, flowEndpoint(name = callee, start = 15, end = 40, generation = generationNumber))
            .flowRefined()

    private val generationNumber = generation

    fun version(
        write: ValueCapturedAssignment,
        execution: ValueExecutionOwner = outer,
        end: ValueLocalVersion.End = this.end,
    ) = ValueLocalVersion.Defined.fromCapturedAssignment(execution, block, write, end)

    fun binding(write: ValueCapturedAssignment) =
        ValueSite.fromCompiler(
                enclosing = owner,
                range = assignment,
                role = ValueRole.LocalBinding,
                localVersion = version(write).flowRefined(),
            )
            .flowRefined()

    fun reject(source: ValueSite, target: ValueSite, evidence: ValueTransferEvidence) =
        assertEquals(
            Refinement.Rejected(ValueTransferFailure.EVIDENCE_MISMATCH),
            ValueTransfer.fromCompiler(
                source = source,
                target = target,
                kind = ValueTransferKind.LOCAL_BINDING,
                evidence = evidence,
            ),
        )
}
