package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ImpactCapturedAssignmentTest {
    private val fixture = ImpactReviewedScopeFixture()
    private val host = fixture.base.declaration
    private val declaration = fixture.range(10, 20)
    private val block = fixture.range(5, 99)
    private val assignment = fixture.range(51, 70)
    private val rhs = fixture.range(55, 70)
    private val callback = fixture.declared
    private val execution = ImpactExecutionOwnerDocument.DeclaredCallback(callback)
    private val producer = ImpactInvocationReferenceDocument(rhs, host.copy(range = fixture.range(110, 140)), execution)
    private val proof = ImpactCapturedAssignmentDocument(declaration, assignment, producer)
    private val version =
        ImpactLocalVersionDocument.Defined(
            declaration = declaration,
            block = block,
            definition = assignment,
            rhs = rhs,
            end = ImpactLocalLifetimeEndDocument.NextWrite(fixture.range(95, 99), fixture.range(97, 99)),
            origin = proof,
        )
    private val source = fixture.base.producer.copy(range = rhs, executionOwner = execution)
    private val binding =
        ImpactValueSiteReferenceDocument(
            enclosing = host,
            range = assignment,
            role = ImpactValueRoleDocument.LocalBinding,
            localVersion = version,
        )
    private val write =
        ImpactCompilerTransferDocument(
            source = source,
            target = binding,
            kind = ImpactTransferKindDocument.LOCAL_BINDING,
            evidence = proof,
        )

    @Test
    fun `round trip retains the binding proof and both lifetime boundaries`() {
        val read = binding.copy(role = ImpactValueRoleDocument.LocalRead, range = fixture.range(92, 93))
        val edge = ImpactCompilerTransferDocument(binding, read, ImpactTransferKindDocument.LOCAL_READ)
        val original =
            version.copy(
                definition = declaration,
                rhs = fixture.range(13, 20),
                origin = ImpactLocalOriginDocument.StraightLine,
                end = ImpactLocalLifetimeEndDocument.CapturedWrite(proof),
            )
        val initial = binding.copy(range = declaration, localVersion = original)
        val before = read.copy(range = fixture.range(22, 23), localVersion = ImpactLocalVersionDocument.Unversioned)
        val first = ImpactCompilerTransferDocument(initial, before, ImpactTransferKindDocument.LOCAL_READ)
        for (transfer in listOf(first, write, edge)) {
            assertTrue(transfer.admitsEvidence())
            val restored = Json.decodeFromString<ImpactCompilerTransferDocument>(Json.encodeToString(transfer))
            assertEquals(transfer, restored)
            assertTrue(restored.admitsEvidence())
        }
        assertFalse(first.copy(target = before.copy(range = rhs)).admitsEvidence())
        assertFalse(first.copy(target = before.copy(range = read.range)).admitsEvidence())
        for (invalid in listOf(fixture.range(35, 36), fixture.range(82, 83), fixture.range(95, 96))) {
            assertFalse(edge.copy(target = read.copy(range = invalid)).admitsEvidence())
        }
        assertFalse(
            edge.copy(target = read.copy(localVersion = ImpactLocalVersionDocument.Unversioned)).admitsEvidence()
        )
        assertFalse(first.copy(target = read).admitsEvidence())
        val fact =
            ImpactValueConditionDocument.StableLocal(
                origin =
                    ImpactValueConditionOriginDocument(
                        ImpactExecutionReferenceDocument(host, ImpactExecutionOwnerDocument.Declaration),
                        declaration,
                        initial.role,
                    ),
                useRange = before.range,
                version = original,
                originalType = fixture.base.text("kotlin.Any"),
                refinedType = fixture.base.text("fixture.Payload"),
            )
        assertFalse(binding.copy(conditions = fixture.base.bounded(listOf(fact))).admitsLocalVersion())
    }

    @Test
    fun `a captured read cannot jump to an unrelated owner or bypass the local read edge`() {
        val read = binding.copy(role = ImpactValueRoleDocument.LocalRead, range = fixture.range(92, 93))
        val returned = ImpactValueSiteReferenceDocument(host, read.range, ImpactValueRoleDocument.Return)
        val edge = ImpactCompilerTransferDocument(read, returned, ImpactTransferKindDocument.RETURN)
        assertTrue(edge.admitsEvidence())
        assertFalse(edge.copy(target = returned.copy(enclosing = producer.callable)).admitsEvidence())
        assertFalse(
            ImpactCompilerTransferDocument(source, read, ImpactTransferKindDocument.LOCAL_READ).admitsEvidence()
        )
    }

    @Test
    fun `a direct edge or a mismatched producer cannot introduce the captured version`() {
        assertFalse(write.copy(evidence = ImpactTransferEvidenceDocument.Direct).admitsEvidence())
        val erased = source.copy(executionOwner = ImpactExecutionOwnerDocument.Declaration)
        assertFalse(ImpactCompilerTransferDocument(erased, binding, write.kind).admitsEvidence())
        assertFalse(write.copy(source = erased).admitsEvidence())
        assertFalse(write.copy(source = source.copy(range = fixture.range(56, 70))).admitsEvidence())
        assertFalse(write.copy(evidence = proof.copy(declaration = fixture.range(12, 20))).admitsEvidence())
        assertFalse(write.copy(evidence = proof.copy(assignment = fixture.range(52, 70))).admitsEvidence())
        assertFalse(write.copy(evidence = proof.copy(producer = producer.copy(callable = host))).admitsEvidence())
        val weaker = version.copy(origin = ImpactLocalOriginDocument.StraightLine)
        assertFalse(write.copy(target = binding.copy(localVersion = weaker)).admitsEvidence())
    }

    @Test
    fun `consistent copies of an invalid invocation are still inadmissible`() {
        val contract = callback.contract
        val atMost = contract.copy(invocationKind = QueryCallbackDependencyInvocationKindDocument.AT_MOST_ONCE)
        val inlineOnly =
            contract.copy(
                provenance = QueryCallbackDependencyContractProvenanceDocument.INLINE_PARAMETER,
                invocationKind = QueryCallbackDependencyInvocationKindDocument.UNKNOWN,
            )
        val wrongTarget =
            contract.copy(target = contract.target.copy(qualifiedIdentity = fixture.base.text("fixture.let")))
        val late = contract.copy(occurrenceRange = fixture.range(30, 96))
        for (altered in listOf(atMost, inlineOnly, wrongTarget, late)) {
            reject(callback.copy(contract = altered))
        }
        reject(callback.copy(body = callback.body.copy(range = fixture.range(60, 80))))
    }

    private fun reject(bindingProof: ImpactDeclaredCallbackValueBindingDocument) {
        val alternate = ImpactExecutionOwnerDocument.DeclaredCallback(bindingProof)
        val invalid = proof.copy(producer = producer.copy(executionOwner = alternate))
        val target = binding.copy(localVersion = version.copy(origin = invalid))
        assertFalse(
            write
                .copy(source = source.copy(executionOwner = alternate), target = target, evidence = invalid)
                .admitsEvidence()
        )
    }
}
