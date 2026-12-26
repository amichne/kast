package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.module.JavaModuleType
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.CallbackInPlaceProofDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetDigest
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleOriginDocument
import io.github.amichne.kast.protocol.contract.QueryAppliedCallbackEffectOriginDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackBindingDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackDependencyContractAuthorityDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackInvocationScanDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetFailureDocument
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetsDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryStaticModelDocument
import io.github.amichne.kast.protocol.contract.RelationCallerAttributionDocument
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.budget
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.named
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.policy
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.request
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.resourceBytes
import io.github.amichne.kast.workspace.contract.MovingLiveReadAuthorityFixture
import java.nio.file.Files
import kotlinx.coroutines.runBlocking

/**
 * A non-inline helper whose lambda the compiler cannot follow leaves CALLERS unproven; a workspace set that declares
 * the effect closes it under `--declared-effects`, and stronger compiler evidence refutes a wrong rule.
 */
internal class NativeDeclaredEffectSetTest : NativeDeclaredEffectSetFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testEveryHelperRejectsWithoutPacksAndCompletesWithItsRule(): Unit = runBlocking {
        val fixture = prepare(EffectSetCase.EVERY_LIBRARY, "mocking.json")
        val _ = assertCallbackGraphUnproven(fixture, request())
        val complete = complete(fixture)
        // The rule proves the lambda runs before `every` returns, so the lexical owner is the one named caller.
        val row = complete.items.values.single() as QueryResultItemDocument.ExactSymbol
        assertEquals("consumer.stubTarget", declaredIdentity(checkNotNull(row.signature)))
        val attribution =
            row.connections.values.single().attribution as RelationCallerAttributionDocument.CallbackInPlace
        val proof = attribution.proof as CallbackInPlaceProofDocument.DeclaredEffect
        assertEquals("mocking.every", proof.rule.rule.value)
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
        val applied = binding.authority as QueryCallbackDependencyContractAuthorityDocument.DeclaredByEffectSet
        assertEquals("mocking.every", applied.rule.rule.value)
        val completion = complete.question.proofModel
        assertEquals(QueryStaticModelDocument.COMPILER_RESOLVED_DECLARED_EFFECTS_V1, completion.id)
        val set = completion.declaredEffectSets.values.single()
        assertEquals("acme-mocking", set.id.value)
        assertEquals(1, set.version.value)
        assertEquals(DeclaredEffectSetDigest.of(resourceBytes("mocking.json")), set.sha256)
        val rule = set.rules.values.single()
        assertEquals("mocking.every", rule.id.value)
        assertEquals("mocking.Mocking.every(()->T)", rule.declaration.value)
        assertEquals(QueryAppliedCallbackEffectOriginDocument.Workspace, rule.origin)
    }

    /**
     * Declared effect rules apply per query. Three runs share the Host's project fact store: a run without
     * `--declared-effects` after a set run answers exactly as the first, and the store was used, so a rule cannot have
     * leaked into it.
     */
    fun testADeclaredEffectRunLeavesTheNextRunWithoutSetsUnchanged(): Unit = runBlocking {
        val fixture = prepare(EffectSetCase.EVERY_LIBRARY, "mocking.json")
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
     * proof of absence: without sets the graph stays unproven, and the rule that `kast declared-effects check` binds
     * closes it.
     */
    fun testAnAbstractMemberRejectsWithoutPacksAndCompletesWithItsRule(): Unit = runBlocking {
        val fixture = prepare(EffectSetCase.EVERY_ABSTRACT, "mocking.json")
        assertEquals(
            listOf(
                "mocking.every" to
                    DeclaredEffectsCheckRuleBindingDocument.Applies(DeclaredEffectsCheckRuleOriginDocument.WORKSPACE)
            ),
            checkedRules(fixture),
        )
        val _ = assertCallbackGraphUnproven(fixture, request())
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
        val applied = binding.authority as QueryCallbackDependencyContractAuthorityDocument.DeclaredByEffectSet
        assertEquals("mocking.every", applied.rule.rule.value)
        assertEquals(
            listOf("acme-mocking" to listOf("mocking.every")),
            complete.question.proofModel.declaredEffectSets.values.map { set ->
                set.id.value to set.rules.values.map { rule -> rule.id.value }
            },
        )
    }

    /**
     * The inner lambda runs in place under its own rule, so the outer lambda that supplies it must run too. A rule for
     * the inner callable alone leaves that owner unproven.
     */
    fun testANestedLambdaStaysUnprovenWithARuleForTheInnerCallableOnly(): Unit = runBlocking {
        val inner = prepare(EffectSetCase.NESTED, "nested-inner.json")
        val _ = assertCallbackGraphUnproven(inner, request())
        val (innerProtocol, innerAdmitted) = admit(inner)
        val _ = assertCallbackGraphUnproven(inner, innerAdmitted, innerProtocol)
    }

    /** A rule for the outer callable closes the owner, and the answer names both rules. */
    fun testANestedLambdaCompletesWhenARuleBindsEachOwner(): Unit = runBlocking {
        val fixture = prepare(EffectSetCase.NESTED, "nested.json")
        val _ = assertCallbackGraphUnproven(fixture, request())
        val complete = complete(fixture)
        val row = complete.items.values.single() as QueryResultItemDocument.ExactSymbol
        assertEquals("consumer.stubTarget", declaredIdentity(checkNotNull(row.signature)))
        val callback = complete.relationObservations.values.flatMap { it.callbackObservations.values }.single()
        val flow = callback.flow as QueryCallbackFlowDocument.Observed
        assertTrue(flow.obligations.values.isEmpty())
        val binding = flow.binding as QueryCallbackBindingDocument.DependencyContract
        assertEquals("nested.Sse.emitCatching", declaredIdentity(binding.target.compilerEvidence.signature))
        val applied = binding.authority as QueryCallbackDependencyContractAuthorityDocument.DeclaredByEffectSet
        assertEquals("nested.emitCatching", applied.rule.rule.value)
        val sets = complete.question.proofModel.declaredEffectSets.values
        assertEquals(listOf("acme-nested"), sets.map { it.id.value })
        assertEquals(
            setOf("nested.async", "nested.emitCatching"),
            sets.single().rules.values.map { it.id.value }.toSet(),
        )
    }

    /** Each owner in a deeper chain names its rule, so the outermost rule stays in the basis it closed. */
    fun testAThreeLevelNestingNamesEveryOwnerRule(): Unit = runBlocking {
        val fixture = prepare(EffectSetCase.NESTED_THREE, "nested-three.json")
        val _ = assertCallbackGraphUnproven(fixture, request())
        val complete = complete(fixture)
        val row = complete.items.values.single() as QueryResultItemDocument.ExactSymbol
        assertEquals("consumer.stubTarget", declaredIdentity(checkNotNull(row.signature)))
        assertEquals(
            setOf("nested.outer", "nested.async", "nested.emitCatching"),
            complete.question.proofModel.declaredEffectSets.values.single().rules.values.map { it.id.value }.toSet(),
        )
    }

    fun testARuleTheBodyContradictsRejectsAndNamesTheRule(): Unit = runBlocking {
        val fixture = prepare(EffectSetCase.EVERY_STORING, "mocking.json")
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
            QueryCallbackFlowCauseDocument.DECLARED_EFFECT_CONTRADICTED in observed.obligations.values,
        )
        val binding = observed.binding as QueryCallbackBindingDocument.DependencyContract
        val authority = binding.authority as QueryCallbackDependencyContractAuthorityDocument.DeclaredByEffectSet
        assertEquals("mocking.every", authority.rule.rule.value)
        assertEquals("acme-mocking", authority.rule.set.value)
        // The set applied, but its refuted rule supplied nothing, so the basis names the set and no rule.
        val basis = result.question.proofModel
        assertEquals(QueryStaticModelDocument.COMPILER_RESOLVED_DECLARED_EFFECTS_V1, basis.id)
        assertEquals(
            listOf("acme-mocking" to emptyList<String>()),
            basis.declaredEffectSets.values.map { it.id.value to it.rules.values.map { r -> r.id.value } },
        )
    }

    fun testARuleNoDeclarationMatchesRejectsTheRunBeforeExecution(): Unit = runBlocking {
        val failure = bindingFailure(prepare(EffectSetCase.EVERY_LIBRARY, "mocking-unresolved.json"))
        val unresolved = failure as QueryDeclaredEffectSetFailureDocument.RuleUnresolved
        assertEquals("mocking.everything", unresolved.rule.rule.value)
        assertEquals("acme-mocking", unresolved.rule.set.value)
    }

    /** Owner, name and parameters name no extension: a rule without a receiver binds neither overload. */
    fun testARuleWithoutAReceiverBindsNoExtensionOverload(): Unit = runBlocking {
        val failure = bindingFailure(prepare(EffectSetCase.EVERY_EXTENSIONS, "mocking-ambiguous.json"))
        assertEquals(
            "mocking.every",
            (failure as QueryDeclaredEffectSetFailureDocument.RuleUnresolved).rule.rule.value,
        )
    }

    /** The receiver selects the `String` overload, and its rule closes the call that the body scan cannot. */
    fun testAReceiverSelectsOneOfTwoExtensionOverloads(): Unit = runBlocking {
        val fixture = prepare(EffectSetCase.EVERY_EXTENSIONS, "mocking-string-receiver.json")
        val _ = assertCallbackGraphUnproven(fixture, request())
        val result = complete(fixture)
        assertEquals(
            listOf("acme-mocking" to listOf("mocking.every")),
            result.question.proofModel.declaredEffectSets.values.map { set ->
                set.id.value to set.rules.values.map { rule -> rule.id.value }
            },
        )
    }

    fun testAParameterTheDeclarationLacksRejectsAsOutOfRange(): Unit = runBlocking {
        val failure = bindingFailure(prepare(EffectSetCase.EVERY_LIBRARY, "mocking-out-of-range.json"))
        assertEquals(
            "mocking.every",
            (failure as QueryDeclaredEffectSetFailureDocument.RuleParameterOutOfRange).rule.rule.value,
        )
    }

    /** An inline parameter is already followed by the compiler, so a rule on it neither applies nor is reported. */
    fun testARuleOnAnInlineParameterIsIgnored(): Unit = runBlocking {
        val fixture = prepare(EffectSetCase.EVERY_INLINE, "mocking.json")
        val outcome =
            fixture.protocol().execute(request = request(), lease = fixture.lease, budget = budget, policy = policy)
        val unpacked = (outcome as OperationOutcome.Complete).evidence.payload
        val packed = complete(fixture)
        assertEquals(unpacked.items, packed.items)
        assertEquals(unpacked.relationObservations, packed.relationObservations)
        assertEquals(
            listOf("acme-mocking" to emptyList<String>()),
            packed.question.proofModel.declaredEffectSets.values.map { set ->
                set.id.value to set.rules.values.map { rule -> rule.id.value }
            },
        )
    }

    /** A rejected set file rejects only a selection it can block, so a named healthy set still applies. */
    fun testABrokenSetRejectsOnlyASelectionThatItCanBlock(): Unit = runBlocking {
        val fixture = prepare(EffectSetCase.EVERY_LIBRARY, "mocking.json")
        val sets = fixture.workspacePath().resolve("kast/effects")
        Files.write(sets.resolve("steps-a.json"), resourceBytes("steps-invoked-by.json"))
        Files.write(sets.resolve("steps-b.json"), resourceBytes("steps-invoked-by.json"))
        val mocking = named("acme-mocking")
        val packed = complete(fixture, sets = mocking)
        assertEquals(listOf("acme-mocking"), packed.question.proofModel.declaredEffectSets.values.map { it.id.value })
        val duplicate = admissionFailure(fixture, named("acme-steps"))
        assertEquals("acme-steps", (duplicate as QueryDeclaredEffectSetFailureDocument.DuplicateSetId).set.value)
        assertEquals(duplicate, admissionFailure(fixture, QueryDeclaredEffectSetsDocument.All))
        // A file whose set id is unknown can declare any set, so it blocks the named selection too.
        Files.write(sets.resolve("broken.json"), "{".toByteArray())
        val malformed = admissionFailure(fixture, mocking) as QueryDeclaredEffectSetFailureDocument.Malformed
        assertEquals("kast/effects/broken.json", malformed.path.value)
        assertEquals(malformed, admissionFailure(fixture, named("nope")))
    }

    private fun prepare(case: EffectSetCase, set: String): NativeScopedTraceFixture = prepare(case.files, set)
}

private const val TARGETS =
    """
package proof

fun target(): Int = 1
"""

private enum class EffectSetCase(val files: List<Pair<String, String>>) {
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
