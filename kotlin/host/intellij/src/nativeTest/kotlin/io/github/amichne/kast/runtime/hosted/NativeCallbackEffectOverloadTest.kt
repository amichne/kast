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
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.resourceBytes
import kotlinx.coroutines.runBlocking

/**
 * A set selects erased value parameters and the extension receiver. Callbacks that differ only by a type argument, such
 * as `() -> Unit` and `() -> Int`, erase to the same classifier.
 */
internal class NativeCallbackEffectOverloadTest : NativeDeclaredEffectSetFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testTheSixtyFifthDeclarationCanStillProveAmbiguity(): Unit = runBlocking {
        assertRejected(
            topLevel(TEXT + overloads(CANDIDATE_LIMIT - 1) + NUMBER),
            QueryDeclaredEffectSetFailureDocument.RuleAmbiguous(rule()),
        )
    }

    fun testTheSixtyFifthDeclarationCanProveAmbiguityInReverseOrder(): Unit = runBlocking {
        assertRejected(
            topLevel(NUMBER + overloads(CANDIDATE_LIMIT - 1) + TEXT),
            QueryDeclaredEffectSetFailureDocument.RuleAmbiguous(rule()),
        )
    }

    fun testOneMatchBeforeTheSixtySixthDeclarationCannotBind(): Unit = runBlocking {
        assertRejected(
            topLevel(TEXT + overloads(CANDIDATE_LIMIT) + NUMBER),
            QueryDeclaredEffectSetFailureDocument.RuleCandidateLimit(rule()),
        )
    }

    fun testReversingReceiversDoesNotSelectADifferentMatch(): Unit = runBlocking {
        assertRejected(
            topLevel(NUMBER + overloads(CANDIDATE_LIMIT) + TEXT),
            QueryDeclaredEffectSetFailureDocument.RuleCandidateLimit(rule()),
        )
    }

    fun testAUniqueMatchInTheOverflowSlotCannotBind(): Unit = runBlocking {
        assertRejected(
            topLevel(overloads(CANDIDATE_LIMIT) + TEXT),
            QueryDeclaredEffectSetFailureDocument.RuleCandidateLimit(rule()),
        )
    }

    fun testAUniqueMatchAfterTheLimitIsNotUnresolved(): Unit = runBlocking {
        assertRejected(
            topLevel(overloads(CANDIDATE_LIMIT + 1) + TEXT),
            QueryDeclaredEffectSetFailureDocument.RuleCandidateLimit(rule()),
        )
    }

    fun testAUniqueMatchAtTheLimitBinds(): Unit = runBlocking {
        assertBound(topLevel(overloads(CANDIDATE_LIMIT - 1) + TEXT))
    }

    fun testNoMatchAtTheLimitIsUnresolvedAfterExhaustion(): Unit = runBlocking {
        val source = "package mocking\n${overloads(CANDIDATE_LIMIT)}"
        val fixture = prepare(listOf("Mocking.kt" to source), TOP_LEVEL_PACK)
        assertRejected(fixture, QueryDeclaredEffectSetFailureDocument.RuleUnresolved(rule()))
    }

    fun testWrongArityDoesNotSpendCandidateCapacity(): Unit = runBlocking {
        assertBound(topLevel(overloads(CANDIDATE_LIMIT + 1, ", other: Int") + TEXT))
    }

    fun testProofOfAmbiguitySurvivesALaterLimit(): Unit = runBlocking {
        assertRejected(
            topLevel(TEXT + NUMBER + overloads(CANDIDATE_LIMIT)),
            QueryDeclaredEffectSetFailureDocument.RuleAmbiguous(rule()),
        )
    }

    fun testClassMembersAlsoRequireAnExhaustiveSearch(): Unit = runBlocking {
        val members =
            overloads(CANDIDATE_LIMIT + 1) +
                "fun every(block: () -> Unit) = java.util.Optional.empty<Unit>().orElseGet(block)"
        val fixture = prepare(listOf("Mocking.kt" to "package mocking\nobject Mocking {\n$members\n}"), "mocking.json")
        assertRejected(fixture, QueryDeclaredEffectSetFailureDocument.RuleCandidateLimit(rule("mocking.json")))
    }

    private val set = DeclaredEffectSetIdDocument.parse("acme-mocking").traceRefined()
    private val named =
        QueryDeclaredEffectSetsDocument.Named(DeclaredEffectSetIdsDocument.parse(listOf(set)).traceRefined())

    private fun rule(effectSetFile: String = TOP_LEVEL_PACK) =
        QueryCallbackEffectRuleReferenceDocument(
            set = set,
            version = DeclaredEffectSetVersionDocument.parse(1).traceRefined(),
            sha256 = DeclaredEffectSetDigest.of(resourceBytes(effectSetFile)),
            rule = CallbackEffectRuleIdDocument.parse("mocking.every").traceRefined(),
        )

    private suspend fun assertRejected(
        fixture: NativeScopedTraceFixture,
        failure: QueryDeclaredEffectSetFailureDocument,
    ) {
        assertEquals(
            listOf("mocking.every" to DeclaredEffectsCheckRuleBindingDocument.Invalid(failure)),
            checkedRules(fixture),
        )
        assertEquals(failure, bindingFailure(fixture))
        assertEquals(failure, bindingFailure(fixture, named))
    }

    private suspend fun assertBound(fixture: NativeScopedTraceFixture) {
        val bound = DeclaredEffectsCheckRuleBindingDocument.Applies(DeclaredEffectsCheckRuleOriginDocument.WORKSPACE)
        assertEquals(listOf("mocking.every" to bound), checkedRules(fixture))
        for (selection in listOf(QueryDeclaredEffectSetsDocument.All, named)) {
            val completion = complete(fixture, sets = selection).question.proofModel
            assertEquals("mocking.every", completion.declaredEffectSets.values.single().rules.values.single().id.value)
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
