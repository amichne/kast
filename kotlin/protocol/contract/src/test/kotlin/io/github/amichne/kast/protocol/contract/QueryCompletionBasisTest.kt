package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class QueryCompletionBasisTest {
    @Test
    fun `a static completion encodes exactly as before sets existed`() {
        assertEquals(
            expected("/query-completion-static.expected.json"),
            Json.encodeToJsonElement(QueryProofModelDocument.serializer(), QueryProofModelDocument()),
        )
        assertEquals(QueryProofModelDocument(), QueryProofModelDocument.declaredEffects(emptyList()))
    }

    @Test
    fun `a declared-effects completion names each applied set, sorted, with its digest and rules`() {
        val completion =
            QueryProofModelDocument.declaredEffects(
                listOf(
                    applied("acme-mocking", 1, "2", emptyList()),
                    applied("acme-flow", 2, "1", listOf("flow.sequential", "flow.run")),
                )
            )
        assertEquals(
            expected("/query-completion-declared-effects.expected.json"),
            Json.encodeToJsonElement(QueryProofModelDocument.serializer(), completion),
        )
    }

    @Test
    fun `a consuming stage inherits the union of the bases it reads`() {
        val left = QueryProofModelDocument.declaredEffects(listOf(applied("acme-flow", 2, "1", listOf("flow.run"))))
        val right =
            QueryProofModelDocument.declaredEffects(
                listOf(
                    applied("acme-flow", 2, "1", listOf("flow.sequential")),
                    applied("acme-mocking", 1, "2", emptyList()),
                )
            )
        val union = left.union(right)
        assertEquals(QueryStaticModelDocument.COMPILER_RESOLVED_DECLARED_EFFECTS_V1, union.id)
        assertEquals(
            listOf("acme-flow" to listOf("flow.run", "flow.sequential"), "acme-mocking" to emptyList()),
            union.declaredEffectSets.values.map { set -> set.id.value to set.rules.values.map { it.id.value } },
        )
        assertEquals(left, left.union(QueryProofModelDocument()))
        assertEquals(QueryProofModelDocument(), QueryProofModelDocument().union(QueryProofModelDocument()))
    }

    @Test
    fun `two versions of one set stay distinct in a union`() {
        val union =
            QueryProofModelDocument.declaredEffects(
                listOf(applied("acme-flow", 1, "1", emptyList()), applied("acme-flow", 2, "3", emptyList()))
            )
        assertEquals(listOf(1, 2), union.declaredEffectSets.values.map { it.version.value })
    }

    @Test
    fun `a static model cannot carry sets and a declared model cannot omit them`() {
        assertThrows<IllegalArgumentException> {
            val _ = QueryProofModelDocument(id = QueryStaticModelDocument.COMPILER_RESOLVED_DECLARED_EFFECTS_V1)
        }
        assertThrows<IllegalArgumentException> {
            val _ =
                QueryProofModelDocument(declaredEffectSets = bounded(listOf(applied("acme-flow", 1, "1", emptyList()))))
        }
    }

    @Test
    fun `every set failure projects to its own variant naming the file, pattern, set, or rule`() {
        val a = refined(DeclaredEffectSetPath.parse("kast/effects/a.json"))
        val b = refined(DeclaredEffectSetPath.parse("kast/effects/b.json"))
        val acme = refined(DeclaredEffectSetIdDocument.parse("acme"))
        fun pattern(raw: String) = refined(DeclaredEffectSetPatternDocument.parse(raw))
        val failures =
            listOf(
                DeclaredEffectSetFailure.ManifestMissing,
                DeclaredEffectSetFailure.LegacyManifest,
                DeclaredEffectSetFailure.Unreadable(CallbackEffectDocumentSource.Manifest),
                DeclaredEffectSetFailure.Oversized(CallbackEffectDocumentSource.EffectSet(a)),
                DeclaredEffectSetFailure.TooManyRules(a),
                DeclaredEffectSetFailure.MalformedDocument(CallbackEffectDocumentSource.EffectSet(a)),
                DeclaredEffectSetFailure.UnknownFormat(CallbackEffectDocumentSource.Manifest),
                DeclaredEffectSetFailure.RetiredFormat(CallbackEffectDocumentSource.Manifest),
                DeclaredEffectSetFailure.RetiredFormat(CallbackEffectDocumentSource.EffectSet(a)),
                DeclaredEffectSetFailure.InvalidPattern(pattern("kast/**")),
                DeclaredEffectSetFailure.OutsideWorkspace(pattern("../effects/*.json")),
                DeclaredEffectSetFailure.UnmatchedPattern(pattern("kast/effects/*.json")),
                DeclaredEffectSetFailure.PatternUnreadable(pattern("kast/effects/*.json")),
                DeclaredEffectSetFailure.TooManySets,
                DeclaredEffectSetFailure.DuplicateSetId(acme, a, b),
                DeclaredEffectSetFailure.DuplicateRuleId(acme, refined(CallbackEffectRuleIdDocument.parse("every"))),
                DeclaredEffectSetFailure.UnknownSetId(refined(DeclaredEffectSetIdDocument.parse("missing"))),
            )
        assertEquals(
            expected("/query-declared-effect-set-failures.expected.json"),
            Json.encodeToJsonElement(
                kotlinx.serialization.builtins.ListSerializer(QueryDeclaredEffectSetFailureDocument.serializer()),
                failures.map(QueryDeclaredEffectSetFailureDocument::from),
            ),
        )
    }

    @Test
    fun `every rule binding failure names the exact set rule it concerns`() {
        val first = ruleReference("steps.run")
        val second = ruleReference("steps.again")
        assertEquals(
            expected("/query-callback-effect-rule-failures.expected.json"),
            Json.encodeToJsonElement(
                kotlinx.serialization.builtins.ListSerializer(QueryDeclaredEffectSetFailureDocument.serializer()),
                listOf(
                    QueryDeclaredEffectSetFailureDocument.RuleUnresolved(first),
                    QueryDeclaredEffectSetFailureDocument.RuleAmbiguous(first),
                    QueryDeclaredEffectSetFailureDocument.RuleCandidateLimit(first),
                    QueryDeclaredEffectSetFailureDocument.RuleParameterOutOfRange(first),
                    QueryDeclaredEffectSetFailureDocument.RuleTargetDuplicate(first, second),
                    QueryDeclaredEffectSetFailureDocument.RuleBindingUnavailable,
                ),
            ),
        )
    }

    @Test
    fun `a bounded candidate search rejects the rule without requesting a retry of the same read`() {
        val failure = QueryDeclaredEffectSetFailureDocument.RuleCandidateLimit(ruleReference("steps.run"))
        val rejection = QueryRunRejection.DeclaredEffectSetRejected(failure)
        assertEquals(ReadRecoveryAction.CORRECT_REQUEST, rejection.recoveryAction())
    }

    @Test
    fun `an answer names each rule its evidence used once, under the set that declared it`() {
        val basis = QueryProofModelDocument.declaredEffects(listOf(applied("acme-flow", 2, "1", emptyList())))
        val run =
            QueryCallbackEffectRuleUseDocument(ruleReference("flow.run", "acme-flow", 2, "1"), appliedRule("flow.run"))
        val sequential =
            QueryCallbackEffectRuleUseDocument(
                ruleReference("flow.sequential", "acme-flow", 2, "1"),
                appliedRule("flow.sequential"),
            )
        assertEquals(
            QueryProofModelDocument.declaredEffects(
                listOf(applied("acme-flow", 2, "1", listOf("flow.run", "flow.sequential")))
            ),
            basis.withCallbackEvidence(
                QueryCallbackEvidenceDocument(
                    weakest(CallbackEvidenceClassDocument.DECLARED_RULE),
                    listOf(sequential, run, run),
                )
            ),
        )
        val unused = QueryCallbackEvidenceDocument(WeakestCallbackEvidenceDocument.Unused, emptyList())
        assertEquals(basis, basis.withCallbackEvidence(unused))
    }

    @Test
    fun `a static answer that rests on an asserted contract says so and names no set`() {
        val asserted =
            QueryProofModelDocument()
                .withCallbackEvidence(
                    QueryCallbackEvidenceDocument(
                        weakest(CallbackEvidenceClassDocument.ASSERTED_CONTRACT),
                        emptyList(),
                    )
                )
        val encoded = Json.encodeToJsonElement(QueryProofModelDocument.serializer(), asserted)
        assertEquals(expected("/query-completion-asserted-contract.expected.json"), encoded)
        assertEquals(asserted, Json.decodeFromJsonElement(QueryProofModelDocument.serializer(), encoded))
    }

    @Test
    fun `a union is as weak as its weakest operand, in each order`() {
        val answers =
            listOf(QueryProofModelDocument()) +
                CallbackEvidenceClassDocument.entries.map { evidence ->
                    if (evidence == CallbackEvidenceClassDocument.DECLARED_RULE)
                        QueryProofModelDocument.declaredEffects(
                            listOf(applied("acme-flow", 2, "1", listOf("flow.run")))
                        )
                    else QueryProofModelDocument(weakestCallbackEvidence = weakest(evidence))
                }
        for ((left, stronger) in answers.withIndex()) {
            for (weaker in answers.drop(left)) {
                assertEquals(weaker.weakestCallbackEvidence, stronger.union(weaker).weakestCallbackEvidence)
                assertEquals(weaker.weakestCallbackEvidence, weaker.union(stronger).weakestCallbackEvidence)
            }
        }
    }

    @Test
    fun `a proof model cannot state a declared rule without the rule, or a rule as stronger evidence`() {
        assertThrows<IllegalArgumentException> {
            val _ =
                QueryProofModelDocument(weakestCallbackEvidence = weakest(CallbackEvidenceClassDocument.DECLARED_RULE))
        }
        val declared = QueryProofModelDocument.declaredEffects(listOf(applied("acme-flow", 2, "1", listOf("flow.run"))))
        assertThrows<IllegalArgumentException> {
            val _ = declared.copy(weakestCallbackEvidence = weakest(CallbackEvidenceClassDocument.ASSERTED_CONTRACT))
        }
    }

    private fun weakest(evidence: CallbackEvidenceClassDocument) = WeakestCallbackEvidenceDocument.Weakest(evidence)

    @Test
    fun `a named set selection decodes sorted and refuses an empty or repeated list`() {
        val decoded = selection("named.json")
        assertEquals(listOf("a", "b"), (decoded.selection() as DeclaredEffectSetSelection.Named).ids.map { it.value })
        assertEquals(DeclaredEffectSetSelection.All, selection("all.json").selection())
        assertThrows<SerializationException> {
            val _ = selection("named-empty.json")
        }
        assertThrows<SerializationException> {
            val _ = selection("named-repeated.json")
        }
    }
}

private fun applied(id: String, version: Int, digit: String, rules: List<String>) =
    QueryAppliedDeclaredEffectSetDocument(
        id = refined(DeclaredEffectSetIdDocument.parse(id)),
        version = refined(DeclaredEffectSetVersionDocument.parse(version)),
        sha256 = refined(DeclaredEffectSetDigest.parse(digit.repeat(64))),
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

private fun ruleReference(rule: String, set: String = "acme-steps", version: Int = 1, digit: String = "c") =
    QueryCallbackEffectRuleReferenceDocument(
        set = refined(DeclaredEffectSetIdDocument.parse(set)),
        version = refined(DeclaredEffectSetVersionDocument.parse(version)),
        sha256 = refined(DeclaredEffectSetDigest.parse(digit.repeat(64))),
        rule = refined(CallbackEffectRuleIdDocument.parse(rule)),
    )

private fun selection(name: String) =
    Json.decodeFromString(
        QueryDeclaredEffectSetsDocument.serializer(),
        checkNotNull(QueryCompletionBasisTest::class.java.getResource("/declared-effect-set-selection/$name"))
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
