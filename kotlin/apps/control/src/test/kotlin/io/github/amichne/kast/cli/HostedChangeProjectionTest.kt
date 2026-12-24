package io.github.amichne.kast.cli

import com.networknt.schema.InputFormat
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ChangeApplyQualification
import io.github.amichne.kast.protocol.contract.ChangeApplyRecoveryReason
import io.github.amichne.kast.protocol.contract.ChangeApplyResult
import io.github.amichne.kast.protocol.contract.ChangeApplyUnverifiedReason
import io.github.amichne.kast.protocol.contract.ChangeBindingComparison
import io.github.amichne.kast.protocol.contract.ChangeBindingScope
import io.github.amichne.kast.protocol.contract.ChangeCompilerErrorDocument
import io.github.amichne.kast.protocol.contract.ChangeCompilerErrors
import io.github.amichne.kast.protocol.contract.ChangeFilePreview
import io.github.amichne.kast.protocol.contract.ChangeFilePreviewKind
import io.github.amichne.kast.protocol.contract.ChangeFilePreviewSet
import io.github.amichne.kast.protocol.contract.ChangePlanRequest
import io.github.amichne.kast.protocol.contract.ChangePreviewDiff
import io.github.amichne.kast.protocol.contract.ChangePreviewPath
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.registry.CanonicalOperationDefinitions
import io.github.amichne.kast.protocol.wire.presentation.CanonicalChangeCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HostedChangeProjectionTest {
    private val schemas = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
    private val changes =
        (ChangeFilePreviewSet.admit(
                listOf(
                    ChangeFilePreview(
                        (ChangePreviewPath.parse("src/Target.kt") as Refinement.Refined).value,
                        ChangeFilePreviewKind.UPDATE,
                        (ChangePreviewDiff.parse("+fun added() = Unit") as Refinement.Refined).value,
                    )
                )
            ) as Refinement.Refined)
            .value

    private fun text(raw: String) = (ProtocolText.parse(raw) as Refinement.Refined).value

    @Test
    fun `hosted plan schema retains generated constraints and only canonical supported intent`() {
        val schema =
            schemas.getSchema(
                generatedHostedRequestSchema(
                        ChangePlanRequest.serializer(),
                        CanonicalOperationDefinitions.changePlan.hostedVariants,
                    )
                    .toString()
            )
        assertTrue(
            schema
                .validate(
                    """{"intent":{"kind":"ADD_DECLARATION","exact_target":"exact:opaque",""" +
                        """"declaration":"fun added() = Unit"}}""",
                    InputFormat.JSON,
                )
                .isEmpty()
        )
        for (request in
            listOf(
                """{"intent":{"kind":"ADD_FILE","relative_path":"src/Other.kt","content":"class Other"}}""",
                """{"intent":{"kind":"RENAME_SYMBOL","exact_target":"exact:opaque","new_name":"Other"}}""",
                """{"intent":{"kind":"ADD_DECLARATION","declaration":"fun added() = Unit"}}""",
                """{"intent":{"kind":"ADD_DECLARATION","exact_target":"exact:opaque","declaration":"x","extra":1}}""",
            )) assertTrue(schema.validate(request, InputFormat.JSON).isNotEmpty())
    }

    @Test
    fun `every observed apply effect satisfies output schema without a counterfeit receipt`() {
        val schema = schemas.getSchema(installedServerOutputSchema(CanonicalOperation.CHANGE_APPLY).toString())
        val results =
            listOf<ChangeApplyResult>(
                ChangeApplyResult.Verified(
                    text("receipt:1"),
                    changes,
                    ChangeBindingComparison.Compared(ChangeBindingScope.WORKSPACE_SOURCES),
                )
            ) +
                ChangeApplyUnverifiedReason.entries.map {
                    ChangeApplyResult.AppliedUnverified(text("plan:1"), changes, it)
                } +
                ChangeApplyRecoveryReason.entries.map {
                    ChangeApplyResult.RecoveryRequired(text("plan:1"), changes, it)
                } +
                ChangeApplyResult.CompilerRejected(text("plan:1"), changes, compilerErrors())
        for (result in results) {
            val document = project(result)
            val output = buildJsonObject {
                put("status", "completed")
                put("document", document)
            }
            assertTrue(schema.validate(output.toString(), InputFormat.JSON).isEmpty(), output.toString())
            if (result !is ChangeApplyResult.Verified) {
                assertFalse(document.containsKey("receipt_identity"))
                val counterfeit =
                    JsonObject(
                        output + ("document" to JsonObject(document + ("receipt_identity" to JsonPrimitive("fake"))))
                    )
                assertTrue(schema.validate(counterfeit.toString(), InputFormat.JSON).isNotEmpty())
            }
        }
    }

    private fun compilerErrors(): ChangeCompilerErrors =
        when (
            val admitted =
                ChangeCompilerErrors.admitDocuments(
                    listOf(
                        ChangeCompilerErrorDocument(
                            "src/Target.kt",
                            4,
                            12,
                            "UNRESOLVED_REFERENCE",
                            "Unresolved reference 'missing'.",
                        )
                    ),
                    2,
                )
        ) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> error("Expected compiler errors, got ${admitted.failure}")
        }

    private fun project(result: ChangeApplyResult): JsonObject {
        val envelope =
            EvidenceEnvelope(
                CanonicalOperation.CHANGE_APPLY.id,
                (readTestGeneration(1) as Refinement.Refined).value,
                result,
            )
        val projected =
            CanonicalChangeCliDocuments.projectApplication(
                when (result) {
                    is ChangeApplyResult.Verified -> OperationOutcome.Complete(envelope)
                    is ChangeApplyResult.VerifiedBody -> OperationOutcome.Complete(envelope)
                    is ChangeApplyResult.AppliedUnverified,
                    is ChangeApplyResult.CompilerRejected ->
                        OperationOutcome.Qualified(envelope, ChangeApplyQualification.APPLIED_UNVERIFIED)
                    is ChangeApplyResult.RecoveryRequired ->
                        OperationOutcome.Qualified(envelope, ChangeApplyQualification.RECOVERY_REQUIRED)
                }
            )
        return Json.parseToJsonElement(
                when (projected) {
                    is ProjectedOperationOutcome.Complete -> projected.document
                    is ProjectedOperationOutcome.Qualified -> projected.document
                    is ProjectedOperationOutcome.Rejected -> projected.document
                }.value
            )
            .jsonObject
    }
}
