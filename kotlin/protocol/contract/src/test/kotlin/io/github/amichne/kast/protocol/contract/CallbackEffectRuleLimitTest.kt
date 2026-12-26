package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.ScriptedFiles
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.bounded
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.bytes
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.invokedBy
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.manifest
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.name
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.named
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.path
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.refined
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.ruleId
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.set
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.simple
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.withFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class CallbackEffectRuleLimitTest {
    private val file = path("steps.json")

    @Test
    fun `exactly 1000 rules are admitted in file order`() {
        val loaded = inventory(rules(1_000)) as DeclaredEffectSetLoad.Admitted
        assertEquals(List(1_000) { "rule-$it" }, loaded.set.document.rules.values.map { it.id.value })
    }

    @Test
    fun `1001 rules reject the file and project the same reason for sets check and query`() {
        val rejected = inventory(rules(1_001)) as DeclaredEffectSetLoad.Rejected
        assertEquals(DeclaredEffectSetFailure.TooManyRules(file), rejected.failure)
        val check = DeclaredEffectsCheckSetDocument.rejected(rejected) as DeclaredEffectsCheckSetDocument.Rejected
        val query =
            QueryRunRejection.DeclaredEffectSetRejected(QueryDeclaredEffectSetFailureDocument.from(rejected.failure))
        assertEquals(
            QueryDeclaredEffectSetFailureDocument.TooManyRules(refined(ProtocolText.parse(file.value))),
            check.failure,
        )
        assertEquals(check.failure, query.cause)
        assertEquals(ReadRecoveryAction.CORRECT_REQUEST, query.recoveryAction())
    }

    @Test
    fun `a set over the rule limit still blocks a named selection of a healthy set`() {
        val files = ScriptedFiles(bytes(manifest(listOf("*.json"))), withFlow(file.value to rules(1_001)))
        assertEquals(
            Refinement.Rejected(DeclaredEffectSetFailure.TooManyRules(file)),
            DeclaredEffectSetIngress.load(files, named("acme-flow")),
        )
    }

    @Test
    fun `a syntax error remains malformed even with 1001 rules`() {
        val input = rules(1_001)
        val rejected = inventory(input.copyOf(input.size - 1)) as DeclaredEffectSetLoad.Rejected
        assertEquals(
            DeclaredEffectSetFailure.MalformedDocument(CallbackEffectDocumentSource.EffectSet(file)),
            rejected.failure,
        )
    }

    @Test
    fun `a second rules key cannot hide the first rejected list`() {
        val second = rules(1).decodeToString().substringAfter("\"rules\":")
        val invalid = rules(1_001).decodeToString().dropLast(1) + ",\"rules\":" + second
        val rejected = inventory(invalid.encodeToByteArray()) as DeclaredEffectSetLoad.Rejected
        assertEquals(
            DeclaredEffectSetFailure.MalformedDocument(CallbackEffectDocumentSource.EffectSet(file)),
            rejected.failure,
        )
    }

    @Test
    fun `a callable with too many parameters remains malformed`() {
        val rule = invokedBy("example")
        val callable = rule.callable.copy(parameters = bounded(List(256) { name("kotlin.String") }))
        val input = bytes(set(rules = listOf(rule.copy(callable = callable))))
        val rejected = inventory(input) as DeclaredEffectSetLoad.Rejected
        assertEquals(
            DeclaredEffectSetFailure.MalformedDocument(CallbackEffectDocumentSource.EffectSet(file)),
            rejected.failure,
        )
    }

    @Test
    fun `the byte ceiling takes precedence over an excess rule count`() {
        val oversized = rules(1_001).decodeToString().padEnd(1_048_577).encodeToByteArray()
        assertEquals(
            Refinement.Rejected(DeclaredEffectSetFailure.Oversized(CallbackEffectDocumentSource.EffectSet(file))),
            DeclaredEffectSetIngress.admitSet(file, oversized),
        )
    }

    @Test
    fun `a rule limit diagnostic cannot claim another collection, maximum or hint`() {
        val serializer = QueryDeclaredEffectSetFailureDocument.serializer()
        val failure = QueryDeclaredEffectSetFailureDocument.TooManyRules(refined(ProtocolText.parse(file.value)))
        val valid = Json.encodeToString(serializer, failure)
        for (invalid in
            listOf(
                valid.replace("\"RULES\"", "\"PARAMETERS\""),
                valid.replace("1000", "1001"),
                valid.replace("Split", "Drop"),
            )) {
            assertThrows<IllegalArgumentException> {
                val _ = Json.decodeFromString(serializer, invalid)
            }
        }
    }

    private fun inventory(input: ByteArray): DeclaredEffectSetLoad {
        assertTrue(input.size < MAX_CALLBACK_EFFECT_DOCUMENT_BYTES)
        val files = ScriptedFiles(bytes(manifest(listOf(file.value))), mapOf(file.value to input))
        return refined(DeclaredEffectSetIngress.inventory(files)).single()
    }

    /** A set author can write more rules than the bounded protocol fixture can represent. */
    @Serializable
    private data class ExternalEffectSet(
        val format: CallbackEffectFormatDocument,
        val set: DeclaredEffectSetIdentityDocument,
        val rules: List<CallbackEffectRuleDocument>,
    )

    private fun rules(count: Int): ByteArray {
        val template = invokedBy("template")
        val rules =
            List(count) {
                template.copy(id = ruleId("rule-$it"), callable = template.callable.copy(name = simple("missing$it")))
            }
        val input = ExternalEffectSet(CallbackEffectFormatDocument.Current, set().set, rules)
        return Json.encodeToString(ExternalEffectSet.serializer(), input).toByteArray()
    }
}
