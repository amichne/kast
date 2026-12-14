package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.evidence.read.fixtures.verifyFixture
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.DetachedVirtualFileUrl
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CallbackDependencyContractTest {
    private val fixture = CallbackInvocationFlowFixture()

    @Test
    fun `dependency invocation kinds distinguish reviewed repetition from declared effects`() {
        assertEquals(
            setOf("EXACTLY_ONCE", "AT_MOST_ONCE", "AT_LEAST_ONCE", "UNKNOWN", "ZERO_OR_MORE"),
            CallbackDependencyInvocationKind.entries.map { it.name }.toSet(),
        )
    }

    @Test
    fun `declared contract preserves binary identity without a dependency body invocation`(): Unit =
        with(fixture) {
            for (kind in
                CallbackDependencyInvocationKind.entries -
                    CallbackDependencyInvocationKind.ZERO_OR_MORE) assertContractKind(kind)
        }

    private fun CallbackInvocationFlowFixture.assertContractKind(kind: CallbackDependencyInvocationKind) {
        val contract = create(external(), kind = kind).value()
        val flow = flow(contract).value()
        assertSame(contract, (flow.binding as CallbackBindingEvidence.DependencyContract).binding)
        assertTrue(flow.invocations.isEmpty())
        assertTrue(flow.obligations.isEmpty())
        val expected =
            flow
                .canonicalProjection()
                .verifyFixture(CallbackDependencyContractTest::class.java, "dependency-${kind.name}")
        assertTrue(expected.contains("DEPENDENCY_CONTRACT"))
        val authority = contract.authority as CallbackDependencyContractAuthority.Binary
        assertTrue(expected.contains(authority.classDigest.value))
        assertEquals(CallbackDependencyContractProvenance.KOTLIN_BINARY_CONTRACT, authority.provenance)
        assertEquals(kind, contract.invocationKind)
        assertEquals("jar:///library.jar!/fixture/Boundary.class", contract.target.file.stableValue)
    }

    @Test
    fun `contract rejects authored targets invalid formal position and invalid class digest`(): Unit =
        with(fixture) {
            assertEquals(
                CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT,
                create(external(), kind = CallbackDependencyInvocationKind.ZERO_OR_MORE).failure(),
            )
            assertEquals(CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT, create(target.evidence).failure())
            assertEquals(
                CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT,
                create(external(), position = 2).failure(),
            )
            for (digest in listOf("", "a".repeat(63), "A".repeat(64), "g".repeat(64))) assertEquals(
                CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT,
                DependencyClassDigest.parse(digest).failure(),
            )
            assertEquals(
                CallbackInvocationFlowFailure.INVOCATION_OUTSIDE_OWNER,
                create(external(), occurrence = occurrence(200, 201)).failure(),
            )
        }

    /** The inline modifier is the binary's own proof; it states no count and keeps the binary target and digest. */
    @Test
    fun `an inline parameter binds a library target as zero or more without a body invocation`(): Unit =
        with(fixture) {
            val contract = inline(external()).value()
            val authority = contract.authority as CallbackDependencyContractAuthority.Binary
            assertEquals(CallbackDependencyContractProvenance.KOTLIN_INLINE_PARAMETER, authority.provenance)
            assertEquals(CallbackDependencyInvocationKind.ZERO_OR_MORE, contract.invocationKind)
            val flow = flow(contract).value()
            assertTrue(flow.invocations.isEmpty())
            assertTrue(flow.obligations.isEmpty())
            assertEquals(CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT, inline(target.evidence).failure())
            assertEquals(
                CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT,
                CallbackDependencyContract.fromCompiler(
                        lease.identity,
                        occurrence(20, 80),
                        supplyingOwner,
                        external(),
                        ValueArgumentPosition.parse(1).value(),
                        DependencyClassDigest.parse("ab".repeat(32)).value(),
                        CallbackDependencyContractProvenance.KOTLIN_INLINE_PARAMETER,
                        CallbackDependencyInvocationKind.EXACTLY_ONCE,
                    )
                    .failure(),
            )
        }

    private fun CallbackInvocationFlowFixture.inline(target: CompilerGroundedSymbolEvidence) =
        CallbackDependencyContract.fromInlineParameter(
            lease.identity,
            occurrence(20, 80),
            supplyingOwner,
            target,
            ValueArgumentPosition.parse(1).value(),
            DependencyClassDigest.parse("ab".repeat(32)).value(),
        )

    @Test
    fun `contract cannot erase source containment scan or nested activation obligations`(): Unit =
        with(fixture) {
            assertEquals(
                CallbackInvocationFlowFailure.BODY_OUTSIDE_ARGUMENT,
                flow(contract(), callbackBody = anonymous(100, 110)).failure(),
            )
            assertEquals(
                CallbackInvocationFlowFailure.INVALID_SCAN_PROOF,
                flow(contract(), scan = CallbackInvocationScan.INCOMPLETE).failure(),
            )
            assertEquals(
                CallbackInvocationFlowFailure.UNBOUND_INVOCATION,
                flow(contract(), invocations = listOf(nested)).failure(),
            )
            val nestedContract = create(external(), occurrence = occurrence(32, 55), owner = body).value()
            assertEquals(
                CallbackInvocationFlowFailure.MISSING_OBLIGATION,
                flow(nestedContract, callbackBody = anonymous(35, 50)).failure(),
            )
            assertEquals(
                setOf(CallbackInvocationFlowCause.NESTED_CALLBACK_EXECUTION),
                flow(
                        nestedContract,
                        callbackBody = anonymous(35, 50),
                        obligations = setOf(CallbackInvocationFlowCause.NESTED_CALLBACK_EXECUTION),
                    )
                    .value()
                    .obligations,
            )
        }

    private fun CallbackInvocationFlowFixture.external(): CompilerGroundedSymbolEvidence =
        CompilerGroundedSymbolEvidence.fromBoundary(
                SymbolDiscoveryFileIdentity.External(
                    DetachedVirtualFileUrl.parse("jar:///library.jar!/fixture/Boundary.class").value()
                ),
                210,
                400,
                target.evidence.name.value,
                "fixture.nativeBoundary",
                target.evidence.kind,
                target.evidence.signature,
            )
            .value()

    private fun CallbackInvocationFlowFixture.create(
        target: CompilerGroundedSymbolEvidence,
        position: Int = 1,
        occurrence: RelationOccurrence = occurrence(20, 80),
        owner: RelationCallableBody = supplyingOwner,
        kind: CallbackDependencyInvocationKind = CallbackDependencyInvocationKind.EXACTLY_ONCE,
    ) =
        CallbackDependencyContract.fromCompiler(
            lease.identity,
            occurrence,
            owner,
            target,
            ValueArgumentPosition.parse(position).value(),
            DependencyClassDigest.parse("ab".repeat(32)).value(),
            CallbackDependencyContractProvenance.KOTLIN_BINARY_CONTRACT,
            kind,
        )

    private fun CallbackInvocationFlowFixture.contract() = create(external()).value()

    private fun CallbackInvocationFlowFixture.flow(
        contract: CallbackDependencyContract,
        callbackBody: RelationCallableBody.Anonymous = body,
        scan: CallbackInvocationScan = CallbackInvocationScan.EXHAUSTIVE,
        invocations: List<CallbackParameterInvocation> = emptyList(),
        obligations: Set<CallbackInvocationFlowCause> = emptySet(),
    ) =
        CallbackInvocationFlow.fromCompiler(
            lease.identity,
            callbackBody,
            CallbackBindingEvidence.DependencyContract(contract),
            invocations,
            obligations,
            scan,
        )
}
