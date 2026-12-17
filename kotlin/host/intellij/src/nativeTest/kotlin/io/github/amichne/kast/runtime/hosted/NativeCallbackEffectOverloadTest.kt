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
import io.github.amichne.kast.runtime.hosted.NativePackQuery.resourceBytes
import kotlinx.coroutines.runBlocking

/**
 * A pack selects erased value parameters and the extension receiver. Callbacks that differ only by a type argument,
 * such as `() -> Unit` and `() -> Int`, erase to the same classifier.
 */
internal class NativeCallbackEffectOverloadTest : NativeCallbackEffectPackFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testTheSixtyFifthDeclarationCanStillProveAmbiguity(): Unit = runBlocking {
        assertRejected(
            topLevel(TEXT + overloads(CANDIDATE_LIMIT - 1) + NUMBER),
            QueryCallbackEffectPackFailureDocument.RuleAmbiguous(rule()),
        )
    }

    fun testTheSixtyFifthDeclarationCanProveAmbiguityInReverseOrder(): Unit = runBlocking {
        assertRejected(
            topLevel(NUMBER + overloads(CANDIDATE_LIMIT - 1) + TEXT),
            QueryCallbackEffectPackFailureDocument.RuleAmbiguous(rule()),
        )
    }

    fun testOneMatchBeforeTheSixtySixthDeclarationCannotBind(): Unit = runBlocking {
        assertRejected(
            topLevel(TEXT + overloads(CANDIDATE_LIMIT) + NUMBER),
            QueryCallbackEffectPackFailureDocument.RuleCandidateLimit(rule()),
        )
    }

    fun testReversingReceiversDoesNotSelectADifferentMatch(): Unit = runBlocking {
        assertRejected(
            topLevel(NUMBER + overloads(CANDIDATE_LIMIT) + TEXT),
            QueryCallbackEffectPackFailureDocument.RuleCandidateLimit(rule()),
        )
    }

    fun testAUniqueMatchInTheOverflowSlotCannotBind(): Unit = runBlocking {
        assertRejected(
            topLevel(overloads(CANDIDATE_LIMIT) + TEXT),
            QueryCallbackEffectPackFailureDocument.RuleCandidateLimit(rule()),
        )
    }

    fun testAUniqueMatchAfterTheLimitIsNotUnresolved(): Unit = runBlocking {
        assertRejected(
            topLevel(overloads(CANDIDATE_LIMIT + 1) + TEXT),
            QueryCallbackEffectPackFailureDocument.RuleCandidateLimit(rule()),
        )
    }

    fun testAUniqueMatchAtTheLimitBinds(): Unit = runBlocking {
        assertBound(topLevel(overloads(CANDIDATE_LIMIT - 1) + TEXT))
    }

    fun testNoMatchAtTheLimitIsUnresolvedAfterExhaustion(): Unit = runBlocking {
        val source = "package mocking\n${overloads(CANDIDATE_LIMIT)}"
        val fixture = prepare(listOf("Mocking.kt" to source), TOP_LEVEL_PACK)
        assertRejected(fixture, QueryCallbackEffectPackFailureDocument.RuleUnresolved(rule()))
    }

    fun testWrongArityDoesNotSpendCandidateCapacity(): Unit = runBlocking {
        assertBound(topLevel(overloads(CANDIDATE_LIMIT + 1, ", other: Int") + TEXT))
    }

    fun testProofOfAmbiguitySurvivesALaterLimit(): Unit = runBlocking {
        assertRejected(
            topLevel(TEXT + NUMBER + overloads(CANDIDATE_LIMIT)),
            QueryCallbackEffectPackFailureDocument.RuleAmbiguous(rule()),
        )
    }

    fun testClassMembersAlsoRequireAnExhaustiveSearch(): Unit = runBlocking {
        val members =
            overloads(CANDIDATE_LIMIT + 1) +
                "fun every(block: () -> Unit) = java.util.Optional.empty<Unit>().orElseGet(block)"
        val fixture = prepare(listOf("Mocking.kt" to "package mocking\nobject Mocking {\n$members\n}"), "mocking.json")
        assertRejected(fixture, QueryCallbackEffectPackFailureDocument.RuleCandidateLimit(rule("mocking.json")))
    }

    private val pack = CallbackEffectPackIdDocument.parse("acme-mocking").traceRefined()
    private val named =
        QueryCallbackEffectPacksDocument.Named(CallbackEffectPackIdsDocument.parse(listOf(pack)).traceRefined())

    private fun rule(packFile: String = TOP_LEVEL_PACK) =
        QueryCallbackEffectRuleReferenceDocument(
            pack = pack,
            version = CallbackEffectPackVersionDocument.parse(1).traceRefined(),
            sha256 = CallbackEffectPackDigest.of(resourceBytes(packFile)),
            rule = CallbackEffectRuleIdDocument.parse("mocking.every").traceRefined(),
        )

    private suspend fun assertRejected(
        fixture: NativeScopedTraceFixture,
        failure: QueryCallbackEffectPackFailureDocument,
    ) {
        assertEquals(listOf("mocking.every" to PacksCheckRuleBindingDocument.Rejected(failure)), checkedRules(fixture))
        assertEquals(failure, bindingFailure(fixture))
        assertEquals(failure, bindingFailure(fixture, named))
    }

    private suspend fun assertBound(fixture: NativeScopedTraceFixture) {
        val bound = PacksCheckRuleBindingDocument.Bound(PacksCheckRuleOriginDocument.WORKSPACE)
        assertEquals(listOf("mocking.every" to bound), checkedRules(fixture))
        for (selection in listOf(QueryCallbackEffectPacksDocument.All, named)) {
            val completion = complete(fixture, packs = selection).question.completion
            assertEquals("mocking.every", completion.packs.values.single().rules.values.single().id.value)
        }
    }

    private fun topLevel(declarations: String) =
        prepare(
            listOf(
                "Targets.kt" to "package proof\nfun target() = Unit",
                "Mocking.kt" to "package mocking\n$declarations",
                "Caller.kt" to "package consumer\nimport mocking.every\nfun stubTarget() { every { proof.target() } }",
            ),
            TOP_LEVEL_PACK,
        )
}

private const val CANDIDATE_LIMIT = 64
private const val TOP_LEVEL_PACK = "mocking-ambiguous.json"
private const val TEXT = "fun every(block: () -> Unit) { java.util.Optional.empty<Unit>().orElseGet(block) }\n"
private const val NUMBER =
    "@JvmName(\"everyNumber\") fun every(block: () -> Int) { java.util.Optional.empty<Int>().orElseGet(block) }\n"

private fun overloads(count: Int, extraParameter: String = "") = buildString {
    repeat(count) { index ->
        appendLine("class P$index")
        appendLine("fun every(p: P$index$extraParameter) = Unit")
    }
}
