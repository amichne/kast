package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.module.JavaModuleType
import io.github.amichne.kast.protocol.contract.CALLBACK_EFFECT_MANIFEST_FILE
import io.github.amichne.kast.protocol.contract.CallbackEffectPackDigest
import io.github.amichne.kast.protocol.contract.PacksCheckPackDocument
import io.github.amichne.kast.protocol.contract.PacksCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.PacksCheckRuleOriginDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectPackFailureDocument
import io.github.amichne.kast.relation.intellij.CallbackEffectPackCheck
import io.github.amichne.kast.runtime.hosted.NativePackQuery.resourceBytes
import io.github.amichne.kast.runtime.hosted.packs.callbackEffectPackCheck
import java.nio.file.Files
import kotlinx.coroutines.runBlocking

/**
 * `kast packs check` reads the manifest and every pack from disk and binds each rule through the compiler, without
 * running a query. Each pack and rule keeps its own outcome, so one bad file does not hide the others.
 */
internal class NativePacksCheckTest : NativeCallbackEffectPackFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testEveryRuleThatBindsMakesThePacksApplicable(): Unit = runBlocking {
        val fixture = prepare(SOURCES, "mocking.json")

        val check = callbackEffectPackCheck(project, fixture.lease.workspaceRoot)

        val result = (check as CallbackEffectPackCheck.Applicable).result
        val pack = result.packs.values.single() as PacksCheckPackDocument.Admitted
        assertEquals("kast/packs/mocking.json", pack.path.value)
        assertEquals("acme-mocking", pack.id.value)
        assertEquals(1, pack.version.value)
        assertEquals(CallbackEffectPackDigest.of(resourceBytes("mocking.json")), pack.sha256)
        val rule = pack.rules.values.single()
        assertEquals("mocking.every", rule.id.value)
        assertEquals(PacksCheckRuleBindingDocument.Bound(PacksCheckRuleOriginDocument.WORKSPACE), rule.binding)
    }

    fun testAnUnboundRuleAndAMalformedPackAreEachListedInPathOrder(): Unit = runBlocking {
        val fixture = prepare(SOURCES, "mocking-unresolved.json")
        Files.write(fixture.workspacePath().resolve("kast/packs/zz-broken.json"), "{".toByteArray())

        val check = callbackEffectPackCheck(project, fixture.lease.workspaceRoot)

        val packs = (check as CallbackEffectPackCheck.Rejecting).result.packs.values
        assertEquals(listOf("kast/packs/mocking.json", "kast/packs/zz-broken.json"), packs.map { it.path.value })
        val rule = (packs[0] as PacksCheckPackDocument.Admitted).rules.values.single()
        assertEquals("mocking.everything", rule.id.value)
        val unresolved =
            (rule.binding as PacksCheckRuleBindingDocument.Rejected).failure
                as QueryCallbackEffectPackFailureDocument.RuleUnresolved
        assertEquals("mocking.everything", unresolved.rule.rule.value)
        assertEquals(
            QueryCallbackEffectPackFailureDocument.Malformed(packs[1].path),
            (packs[1] as PacksCheckPackDocument.Rejected).failure,
        )
    }

    fun testAMissingManifestLeavesNothingToList(): Unit = runBlocking {
        val fixture = prepare(SOURCES, "mocking.json")
        Files.delete(fixture.workspacePath().resolve(CALLBACK_EFFECT_MANIFEST_FILE))

        val check = callbackEffectPackCheck(project, fixture.lease.workspaceRoot)

        val cause = (check as CallbackEffectPackCheck.Unavailable).cause
        assertTrue(
            "Expected a missing manifest, received $cause",
            cause is QueryCallbackEffectPackFailureDocument.ManifestMissing,
        )
    }
}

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
