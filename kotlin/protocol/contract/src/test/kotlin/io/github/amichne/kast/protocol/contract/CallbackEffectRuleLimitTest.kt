package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFixtures.ScriptedFiles
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFixtures.bounded
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFixtures.bytes
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFixtures.invokedBy
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFixtures.manifest
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFixtures.name
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFixtures.named
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFixtures.pack
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFixtures.path
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFixtures.refined
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFixtures.ruleId
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFixtures.simple
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFixtures.withFlow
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
        val loaded = inventory(rules(1_000)) as CallbackEffectPackLoad.Admitted
        assertEquals(List(1_000) { "rule-$it" }, loaded.pack.document.callbacks.values.map { it.id.value })
    }

    @Test
    fun `1001 rules reject the file and project the same reason for packs check and query`() {
        val rejected = inventory(rules(1_001)) as CallbackEffectPackLoad.Rejected
        assertEquals(CallbackEffectPackFailure.TooManyRules(file), rejected.failure)
        val check = PacksCheckPackDocument.rejected(rejected) as PacksCheckPackDocument.Rejected
        val query =
            QueryRunRejection.CallbackEffectPackRejected(QueryCallbackEffectPackFailureDocument.from(rejected.failure))
        assertEquals(
            QueryCallbackEffectPackFailureDocument.TooManyRules(refined(ProtocolText.parse(file.value))),
            check.failure,
        )
        assertEquals(check.failure, query.cause)
        assertEquals(ReadRecoveryAction.CORRECT_REQUEST, query.recoveryAction())
    }

    @Test
    fun `a pack over the rule limit still blocks a named selection of a healthy pack`() {
        val files = ScriptedFiles(bytes(manifest(listOf("*.json"))), withFlow(file.value to rules(1_001)))
        assertEquals(
            Refinement.Rejected(CallbackEffectPackFailure.TooManyRules(file)),
            CallbackEffectPackIngress.load(files, named("acme-flow")),
        )
    }

    @Test
    fun `a syntax error remains malformed even with 1001 rules`() {
        val input = rules(1_001)
        val rejected = inventory(input.copyOf(input.size - 1)) as CallbackEffectPackLoad.Rejected
        assertEquals(
            CallbackEffectPackFailure.MalformedDocument(CallbackEffectDocumentSource.Pack(file)),
            rejected.failure,
        )
    }

    @Test
    fun `a second callbacks key cannot hide the first rejected list`() {
        val second = rules(1).decodeToString().substringAfter("\"callbacks\":")
        val invalid = rules(1_001).decodeToString().dropLast(1) + ",\"callbacks\":" + second
        val rejected = inventory(invalid.encodeToByteArray()) as CallbackEffectPackLoad.Rejected
        assertEquals(
            CallbackEffectPackFailure.MalformedDocument(CallbackEffectDocumentSource.Pack(file)),
            rejected.failure,
        )
    }

    @Test
    fun `a callable with too many parameters remains malformed`() {
        val rule = invokedBy("example")
        val callable = rule.callable.copy(parameters = bounded(List(256) { name("kotlin.String") }))
        val input = bytes(pack(rules = listOf(rule.copy(callable = callable))))
        val rejected = inventory(input) as CallbackEffectPackLoad.Rejected
        assertEquals(
            CallbackEffectPackFailure.MalformedDocument(CallbackEffectDocumentSource.Pack(file)),
            rejected.failure,
        )
    }

    @Test
    fun `the byte ceiling takes precedence over an excess rule count`() {
        val oversized = rules(1_001).decodeToString().padEnd(1_048_577).encodeToByteArray()
        assertEquals(
            Refinement.Rejected(CallbackEffectPackFailure.Oversized(CallbackEffectDocumentSource.Pack(file))),
            CallbackEffectPackIngress.admitPack(file, oversized),
        )
    }

    @Test
    fun `a rule limit diagnostic cannot claim another collection, maximum or hint`() {
        val serializer = QueryCallbackEffectPackFailureDocument.serializer()
        val failure = QueryCallbackEffectPackFailureDocument.TooManyRules(refined(ProtocolText.parse(file.value)))
        val valid = Json.encodeToString(serializer, failure)
        for (invalid in
            listOf(
                valid.replace("callbacks", "parameters"),
                valid.replace("1000", "1001"),
                valid.replace("Split", "Drop"),
            )) {
            assertThrows<IllegalArgumentException> { Json.decodeFromString(serializer, invalid) }
        }
    }

    private fun inventory(input: ByteArray): CallbackEffectPackLoad {
        assertTrue(input.size < MAX_CALLBACK_EFFECT_DOCUMENT_BYTES)
        val files = ScriptedFiles(bytes(manifest(listOf(file.value))), mapOf(file.value to input))
        return refined(CallbackEffectPackIngress.inventory(files)).single()
    }

    /** A pack author can write more rules than the bounded protocol fixture can represent. */
    @Serializable
    private data class ExternalPack(
        val format: CallbackEffectFormatDocument,
        val pack: CallbackEffectPackIdentityDocument,
        val callbacks: List<CallbackEffectRuleDocument>,
    )

    private fun rules(count: Int): ByteArray {
        val template = invokedBy("template")
        val callbacks =
            List(count) {
                template.copy(id = ruleId("rule-$it"), callable = template.callable.copy(name = simple("missing$it")))
            }
        val input = ExternalPack(CallbackEffectFormatDocument.Current, pack().pack, callbacks)
        return Json.encodeToString(ExternalPack.serializer(), input).toByteArray()
    }
}
