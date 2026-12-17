package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.module.JavaModuleType
import io.github.amichne.kast.protocol.contract.CallbackEffectRuleIdDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetDigest
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetIdDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetIdsDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetVersionDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleOriginDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetFailureDocument
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetsDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.RelationCallerAttributionDocument
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.resourceBytes
import io.github.amichne.kast.runtime.hosted.NativeScopedTraceFixture.Companion.SOURCE_DIRECTORY
import kotlinx.coroutines.runBlocking

/** A package-qualified rule cannot choose between file-private functions with identical signatures. */
internal class NativeCallbackEffectPrivateDeclarationTest : NativeDeclaredEffectSetFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    private val set = DeclaredEffectSetIdDocument.parse("acme-steps").traceRefined()
    private val named =
        QueryDeclaredEffectSetsDocument.Named(DeclaredEffectSetIdsDocument.parse(listOf(set)).traceRefined())
    private val rule =
        QueryCallbackEffectRuleReferenceDocument(
            set = set,
            version = DeclaredEffectSetVersionDocument.parse(1).traceRefined(),
            sha256 = DeclaredEffectSetDigest.of(resourceBytes(STEPS_PACK)),
            rule = CallbackEffectRuleIdDocument.parse("steps.step").traceRefined(),
        )

    fun testOnePrivateStepAndInvokerBind(): Unit = runBlocking {
        val fixture = privateFiles(REGISTERED, "package steps")
        val bound = DeclaredEffectsCheckRuleBindingDocument.Applies(DeclaredEffectsCheckRuleOriginDocument.WORKSPACE)
        assertEquals(listOf("steps.step" to bound), checkedRules(fixture))
        val root = fixture.workspacePath()
        for (selection in listOf(QueryDeclaredEffectSetsDocument.All, named)) {
            val row = complete(fixture, sets = selection).items.values.single() as QueryResultItemDocument.ExactSymbol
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
        val failure = QueryDeclaredEffectSetFailureDocument.RuleAmbiguous(rule)
        assertEquals(
            listOf("steps.step" to DeclaredEffectsCheckRuleBindingDocument.Invalid(failure)),
            checkedRules(fixture),
        )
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
