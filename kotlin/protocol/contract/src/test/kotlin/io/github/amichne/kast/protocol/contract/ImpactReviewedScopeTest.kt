package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ImpactReviewedScopeTest {
    @Test
    fun `reviewed return rejects missing invocation mismatched owner artifact and overload`() {
        val f = ImpactReviewedScopeFixture()
        val changed = changedBindings(f)
        for (binding in changed) {
            assertFalse(binding.admits(binding.enclosing), binding.toString())
            assertFalse(
                f.transfer
                    .copy(
                        binding =
                            ImpactReviewedValueRelationshipDocument.fromBinding(
                                binding,
                                ImpactReviewedValueSemanticsDocument.CONDITIONAL_CALLBACK_RESULT_TO_CALL_RESULT,
                            )
                    )
                    .admitsEvidence()
            )
        }
        for (source in
            listOf(
                f.source.copy(executionOwner = ImpactExecutionOwnerDocument.ReviewedCallback(f.binding)),
                f.source.copy(range = f.range(10, 20)),
                f.source.copy(role = ImpactValueRoleDocument.ExpressionResult),
            )) assertFalse(f.transfer.copy(source = source).admitsEvidence())
        assertFalse(f.transfer.copy(target = f.target.copy(valuePath = EmptyImpactValuePath)).admitsEvidence())
        assertTrue(f.transfer.admitsEvidence())
    }

    @Test
    fun `let return encodes separate invocation and return authority with exact source spans`() {
        val f = ImpactReviewedScopeFixture()
        assertTrue(f.transfer.admitsEvidence())
        val encoded = Json.encodeToString(f.transfer)
        val transfer = Json.parseToJsonElement(encoded).jsonObject
        val relationship = transfer.getValue("binding").jsonObject
        val binding = relationship.getValue("authority").jsonObject
        assertEquals("KOTLIN_2_3_0_LET_V1", binding.getValue("rule").jsonPrimitive.content)
        assertEquals(
            "CONDITIONAL_CALLBACK_RESULT_TO_CALL_RESULT",
            relationship.getValue("relation").jsonObject.getValue("semantics").jsonPrimitive.content,
        )
        assertEquals("NOT_ESTABLISHED", binding.getValue("actual_execution").jsonPrimitive.content)
        assertEquals("NOT_ESTABLISHED", binding.getValue("invocation_count").jsonPrimitive.content)
        val invocation = binding.getValue("invocation_evidence").jsonObject
        assertEquals(setOf("type", "binding"), invocation.keys)
        assertEquals("COMPILER_DECLARED", invocation.getValue("type").jsonPrimitive.content)
        val declared = invocation.getValue("binding").jsonObject
        assertEquals("UNSPECIFIED", declared.getValue("result_effect").jsonPrimitive.content)
        assertEquals(
            "EXACTLY_ONCE",
            declared.getValue("contract").jsonObject.getValue("invocation_kind").jsonPrimitive.content,
        )
        val artifacts = binding.getValue("artifacts").jsonObject
        assertEquals(
            setOf(
                "source_entry",
                "binary_artifact_sha256",
                "source_artifact_sha256",
                "source_entry_sha256",
                "facade_sha256",
                "implementation_sha256",
                "function_lines",
            ),
            artifacts.keys,
        )
        assertEquals("commonMain/kotlin/util/Standard.kt", artifacts.getValue("source_entry").jsonPrimitive.content)
        assertEquals("114", artifacts.getValue("function_lines").jsonObject.getValue("first").jsonPrimitive.content)
        assertEquals("119", artifacts.getValue("function_lines").jsonObject.getValue("last").jsonPrimitive.content)
        assertEquals(
            transfer.getValue("source").jsonObject.getValue("value_path"),
            transfer.getValue("target").jsonObject.getValue("value_path"),
        )
        assertEquals(f.transfer, Json.decodeFromString<ImpactReviewedValueTransferDocument>(encoded))
    }

    @Test
    fun `unknown rule source authority and false execution claims fail decoding`() {
        val encoded = Json.encodeToString(ImpactReviewedScopeFixture().binding)
        for (malformed in
            listOf(
                encoded.replace("KOTLIN_2_3_0_LET_V1", "CUSTOM_RULE"),
                encoded.replace("commonMain/kotlin/util/Standard.kt", "wrong/source.kt"),
                encoded.replace("COMPILER_DECLARED", "NAME_ONLY"),
                encoded.replace("\"actual_execution\":\"NOT_ESTABLISHED\"", "\"actual_execution\":\"EXECUTED\""),
                encoded.replace("\"invocation_count\":\"NOT_ESTABLISHED\"", "\"invocation_count\":\"EXACTLY_ONCE\""),
            )) {
            assertNotEquals(encoded, malformed)
            assertThrows(SerializationException::class.java) {
                val _ = Json.decodeFromString<ImpactReviewedValueBindingDocument>(malformed)
            }
        }
    }

    private fun changedBindings(f: ImpactReviewedScopeFixture): List<ImpactReviewedValueBindingDocument> =
        listOf(
            f.binding.copy(invocationEvidence = ImpactReviewedInvocationEvidenceDocument.Unestablished),
            f.binding.copy(body = f.body.copy(range = f.range(41, 80))),
            f.binding.copy(supplierRange = f.range(29, 90)),
            f.binding.copy(artifacts = f.artifacts.copy(binaryArtifactSha256 = f.base.text("f".repeat(64)))),
            f.binding.copy(artifacts = f.artifacts.copy(sourceArtifactSha256 = f.base.text("f".repeat(64)))),
            f.binding.copy(
                artifacts =
                    f.artifacts.copy(
                        functionLines = ImpactReviewedSourceLinesDocument(f.base.offset(99), f.base.offset(105))
                    )
            ),
            f.binding.copy(
                selected =
                    f.binding.selected.copy(
                        receiver =
                            ImpactDeclaredCallbackReceiverDocument.Present(
                                f.base.text("kotlin/collections/Iterable<T>")
                            )
                    )
            ),
            f.binding.copy(selected = f.binding.selected.copy(formalIndex = f.base.offset(1))),
            f.binding.copy(rule = ImpactReviewedValueRuleDocument.KOTLIN_2_3_0_ALSO_V1),
            f.binding.copy(
                invocationEvidence =
                    ImpactReviewedInvocationEvidenceDocument.Declared(
                        f.declared.copy(contract = f.declared.contract.copy(classDigest = f.base.text("f".repeat(64))))
                    )
            ),
        )
}
