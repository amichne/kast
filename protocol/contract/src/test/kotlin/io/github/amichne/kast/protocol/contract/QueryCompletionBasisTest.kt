package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class QueryCompletionBasisTest {
    @Test
    fun `a static completion encodes exactly as before packs existed`() {
        assertEquals(
            expected("/query-completion-static.expected.json"),
            Json.encodeToJsonElement(QueryCompletionDocument.serializer(), QueryCompletionDocument()),
        )
        assertEquals(QueryCompletionDocument(), QueryCompletionDocument.declaredEffects(emptyList()))
    }

    @Test
    fun `a declared-effects completion names each applied pack, sorted, with its digest and rules`() {
        val completion =
            QueryCompletionDocument.declaredEffects(
                listOf(
                    applied("acme-mocking", 1, "2", emptyList()),
                    applied("acme-flow", 2, "1", listOf("flow.sequential", "flow.run")),
                )
            )
        assertEquals(
            expected("/query-completion-declared-effects.expected.json"),
            Json.encodeToJsonElement(QueryCompletionDocument.serializer(), completion),
        )
    }

    @Test
    fun `a consuming stage inherits the union of the bases it reads`() {
        val left = QueryCompletionDocument.declaredEffects(listOf(applied("acme-flow", 2, "1", listOf("flow.run"))))
        val right =
            QueryCompletionDocument.declaredEffects(
                listOf(
                    applied("acme-flow", 2, "1", listOf("flow.sequential")),
                    applied("acme-mocking", 1, "2", emptyList()),
                )
            )
        val union = left.union(right)
        assertEquals(QueryStaticModelDocument.COMPILER_RESOLVED_DECLARED_EFFECTS_V1, union.model)
        assertEquals(
            listOf("acme-flow" to listOf("flow.run", "flow.sequential"), "acme-mocking" to emptyList()),
            union.packs.values.map { pack -> pack.id.value to pack.rules.values.map { it.id.value } },
        )
        assertEquals(left, left.union(QueryCompletionDocument()))
        assertEquals(QueryCompletionDocument(), QueryCompletionDocument().union(QueryCompletionDocument()))
    }

    @Test
    fun `two versions of one pack stay distinct in a union`() {
        val union =
            QueryCompletionDocument.declaredEffects(
                listOf(applied("acme-flow", 1, "1", emptyList()), applied("acme-flow", 2, "3", emptyList()))
            )
        assertEquals(listOf(1, 2), union.packs.values.map { it.version.value })
    }

    @Test
    fun `a static model cannot carry packs and a declared model cannot omit them`() {
        assertThrows<IllegalArgumentException> {
            QueryCompletionDocument(model = QueryStaticModelDocument.COMPILER_RESOLVED_DECLARED_EFFECTS_V1)
        }
        assertThrows<IllegalArgumentException> {
            QueryCompletionDocument(packs = bounded(listOf(applied("acme-flow", 1, "1", emptyList()))))
        }
    }

    @Test
    fun `every pack failure projects to its own variant naming the file, pattern, pack, or rule`() {
        val a = refined(CallbackEffectPackPath.parse("kast/packs/a.json"))
        val b = refined(CallbackEffectPackPath.parse("kast/packs/b.json"))
        val acme = refined(CallbackEffectPackIdDocument.parse("acme"))
        fun pattern(raw: String) = refined(CallbackEffectPackPatternDocument.parse(raw))
        val failures =
            listOf(
                CallbackEffectPackFailure.ManifestMissing,
                CallbackEffectPackFailure.Unreadable(CallbackEffectDocumentSource.Manifest),
                CallbackEffectPackFailure.Oversized(CallbackEffectDocumentSource.Pack(a)),
                CallbackEffectPackFailure.TooManyRules(a),
                CallbackEffectPackFailure.MalformedDocument(CallbackEffectDocumentSource.Pack(a)),
                CallbackEffectPackFailure.UnknownFormat(CallbackEffectDocumentSource.Manifest),
                CallbackEffectPackFailure.InvalidPattern(pattern("kast/**")),
                CallbackEffectPackFailure.OutsideWorkspace(pattern("../packs/*.json")),
                CallbackEffectPackFailure.UnmatchedPattern(pattern("kast/packs/*.json")),
                CallbackEffectPackFailure.PatternUnreadable(pattern("kast/packs/*.json")),
                CallbackEffectPackFailure.TooManyPacks,
                CallbackEffectPackFailure.DuplicatePackId(acme, a, b),
                CallbackEffectPackFailure.DuplicateRuleId(acme, refined(CallbackEffectRuleIdDocument.parse("every"))),
                CallbackEffectPackFailure.UnknownPackId(refined(CallbackEffectPackIdDocument.parse("missing"))),
            )
        assertEquals(
            expected("/query-callback-effect-pack-failures.expected.json"),
            Json.encodeToJsonElement(
                kotlinx.serialization.builtins.ListSerializer(QueryCallbackEffectPackFailureDocument.serializer()),
                failures.map(QueryCallbackEffectPackFailureDocument::from),
            ),
        )
    }

    @Test
    fun `every rule binding failure names the exact pack rule it concerns`() {
        val first = ruleReference("steps.run")
        val second = ruleReference("steps.again")
        assertEquals(
            expected("/query-callback-effect-rule-failures.expected.json"),
            Json.encodeToJsonElement(
                kotlinx.serialization.builtins.ListSerializer(QueryCallbackEffectPackFailureDocument.serializer()),
                listOf(
                    QueryCallbackEffectPackFailureDocument.RuleUnresolved(first),
                    QueryCallbackEffectPackFailureDocument.RuleAmbiguous(first),
                    QueryCallbackEffectPackFailureDocument.RuleCandidateLimit(first),
                    QueryCallbackEffectPackFailureDocument.RuleParameterOutOfRange(first),
                    QueryCallbackEffectPackFailureDocument.RuleTargetDuplicate(first, second),
                    QueryCallbackEffectPackFailureDocument.RuleBindingUnavailable,
                ),
            ),
        )
    }

    @Test
    fun `a bounded candidate search rejects the rule without requesting a retry of the same read`() {
        val failure = QueryCallbackEffectPackFailureDocument.RuleCandidateLimit(ruleReference("steps.run"))
        val rejection = QueryRunRejection.CallbackEffectPackRejected(failure)
        assertEquals(ReadRecoveryAction.CORRECT_REQUEST, rejection.recoveryAction())
    }

    @Test
    fun `an answer names each rule its evidence used once, under the pack that declared it`() {
        val basis = QueryCompletionDocument.declaredEffects(listOf(applied("acme-flow", 2, "1", emptyList())))
        val run =
            QueryCallbackEffectRuleUseDocument(ruleReference("flow.run", "acme-flow", 2, "1"), appliedRule("flow.run"))
        val sequential =
            QueryCallbackEffectRuleUseDocument(
                ruleReference("flow.sequential", "acme-flow", 2, "1"),
                appliedRule("flow.sequential"),
            )
        assertEquals(
            QueryCompletionDocument.declaredEffects(
                listOf(applied("acme-flow", 2, "1", listOf("flow.run", "flow.sequential")))
            ),
            basis.withRuleUses(listOf(sequential, run, run)),
        )
        assertEquals(basis, basis.withRuleUses(emptyList()))
    }

    @Test
    fun `a named pack selection decodes sorted and refuses an empty or repeated list`() {
        val decoded = selection("named.json")
        assertEquals(listOf("a", "b"), (decoded.selection() as CallbackEffectPackSelection.Named).ids.map { it.value })
        assertEquals(CallbackEffectPackSelection.All, selection("all.json").selection())
        assertThrows<SerializationException> { selection("named-empty.json") }
        assertThrows<SerializationException> { selection("named-repeated.json") }
    }
}

private fun applied(id: String, version: Int, digit: String, rules: List<String>) =
    QueryAppliedCallbackEffectPackDocument(
        id = refined(CallbackEffectPackIdDocument.parse(id)),
        version = refined(CallbackEffectPackVersionDocument.parse(version)),
        sha256 = refined(CallbackEffectPackDigest.parse(digit.repeat(64))),
        rules = bounded(rules.map(::appliedRule)),
    )

/** `flow.run` binds a library declaration; every other rule binds a workspace declaration. */
private fun appliedRule(id: String) =
    QueryAppliedCallbackEffectRuleDocument(
        id = refined(CallbackEffectRuleIdDocument.parse(id)),
        declaration = refined(ProtocolText.parse("acme.$id")),
        origin =
            when (id) {
                "flow.run" ->
                    QueryAppliedCallbackEffectOriginDocument.Library(
                        refined(ProtocolText.parse("jar:///acme-flow.jar"))
                    )
                else -> QueryAppliedCallbackEffectOriginDocument.Workspace
            },
    )

private fun ruleReference(rule: String, pack: String = "acme-steps", version: Int = 1, digit: String = "c") =
    QueryCallbackEffectRuleReferenceDocument(
        pack = refined(CallbackEffectPackIdDocument.parse(pack)),
        version = refined(CallbackEffectPackVersionDocument.parse(version)),
        sha256 = refined(CallbackEffectPackDigest.parse(digit.repeat(64))),
        rule = refined(CallbackEffectRuleIdDocument.parse(rule)),
    )

private fun selection(name: String) =
    Json.decodeFromString(
        QueryCallbackEffectPacksDocument.serializer(),
        checkNotNull(QueryCompletionBasisTest::class.java.getResource("/callback-effect-pack-selection/$name"))
            .readText(),
    )

private fun expected(resource: String) =
    Json.parseToJsonElement(checkNotNull(QueryCompletionBasisTest::class.java.getResource(resource)).readText())

private fun <Value> bounded(values: List<Value>) = refined(BoundedProtocolList.create(values))

private fun <Value> refined(refinement: Refinement<Value, *>): Value =
    when (refinement) {
        is Refinement.Refined -> refinement.value
        is Refinement.Rejected -> error("Fixture rejected: ${refinement.failure}")
    }
