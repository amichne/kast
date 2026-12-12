package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.module.JavaModuleType
import io.github.amichne.kast.protocol.contract.CallbackEffectPackDigest
import io.github.amichne.kast.protocol.contract.CallbackEffectPackIdDocument
import io.github.amichne.kast.protocol.contract.CallbackEffectPackIdsDocument
import io.github.amichne.kast.protocol.contract.CallbackEffectPackVersionDocument
import io.github.amichne.kast.protocol.contract.CallbackEffectRuleIdDocument
import io.github.amichne.kast.protocol.contract.PacksCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.PacksCheckRuleOriginDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectPackFailureDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectPacksDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.RelationCallerAttributionDocument
import io.github.amichne.kast.runtime.hosted.NativePackQuery.resourceBytes
import io.github.amichne.kast.runtime.hosted.NativeScopedTraceFixture.Companion.SOURCE_DIRECTORY
import kotlinx.coroutines.runBlocking

/** A package-qualified rule cannot choose between file-private functions with identical signatures. */
internal class NativeCallbackEffectPrivateDeclarationTest : NativeCallbackEffectPackFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    private val pack = CallbackEffectPackIdDocument.parse("acme-steps").traceRefined()
    private val named =
        QueryCallbackEffectPacksDocument.Named(CallbackEffectPackIdsDocument.parse(listOf(pack)).traceRefined())
    private val rule =
        QueryCallbackEffectRuleReferenceDocument(
            pack = pack,
            version = CallbackEffectPackVersionDocument.parse(1).traceRefined(),
            sha256 = CallbackEffectPackDigest.of(resourceBytes(STEPS_PACK)),
            rule = CallbackEffectRuleIdDocument.parse("steps.step").traceRefined(),
        )

    fun testOnePrivateStepAndInvokerBind(): Unit = runBlocking {
        val fixture = privateFiles(REGISTERED, "package steps")
        val bound = PacksCheckRuleBindingDocument.Bound(PacksCheckRuleOriginDocument.WORKSPACE)
        assertEquals(listOf("steps.step" to bound), checkedRules(fixture))
        val root = fixture.workspacePath()
        for (selection in listOf(QueryCallbackEffectPacksDocument.All, named)) {
            val row = complete(fixture, packs = selection).items.values.single() as QueryResultItemDocument.ExactSymbol
            assertEquals("run", checkNotNull(row.name).value)
            assertEquals(
                root.resolve("$SOURCE_DIRECTORY/a/Alpha.kt"),
                root.resolve(checkNotNull(row.location).file.value),
            )
            val caller =
                row.connections.values.single().attribution as RelationCallerAttributionDocument.CallbackInvoker
            assertEquals(rule, caller.rule)
        }
    }

    fun testTwoPrivateStepsRejectWithTheRegistrationFirst() = assertAmbiguous(REGISTERED, BLOCKS + STEP)

    fun testTwoPrivateStepsRejectWithTheRegistrationLast() = assertAmbiguous(BLOCKS + STEP, REGISTERED)

    fun testTwoPrivateInvokersRejectWithTheRegistrationFirst() = assertAmbiguous(REGISTERED, BLOCKS + INVOKER)

    fun testTwoPrivateInvokersRejectWithTheRegistrationLast() = assertAmbiguous(BLOCKS + INVOKER, REGISTERED)

    private fun assertAmbiguous(alpha: String, beta: String): Unit = runBlocking {
        val fixture = privateFiles(alpha, beta)
        val failure = QueryCallbackEffectPackFailureDocument.RuleAmbiguous(rule)
        assertEquals(listOf("steps.step" to PacksCheckRuleBindingDocument.Rejected(failure)), checkedRules(fixture))
        assertEquals(failure, bindingFailure(fixture))
        assertEquals(failure, bindingFailure(fixture, named))
    }

    private fun privateFiles(alpha: String, beta: String) =
        prepare(listOf("a/Alpha.kt" to alpha, "b/Beta.kt" to beta), STEPS_PACK)
}

private const val STEPS_PACK = "steps-top-level.json"
private const val BLOCKS = "package steps\nprivate val blocks = mutableListOf<() -> Unit>()\n"
private const val STEP = "private fun step(block: () -> Unit) { blocks.add(block) }\n"
private const val INVOKER = "private fun run() { for (block in blocks) block() }\n"
private const val REGISTERED = BLOCKS + STEP + INVOKER + "fun target() = Unit\nfun register() { step { target() } }\n"
