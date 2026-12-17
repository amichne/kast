package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.module.JavaModuleType
import io.github.amichne.kast.protocol.contract.CALLBACK_EFFECT_MANIFEST_FILE
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetDigest
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckSetDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleOriginDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleProofDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleNotAppliedReasonDocument
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetFailureDocument
import io.github.amichne.kast.relation.intellij.DeclaredEffectSetCheck
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.resourceBytes
import io.github.amichne.kast.runtime.hosted.effects.declaredEffectSetCheck
import java.nio.file.Files
import kotlinx.coroutines.runBlocking

/**
 * `kast declared-effects check` reads the manifest and every set from disk and binds each rule through the compiler,
 * without running a query. Each set and rule keeps its own outcome, so one bad file does not hide the others.
 */
internal class NativeDeclaredEffectsCheckTest : NativeDeclaredEffectSetFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testEveryRuleThatBindsMakesThePacksApplicable(): Unit = runBlocking {
        val fixture = prepare(SOURCES, "mocking.json")

        val check = declaredEffectSetCheck(project, fixture.declaredEffectsCheckRead())

        val result = (check as DeclaredEffectSetCheck.Applicable).result
        val set = result.sets.values.single() as DeclaredEffectsCheckSetDocument.Admitted
        assertEquals("kast/effects/mocking.json", set.path.value)
        assertEquals("acme-mocking", set.id.value)
        assertEquals(1, set.version.value)
        assertEquals(DeclaredEffectSetDigest.of(resourceBytes("mocking.json")), set.sha256)
        val rule = set.rules.values.single()
        assertEquals("mocking.every", rule.id.value)
        assertEquals(
            DeclaredEffectsCheckRuleBindingDocument.Applies(DeclaredEffectsCheckRuleOriginDocument.WORKSPACE),
            rule.binding,
        )
    }

    fun testAnUnboundRuleAndAMalformedSetAreEachListedInPathOrder(): Unit = runBlocking {
        val fixture = prepare(SOURCES, "mocking-unresolved.json")
        Files.write(fixture.workspacePath().resolve("kast/effects/zz-broken.json"), "{".toByteArray())

        val check = declaredEffectSetCheck(project, fixture.declaredEffectsCheckRead())

        val sets = (check as DeclaredEffectSetCheck.Rejecting).result.sets.values
        assertEquals(listOf("kast/effects/mocking.json", "kast/effects/zz-broken.json"), sets.map { it.path.value })
        val rule = (sets[0] as DeclaredEffectsCheckSetDocument.Admitted).rules.values.single()
        assertEquals("mocking.everything", rule.id.value)
        val unresolved =
            (rule.binding as DeclaredEffectsCheckRuleBindingDocument.Invalid).failure
                as QueryDeclaredEffectSetFailureDocument.RuleUnresolved
        assertEquals("mocking.everything", unresolved.rule.rule.value)
        assertEquals(
            QueryDeclaredEffectSetFailureDocument.Malformed(sets[1].path),
            (sets[1] as DeclaredEffectsCheckSetDocument.Rejected).failure,
        )
    }

    /**
     * A rule whose answer the compiler already proves changes nothing, so the check qualifies with its own cause: a
     * scan proves `once` runs its lambda, and `inlined` runs its argument in place.
     */
    fun testARuleTheCompilerAlreadyProvesQualifiesTheCheck(): Unit = runBlocking {
        val fixture = prepare(FLOW, "flow-in-place.json")

        val check = declaredEffectSetCheck(project, fixture.declaredEffectsCheckRead())

        assertTrue("Expected compiler proven, received $check", check is DeclaredEffectSetCheck.CompilerProven)
        assertEquals(
            listOf(
                "flow.once" to proven(DeclaredEffectsCheckRuleProofDocument.SCAN),
                "flow.inlined" to proven(DeclaredEffectsCheckRuleProofDocument.INLINE_PARAMETER),
            ),
            checkedRules(fixture),
        )
    }

    /** A rule on a parameter without a function type binds, but no callback can reach it, so a run cannot apply it. */
    fun testARuleOnAValueParameterIsUnproven(): Unit = runBlocking {
        val fixture = prepare(FLOW, "flow-in-place.json")
        Files.write(fixture.workspacePath().resolve("kast/effects/value.json"), resourceBytes("flow-value.json"))

        val check = declaredEffectSetCheck(project, fixture.declaredEffectsCheckRead())

        assertTrue("Expected rejecting, received $check", check is DeclaredEffectSetCheck.Rejecting)
        assertEquals(
            DeclaredEffectsCheckRuleBindingDocument.NotApplied(
                DeclaredEffectsCheckRuleOriginDocument.WORKSPACE,
                DeclaredEffectsCheckRuleNotAppliedReasonDocument.NOT_A_FUNCTION_PARAMETER,
            ),
            checkedRules(fixture).single { it.first == "flow.value" }.second,
        )
    }

    private fun proven(proof: DeclaredEffectsCheckRuleProofDocument) =
        DeclaredEffectsCheckRuleBindingDocument.CompilerProven(DeclaredEffectsCheckRuleOriginDocument.WORKSPACE, proof)

    fun testAMissingManifestLeavesNothingToList(): Unit = runBlocking {
        val fixture = prepare(SOURCES, "mocking.json")
        Files.delete(fixture.workspacePath().resolve(CALLBACK_EFFECT_MANIFEST_FILE))

        val check = declaredEffectSetCheck(project, fixture.declaredEffectsCheckRead())

        val cause = (check as DeclaredEffectSetCheck.Unavailable).cause
        assertTrue(
            "Expected a missing manifest, received $cause",
            cause is QueryDeclaredEffectSetFailureDocument.ManifestMissing,
        )
    }
}

private val FLOW =
    listOf(
        "Flow.kt" to
            """
package flow

object Flow {
    fun once(block: () -> Unit) {
        block()
    }

    inline fun inlined(block: () -> Unit) {
        block()
    }

    fun value(count: Int): Int = count
}
"""
    )

private val SOURCES =
    listOf(
        "Mocking.kt" to
            """
package mocking

object Mocking {
    fun <T> every(block: () -> T): T = java.util.Optional.empty<T>().orElseGet(block)
}
"""
    )
