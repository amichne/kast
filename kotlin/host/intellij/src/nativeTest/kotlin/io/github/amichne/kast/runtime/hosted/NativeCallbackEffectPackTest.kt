package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.module.JavaModuleType
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.CallbackEffectPackDigest
import io.github.amichne.kast.protocol.contract.CallbackInPlaceProofDocument
import io.github.amichne.kast.protocol.contract.PacksCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.PacksCheckRuleOriginDocument
import io.github.amichne.kast.protocol.contract.QueryAppliedCallbackEffectOriginDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackBindingDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackDependencyContractAuthorityDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectPackFailureDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectPacksDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackInvocationScanDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryStaticModelDocument
import io.github.amichne.kast.protocol.contract.RelationCallerAttributionDocument
import io.github.amichne.kast.runtime.hosted.NativePackQuery.budget
import io.github.amichne.kast.runtime.hosted.NativePackQuery.named
import io.github.amichne.kast.runtime.hosted.NativePackQuery.policy
import io.github.amichne.kast.runtime.hosted.NativePackQuery.request
import io.github.amichne.kast.runtime.hosted.NativePackQuery.resourceBytes
import io.github.amichne.kast.workspace.contract.MovingLiveReadAuthorityFixture
import java.nio.file.Files
import kotlinx.coroutines.runBlocking

/**
 * A non-inline helper whose lambda the compiler cannot follow leaves CALLERS unproven; a workspace pack that declares
 * the effect closes it under `--packs`, and stronger compiler evidence refutes a wrong rule.
 */
internal class NativeCallbackEffectPackTest : NativeCallbackEffectPackFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testEveryHelperRejectsWithoutPacksAndCompletesWithItsRule(): Unit = runBlocking {
        val fixture = prepare(PackCase.EVERY_LIBRARY, "mocking.json")
        assertCallbackGraphUnproven(fixture, request())
        val complete = complete(fixture)
        // The rule proves the lambda runs before `every` returns, so the lexical owner is the one named caller.
        val row = complete.items.values.single() as QueryResultItemDocument.ExactSymbol
        assertEquals("consumer.stubTarget", declaredIdentity(checkNotNull(row.signature)))
        val attribution =
            row.connections.values.single().attribution as RelationCallerAttributionDocument.CallbackInPlace
        assertEquals("mocking.every", (attribution.proof as CallbackInPlaceProofDocument.PackRule).rule.rule.value)
        val callback = complete.relationObservations.values.flatMap { it.callbackObservations.values }.single()
        assertEquals(
            "consumer.stubTarget",
            declaredIdentity(callback.lexicalOwner.compilerTarget.compilerEvidence.signature),
        )
        assertEquals("proof.target", declaredIdentity(callback.target.compilerTarget.compilerEvidence.signature))
        val flow = callback.flow as QueryCallbackFlowDocument.Observed
        assertTrue(flow.obligations.values.isEmpty())
        assertEquals(QueryCallbackInvocationScanDocument.EXHAUSTIVE, flow.scan)
        val binding = flow.binding as QueryCallbackBindingDocument.DependencyContract
        assertEquals("mocking.Mocking.every", declaredIdentity(binding.target.compilerEvidence.signature))
        assertEquals("EXACTLY_ONCE", binding.invocationKind.name)
        val applied = binding.authority as QueryCallbackDependencyContractAuthorityDocument.DeclaredByPack
        assertEquals("mocking.every", applied.rule.rule.value)
        val completion = complete.question.completion
        assertEquals(QueryStaticModelDocument.COMPILER_RESOLVED_DECLARED_EFFECTS_V1, completion.model)
        val pack = completion.packs.values.single()
        assertEquals("acme-mocking", pack.id.value)
        assertEquals(1, pack.version.value)
        assertEquals(CallbackEffectPackDigest.of(resourceBytes("mocking.json")), pack.sha256)
        val rule = pack.rules.values.single()
        assertEquals("mocking.every", rule.id.value)
        assertEquals("mocking.Mocking.every(()->T)", rule.declaration.value)
        assertEquals(QueryAppliedCallbackEffectOriginDocument.Workspace, rule.origin)
    }

    /**
     * Pack rules apply per query. Three runs share the Host's project fact store: a run without `--packs` after a pack
     * run answers exactly as the first, and the store was used, so a rule cannot have leaked into it.
     */
    fun testAPackRunLeavesTheNextRunWithoutPacksUnchanged(): Unit = runBlocking {
        val fixture = prepare(PackCase.EVERY_LIBRARY, "mocking.json")
        val summaries = fixture.hostedSummaries(MovingLiveReadAuthorityFixture(fixture.lease.workspaceRoot).admit())
        val unpacked = fixture.protocol(summaries = summaries)
        val before = assertCallbackGraphUnproven(fixture, request(), unpacked)
        val first = complete(fixture, summaries)
        val after = assertCallbackGraphUnproven(fixture, request(), unpacked)
        // Each run retains its own evidence under a fresh reference; every answer field is unchanged.
        assertEquals(before.model, after.model)
        assertEquals(before.cause, after.cause)
        assertEquals(
            (before.evidence as QueryCompletionEvidenceDocument.Retained).question,
            (after.evidence as QueryCompletionEvidenceDocument.Retained).question,
        )
        assertEquals(first.question, complete(fixture, summaries).question)
        val counters = fixture.observation.snapshot()
        println("PACK-ISOLATION counters=$counters")
    }

    /**
     * An interface member has no body, so its implementation decides whether the lambda runs. The empty walk is no
     * proof of absence: without packs the graph stays unproven, and the rule that `kast packs check` binds closes it.
     */
    fun testAnAbstractMemberRejectsWithoutPacksAndCompletesWithItsRule(): Unit = runBlocking {
        val fixture = prepare(PackCase.EVERY_ABSTRACT, "mocking.json")
        assertEquals(
            listOf("mocking.every" to PacksCheckRuleBindingDocument.Bound(PacksCheckRuleOriginDocument.WORKSPACE)),
            checkedRules(fixture),
        )
        assertCallbackGraphUnproven(fixture, request())
        val complete = complete(fixture)
        val row = complete.items.values.single() as QueryResultItemDocument.ExactSymbol
        assertEquals("consumer.stubTarget", declaredIdentity(checkNotNull(row.signature)))
        val callback = complete.relationObservations.values.flatMap { it.callbackObservations.values }.single()
        val flow = callback.flow as QueryCallbackFlowDocument.Observed
        assertTrue(flow.obligations.values.isEmpty())
        assertEquals(QueryCallbackInvocationScanDocument.EXHAUSTIVE, flow.scan)
        val binding = flow.binding as QueryCallbackBindingDocument.DependencyContract
        assertEquals("mocking.Mocking.every", declaredIdentity(binding.target.compilerEvidence.signature))
        assertEquals("EXACTLY_ONCE", binding.invocationKind.name)
        val applied = binding.authority as QueryCallbackDependencyContractAuthorityDocument.DeclaredByPack
        assertEquals("mocking.every", applied.rule.rule.value)
        assertEquals(
            listOf("acme-mocking" to listOf("mocking.every")),
            complete.question.completion.packs.values.map { it.id.value to it.rules.values.map { r -> r.id.value } },
        )
    }

    /**
     * The inner lambda runs in place under its own rule, so the outer lambda that supplies it must run too. A rule for
     * the inner callable alone leaves that owner unproven.
     */
    fun testANestedLambdaStaysUnprovenWithARuleForTheInnerCallableOnly(): Unit = runBlocking {
        val inner = prepare(PackCase.NESTED, "nested-inner.json")
        assertCallbackGraphUnproven(inner, request())
        val (innerProtocol, innerAdmitted) = admit(inner)
        assertCallbackGraphUnproven(inner, innerAdmitted, innerProtocol)
    }

    /** A rule for the outer callable closes the owner, and the answer names both rules. */
    fun testANestedLambdaCompletesWhenARuleBindsEachOwner(): Unit = runBlocking {
        val fixture = prepare(PackCase.NESTED, "nested.json")
        assertCallbackGraphUnproven(fixture, request())
        val complete = complete(fixture)
        val row = complete.items.values.single() as QueryResultItemDocument.ExactSymbol
        assertEquals("consumer.stubTarget", declaredIdentity(checkNotNull(row.signature)))
        val callback = complete.relationObservations.values.flatMap { it.callbackObservations.values }.single()
        val flow = callback.flow as QueryCallbackFlowDocument.Observed
        assertTrue(flow.obligations.values.isEmpty())
        val binding = flow.binding as QueryCallbackBindingDocument.DependencyContract
        assertEquals("nested.Sse.emitCatching", declaredIdentity(binding.target.compilerEvidence.signature))
        val applied = binding.authority as QueryCallbackDependencyContractAuthorityDocument.DeclaredByPack
        assertEquals("nested.emitCatching", applied.rule.rule.value)
        val packs = complete.question.completion.packs.values
        assertEquals(listOf("acme-nested"), packs.map { it.id.value })
        assertEquals(
            setOf("nested.async", "nested.emitCatching"),
            packs.single().rules.values.map { it.id.value }.toSet(),
        )
    }

    /** Each owner in a deeper chain names its rule, so the outermost rule stays in the basis it closed. */
    fun testAThreeLevelNestingNamesEveryOwnerRule(): Unit = runBlocking {
        val fixture = prepare(PackCase.NESTED_THREE, "nested-three.json")
        assertCallbackGraphUnproven(fixture, request())
        val complete = complete(fixture)
        val row = complete.items.values.single() as QueryResultItemDocument.ExactSymbol
        assertEquals("consumer.stubTarget", declaredIdentity(checkNotNull(row.signature)))
        assertEquals(
            setOf("nested.outer", "nested.async", "nested.emitCatching"),
            complete.question.completion.packs.values.single().rules.values.map { it.id.value }.toSet(),
        )
    }

    fun testARuleTheBodyContradictsRejectsAndNamesTheRule(): Unit = runBlocking {
        val fixture = prepare(PackCase.EVERY_STORING, "mocking.json")
        val (protocol, admitted) = admit(fixture)
        val rejection = assertCallbackGraphUnproven(fixture, admitted, protocol)
        val evidence = rejection.evidence as QueryCompletionEvidenceDocument.Retained
        val read =
            protocol.execute(request = evidence.readRequest(), lease = fixture.lease, budget = budget, policy = policy)
        val result = (read as OperationOutcome.Qualified).evidence.payload
        val flow = result.relationObservations.values.flatMap { it.callbackObservations.values }.single().flow
        val observed = flow as QueryCallbackFlowDocument.Observed
        assertTrue(
            "The contradiction must stay in the evidence: ${observed.obligations.values}",
            QueryCallbackFlowCauseDocument.PACK_RULE_CONTRADICTED in observed.obligations.values,
        )
        val binding = observed.binding as QueryCallbackBindingDocument.DependencyContract
        val authority = binding.authority as QueryCallbackDependencyContractAuthorityDocument.DeclaredByPack
        assertEquals("mocking.every", authority.rule.rule.value)
        assertEquals("acme-mocking", authority.rule.pack.value)
        // The pack applied, but its refuted rule supplied nothing, so the basis names the pack and no rule.
        val basis = result.question.completion
        assertEquals(QueryStaticModelDocument.COMPILER_RESOLVED_DECLARED_EFFECTS_V1, basis.model)
        assertEquals(
            listOf("acme-mocking" to emptyList<String>()),
            basis.packs.values.map { it.id.value to it.rules.values.map { r -> r.id.value } },
        )
    }

    fun testARuleNoDeclarationMatchesRejectsTheRunBeforeExecution(): Unit = runBlocking {
        val failure = bindingFailure(prepare(PackCase.EVERY_LIBRARY, "mocking-unresolved.json"))
        val unresolved = failure as QueryCallbackEffectPackFailureDocument.RuleUnresolved
        assertEquals("mocking.everything", unresolved.rule.rule.value)
        assertEquals("acme-mocking", unresolved.rule.pack.value)
    }

    /** Owner, name and parameters name no extension: a rule without a receiver binds neither overload. */
    fun testARuleWithoutAReceiverBindsNoExtensionOverload(): Unit = runBlocking {
        val failure = bindingFailure(prepare(PackCase.EVERY_EXTENSIONS, "mocking-ambiguous.json"))
        assertEquals(
            "mocking.every",
            (failure as QueryCallbackEffectPackFailureDocument.RuleUnresolved).rule.rule.value,
        )
    }

    /** The receiver selects the `String` overload, and its rule closes the call that the body scan cannot. */
    fun testAReceiverSelectsOneOfTwoExtensionOverloads(): Unit = runBlocking {
        val fixture = prepare(PackCase.EVERY_EXTENSIONS, "mocking-string-receiver.json")
        assertCallbackGraphUnproven(fixture, request())
        val result = complete(fixture)
        assertEquals(
            listOf("acme-mocking" to listOf("mocking.every")),
            result.question.completion.packs.values.map { it.id.value to it.rules.values.map { r -> r.id.value } },
        )
    }

    fun testAParameterTheDeclarationLacksRejectsAsOutOfRange(): Unit = runBlocking {
        val failure = bindingFailure(prepare(PackCase.EVERY_LIBRARY, "mocking-out-of-range.json"))
        assertEquals(
            "mocking.every",
            (failure as QueryCallbackEffectPackFailureDocument.RuleParameterOutOfRange).rule.rule.value,
        )
    }

    /** An inline parameter is already followed by the compiler, so a rule on it neither applies nor is reported. */
    fun testARuleOnAnInlineParameterIsIgnored(): Unit = runBlocking {
        val fixture = prepare(PackCase.EVERY_INLINE, "mocking.json")
        val outcome =
            fixture.protocol().execute(request = request(), lease = fixture.lease, budget = budget, policy = policy)
        val unpacked = (outcome as OperationOutcome.Complete).evidence.payload
        val packed = complete(fixture)
        assertEquals(unpacked.items, packed.items)
        assertEquals(unpacked.relationObservations, packed.relationObservations)
        assertEquals(
            listOf("acme-mocking" to emptyList<String>()),
            packed.question.completion.packs.values.map { it.id.value to it.rules.values.map { r -> r.id.value } },
        )
    }

    /** A rejected pack file rejects only a selection it can block, so a named healthy pack still applies. */
    fun testABrokenPackRejectsOnlyASelectionThatItCanBlock(): Unit = runBlocking {
        val fixture = prepare(PackCase.EVERY_LIBRARY, "mocking.json")
        val packs = fixture.workspacePath().resolve("kast/packs")
        Files.write(packs.resolve("steps-a.json"), resourceBytes("steps-invoked-by.json"))
        Files.write(packs.resolve("steps-b.json"), resourceBytes("steps-invoked-by.json"))
        val mocking = named("acme-mocking")
        val packed = complete(fixture, packs = mocking)
        assertEquals(listOf("acme-mocking"), packed.question.completion.packs.values.map { it.id.value })
        val duplicate = admissionFailure(fixture, named("acme-steps"))
        assertEquals("acme-steps", (duplicate as QueryCallbackEffectPackFailureDocument.DuplicatePackId).pack.value)
        assertEquals(duplicate, admissionFailure(fixture, QueryCallbackEffectPacksDocument.All))
        // A file whose pack id is unknown can declare any pack, so it blocks the named selection too.
        Files.write(packs.resolve("broken.json"), "{".toByteArray())
        val malformed = admissionFailure(fixture, mocking) as QueryCallbackEffectPackFailureDocument.Malformed
        assertEquals("kast/packs/broken.json", malformed.path.value)
        assertEquals(malformed, admissionFailure(fixture, named("nope")))
    }

    private fun prepare(case: PackCase, pack: String): NativeScopedTraceFixture = prepare(case.files, pack)
}

private const val TARGETS =
    """
package proof

fun target(): Int = 1
"""

private enum class PackCase(val files: List<Pair<String, String>>) {
    /** `every` forwards its lambda to a library callable the compiler cannot see into. */
    EVERY_LIBRARY(
        listOf(
            "Targets.kt" to TARGETS,
            "Mocking.kt" to
                """
package mocking

class Stubbing<T>(val value: T)

object Mocking {
    fun <T> every(block: () -> T): Stubbing<T> = Stubbing(java.util.Optional.empty<T>().orElseGet(block))
}
""",
            "Caller.kt" to CALLER,
        )
    ),

    /** `every` stores its lambda in a field, which refutes an in-place rule. */
    EVERY_STORING(
        listOf(
            "Targets.kt" to TARGETS,
            "Mocking.kt" to
                """
package mocking

class Stubbing<T>(val value: T)

object Mocking {
    var recorded: Any? = null

    fun <T> every(block: () -> T): Stubbing<T>? {
        recorded = block
        return null
    }
}
""",
            "Caller.kt" to CALLER,
        )
    ),

    /** Two extensions share the rule's owner, name and parameters; only the receiver tells them apart. */
    EVERY_EXTENSIONS(
        listOf(
            "Targets.kt" to TARGETS,
            "Mocking.kt" to
                """
package mocking

fun String.every(block: () -> Unit) {
    if (isNotEmpty()) java.util.Optional.empty<Unit>().orElseGet(block)
}

fun Int.every(block: () -> Unit) {
    if (this > 0) java.util.Optional.empty<Unit>().orElseGet(block)
}
""",
            "Caller.kt" to
                """
package consumer

import mocking.every

fun stubTarget() {
    "a".every { proof.target() }
}
""",
        )
    ),

    /** `every` is an interface member with no body; an implementation decides whether its lambda runs. */
    EVERY_ABSTRACT(
        listOf(
            "Targets.kt" to TARGETS,
            "Mocking.kt" to
                """
package mocking

class Stubbing<T>(val value: T)

interface Mocking {
    fun <T> every(block: () -> T): Stubbing<T>
}
""",
            "Caller.kt" to
                """
package consumer

import mocking.Mocking

fun stubTarget(mocking: Mocking) {
    mocking.every { proof.target() }
}
""",
        )
    ),

    /** `emitCatching` runs its lambda inside the lambda of `async`; neither body is visible to the compiler. */
    NESTED(
        listOf(
            "Targets.kt" to TARGETS,
            "Nested.kt" to
                """
package nested

object Launch {
    fun async(block: () -> Unit) {
        java.util.Optional.empty<Unit>().orElseGet(block)
    }
}

object Sse {
    fun emitCatching(block: () -> Unit) {
        java.util.Optional.empty<Unit>().orElseGet(block)
    }
}
""",
            "Caller.kt" to
                """
package consumer

import nested.Launch
import nested.Sse

fun stubTarget() {
    Launch.async { Sse.emitCatching { proof.target() } }
}
""",
        )
    ),

    /** `outer`, `async`, and `emitCatching` each run the next lambda; no body is visible to the compiler. */
    NESTED_THREE(
        listOf(
            "Targets.kt" to TARGETS,
            "Nested.kt" to
                """
package nested

object Launch {
    fun outer(block: () -> Unit) {
        java.util.Optional.empty<Unit>().orElseGet(block)
    }

    fun async(block: () -> Unit) {
        java.util.Optional.empty<Unit>().orElseGet(block)
    }
}

object Sse {
    fun emitCatching(block: () -> Unit) {
        java.util.Optional.empty<Unit>().orElseGet(block)
    }
}
""",
            "Caller.kt" to
                """
package consumer

import nested.Launch
import nested.Sse

fun stubTarget() {
    Launch.outer { Launch.async { Sse.emitCatching { proof.target() } } }
}
""",
        )
    ),

    /** `every` is inline, so the compiler follows its lambda without any rule. */
    EVERY_INLINE(
        listOf(
            "Targets.kt" to TARGETS,
            "Mocking.kt" to
                """
package mocking

class Stubbing<T>(val value: T)

object Mocking {
    inline fun <T> every(block: () -> T): Stubbing<T> = Stubbing(block())
}
""",
            "Caller.kt" to CALLER,
        )
    ),
}

private const val CALLER =
    """
package consumer

import mocking.Mocking

fun stubTarget() {
    Mocking.every { proof.target() }
}
"""
