package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.DetachedVirtualFileUrl
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/** One in-place row has one evidence class, and each lambda that encloses the callback can only weaken it. */
class CallbackEvidenceTest {
    private val fixture = CallbackInvocationFlowFixture()
    private val sink = fixture.endpoint(name = "sink", start = 610, end = 700, parameters = emptyList())
    private val receiver = fixture.endpoint(name = "scope", start = 410, end = 500, parameters = listOf("()->Unit"))
    private val rule =
        DeclaredCallbackEffectRuleIdentity(
            set = DeclaredEffectSetId.parse("acme-steps").refined(),
            version = DeclaredEffectSetVersion.parse(1).refined(),
            digest = DeclaredEffectSetDigest.parse("c".repeat(64)).refined(),
            rule = DeclaredCallbackEffectRuleId.parse("steps.step").refined(),
        )

    @Test
    fun `a row names the class of its own binding`() {
        val cases =
            listOf(
                binary(CallbackDependencyContractProvenance.KOTLIN_INLINE_PARAMETER) to
                    CallbackEvidenceClass.INLINE_PARAMETER,
                binary(CallbackDependencyContractProvenance.KOTLIN_INLINE_BINARY_CONTRACT) to
                    CallbackEvidenceClass.INLINE_PARAMETER,
                reviewedIteration() to CallbackEvidenceClass.INLINE_PARAMETER,
                CallbackBindingEvidence.Bound(fixture.binding) to CallbackEvidenceClass.SCANNED_BODY,
                binary(CallbackDependencyContractProvenance.KOTLIN_BINARY_CONTRACT) to
                    CallbackEvidenceClass.ASSERTED_CONTRACT,
                declared() to CallbackEvidenceClass.DECLARED_RULE,
            )
        for ((binding, expected) in cases) assertEquals(expected, rowEvidence(flow(binding)), binding.toString())
        // Only a `lazy` binding has the reviewed class. Its row is deferred: see KotlinLazyBinaryEvidenceTest.
        assertEquals(
            CallbackEvidenceClass.entries - CallbackEvidenceClass.REVIEWED_STANDARD_LIBRARY_CONTRACT,
            cases.map { it.second }.distinct(),
        )
    }

    /** `target` runs its parameter from inside a lambda that it gives to another function. */
    @Test
    fun `a scanned callback in a lambda with an asserted contract is only asserted`() {
        val enclosing =
            binary(
                provenance = CallbackDependencyContractProvenance.KOTLIN_BINARY_CONTRACT,
                start = 255,
                end = 310,
                supplier = fixture.target,
            )
        val row = row(nestedIn(enclosing))
        assertEquals(
            RelationCallerAttribution.CallbackInPlace(
                CallbackInPlaceProof.CompilerScan,
                CallbackEvidenceClass.ASSERTED_CONTRACT,
            ),
            row.attribution,
        )
    }

    @Test
    fun `a stronger enclosing lambda does not strengthen the row`() {
        val inline =
            binary(
                provenance = CallbackDependencyContractProvenance.KOTLIN_INLINE_PARAMETER,
                start = 255,
                end = 310,
                supplier = fixture.target,
            )
        assertEquals(CallbackEvidenceClass.SCANNED_BODY, rowEvidence(nestedIn(inline)))
    }

    @Test
    fun `a contradicted rule and an unfinished scan are not evidence`() {
        val contradicted =
            setOf(CallbackInvocationFlowCause.STORED_CALLBACK, CallbackInvocationFlowCause.DECLARED_EFFECT_CONTRADICTED)
        val refuted = flow(declared(), contradicted, CallbackInvocationScan.INCOMPLETE)
        val unfinished =
            flow(
                CallbackBindingEvidence.Bound(fixture.binding),
                setOf(CallbackInvocationFlowCause.WORK_LIMIT_REACHED),
                CallbackInvocationScan.INCOMPLETE,
            )
        assertEquals(CallbackEvidence.Unused, refuted.evidence)
        assertEquals(CallbackEvidence.Unused, unfinished.evidence)
    }

    /** A named call in an inlined lambda is a lexical row, and its answer still rests on the inlining. */
    @Test
    fun `an inline call that the policy admits is evidence without a row of its own`() {
        val observation =
            observation(
                CallbackInvocationFlowRead.Unavailable(CallbackInvocationFlowCause.EXTERNAL_CALLABLE),
                CallbackNamedCallPolicy.AdmittedInline,
            )
        assertEquals(CallbackRow.AlreadyNamed, observation.callbackRow())
        assertEquals(CallbackEvidence.InlineParameter, observation.evidence)
    }

    @Test
    fun `combined evidence keeps the weakest class and every rule in each order`() {
        val declared = flow(declared()).evidence
        val asserted = flow(binary(CallbackDependencyContractProvenance.KOTLIN_BINARY_CONTRACT)).evidence
        assertEquals(declared, asserted + declared)
        assertEquals(declared, declared + asserted)
        assertEquals(asserted, asserted + CallbackEvidence.Unused)
        assertEquals(asserted, listOf(CallbackEvidence.Unused, asserted, CallbackEvidence.ScannedBody).combined())
        assertEquals(CallbackEvidence.Unused, emptyList<CallbackEvidence>().combined())
    }

    private fun rowEvidence(flow: CallbackInvocationFlow) =
        assertInstanceOf(RelationCallerAttribution.CallbackInPlace::class.java, row(flow).attribution).evidence

    private fun row(flow: CallbackInvocationFlow): CallbackRow.Named {
        val excluded =
            CallbackNamedCallPolicy.Excluded(CallbackExclusionReason.NON_INLINE_ARGUMENT, fixture.occurrence(20, 180))
        return assertInstanceOf(
            CallbackRow.Named::class.java,
            observation(CallbackInvocationFlowRead.Observed(flow), excluded).callbackRow(),
        )
    }

    private fun observation(
        flow: CallbackInvocationFlowRead,
        policy: CallbackNamedCallPolicy,
    ): RelationCallbackObservation {
        val occurrence = fixture.occurrence(40, 41)
        val request =
            RelationRequest.start(
                sink,
                RelationMeaning.Callers,
                RelationBudget(
                    ResourceBudget(
                        ResultLimit.parse(32).refined(),
                        WorkUnitLimit.parse(100).refined(),
                        ElapsedTimeLimitMillis.parse(1000).refined(),
                    ),
                    RelationByteLimit.parse(100_000).refined(),
                ),
            )
        val membership =
            CallbackResultMembership.fromNativeScope(request, CallbackResultSite.Occurrence(occurrence)).refined()
        return RelationCallbackObservation.fromNativeBoundary(
                request = request,
                occurrence = occurrence,
                target = sink.evidence,
                lexicalOwner = fixture.caller.evidence,
                callbackBody = fixture.occurrence(30, 60),
                policy = policy,
                flow = flow,
                resultProjection = CallbackResultProjection.Unproven(CallbackInvocationFlowCause.OUTSIDE_DOMAIN),
            )
            .refined()
            .projectResult(request, CallbackResultProjection.Admitted(membership))
            .refined()
    }

    private fun flow(
        binding: CallbackBindingEvidence,
        obligations: Set<CallbackInvocationFlowCause> = emptySet(),
        scan: CallbackInvocationScan = CallbackInvocationScan.EXHAUSTIVE,
    ): CallbackInvocationFlow {
        val invocation =
            CallbackParameterInvocation.fromCompiler(
                    fixture.occurrence(270, 285),
                    RelationCallableBody.Named.fromCompiler(fixture.target.evidence).refined(),
                )
                .refined()
        return CallbackInvocationFlow.fromCompiler(
                basis = fixture.lease.identity,
                body = fixture.body,
                binding = binding,
                invocations = if (binding is CallbackBindingEvidence.Bound) listOf(invocation) else emptyList(),
                obligations = obligations,
                scan = scan,
            )
            .refined()
    }

    private fun nestedIn(enclosing: CallbackBindingEvidence): CallbackInvocationFlow {
        val nesting = setOf(CallbackInvocationFlowCause.NESTED_CALLBACK_EXECUTION)
        val body = assertInstanceOf(RelationCallableBody.Anonymous::class.java, fixture.nested.owner)
        val execution =
            CallbackInvocationFlow.fromCompiler(
                    basis = fixture.lease.identity,
                    body = body,
                    binding = enclosing,
                    invocations = emptyList(),
                    obligations = emptySet(),
                    scan = CallbackInvocationScan.EXHAUSTIVE,
                )
                .refined()
        val owner =
            CallbackBodyBinding.fromCompiler(
                    body = body,
                    supply = CallbackBodySupply.Invocation(fixture.occurrence(255, 310)),
                    binding = enclosing,
                    obligations = nesting,
                )
                .refined()
                .withExecution(execution)
                .refined()
        return CallbackInvocationFlow.fromCompiler(
                basis = fixture.lease.identity,
                body = fixture.body,
                binding = CallbackBindingEvidence.Bound(fixture.binding),
                invocations = listOf(fixture.nested),
                obligations = nesting,
                scan = CallbackInvocationScan.EXHAUSTIVE,
            )
            .refined()
            .withOwnerBindings(listOf(owner))
            .refined()
    }

    private fun binary(
        provenance: CallbackDependencyContractProvenance,
        start: Int = 20,
        end: Int = 80,
        supplier: RelationEndpoint.Resolved = fixture.caller,
    ) =
        CallbackBindingEvidence.DependencyContract(
            CallbackDependencyContract.fromCompiler(
                    basis = fixture.lease.identity,
                    occurrence = fixture.occurrence(start, end),
                    owner = RelationCallableBody.Named.fromCompiler(supplier.evidence).refined(),
                    target =
                        library(
                            "fixture.nativeBoundary",
                            "jar:///library.jar!/fixture/LibraryKt.class",
                            fixture.target.evidence.signature,
                        ),
                    position = ValueArgumentPosition.parse(1).refined(),
                    classDigest = DependencyClassDigest.parse("a".repeat(64)).refined(),
                    provenance = provenance,
                    invocationKind = CallbackDependencyInvocationKind.UNKNOWN,
                )
                .refined()
        )

    private fun declared(): CallbackBindingEvidence =
        CallbackBindingEvidence.DependencyContract(
            CallbackDependencyContract.fromDeclaredEffect(
                    basis = fixture.lease.identity,
                    occurrence = fixture.occurrence(20, 80),
                    owner = fixture.supplyingOwner,
                    target = receiver.evidence,
                    rule =
                        DeclaredCallbackEffectRule(
                            identity = rule,
                            callable = receiver.evidence.compilerIdentity,
                            position = ValueArgumentPosition.parse(0).refined(),
                            effect =
                                DeclaredCallbackEffect.InPlace.of(CallbackDependencyInvocationKind.EXACTLY_ONCE)
                                    .refined(),
                        ),
                )
                .refined()
        )

    /** The digests are the ones that Kast reviewed for `IntArray.forEach` in Kotlin 2.4.10. */
    private fun reviewedIteration(): CallbackBindingEvidence {
        val signature =
            CanonicalCompilerSignature.function(
                    rawQualifiedIdentity = "kotlin.collections.forEach",
                    rawReceiverType = "kotlin/IntArray",
                    rawContextReceiverTypes = emptyList(),
                    rawValueParameterTypes = listOf("(kotlin/Int)->kotlin/Unit"),
                    rawTypeParameterCount = 0,
                )
                .refined()
        val iteration =
            ReviewedIteration.admit(
                    target =
                        library(
                            "kotlin.collections.forEach",
                            "jar:///stdlib.jar!/kotlin/collections/ArraysKt.class",
                            signature,
                        ),
                    position = ValueArgumentPosition.parse(0).refined(),
                    classDigest =
                        DependencyClassDigest.parse("872436d952bd6216482465e7213427dde8afe9f7d57cdfd3093bb1fcaf3341eb")
                            .refined(),
                    archive =
                        DependencyArtifactDigest.parse(
                                "4ec0293bc3751423b203f1d8493251c57c42e73eb6377a6b8560d0974ff0a6df"
                            )
                            .refined(),
                )
                .refined()
        return CallbackBindingEvidence.DependencyContract(
            CallbackDependencyContract.fromReviewedIteration(
                    basis = fixture.lease.identity,
                    occurrence = fixture.occurrence(20, 80),
                    owner = fixture.supplyingOwner,
                    operation = iteration,
                )
                .refined()
        )
    }

    private fun library(identity: String, url: String, signature: CanonicalCompilerSignature) =
        CompilerGroundedSymbolEvidence.fromBoundary(
                file = SymbolDiscoveryFileIdentity.External(DetachedVirtualFileUrl.parse(url).refined()),
                rawStartInclusive = 210,
                rawEndExclusive = 400,
                rawName = identity.substringAfterLast('.'),
                rawQualifiedIdentity = identity,
                kind = fixture.target.evidence.kind,
                signature = signature,
            )
            .refined()

    private fun <Value> Refinement<Value, *>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Unexpected rejection: $failure")
        }
}
