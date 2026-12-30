package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChangeRunExplanationTest {
    @Test
    fun `a stale reference tells the caller to find the target again`() {
        val explanation = ChangeRunExplanation.Planning(ChangePlanRejection.EXACT_SYMBOL_REQUIRED)

        assertEquals(ChangeNextAction.FIND_TARGET_AGAIN, explanation.nextAction)
        assertTrue("kast find" in explanation.message, explanation.message)
        assertEquals(ChangeSourceState.UNCHANGED, explanation.source)
    }

    @Test
    fun `a changed Gradle file is a named cause and the caller finds the target again`() {
        for (phase in ChangeRunPhase.entries) {
            val explanation = ChangeRunExplanation.ModelRefresh(phase)

            assertEquals(ChangeNextAction.FIND_TARGET_AGAIN, explanation.nextAction)
            assertEquals(ChangeSourceState.UNCHANGED, explanation.source)
            assertEquals(
                "A Gradle file changed after Kast imported the project, so the target reference is out of date. " +
                    "Run kast find again and use the new reference. Kast did not change the source.",
                explanation.message,
            )
        }
    }

    @Test
    fun `an expression body names the unsupported form`() {
        val explanation = ChangeRunExplanation.Planning(ChangePlanRejection.BLOCK_BODY_REQUIRED)

        assertTrue("expression body" in explanation.message, explanation.message)
        assertEquals(ChangeNextAction.USE_ANOTHER_EDIT_TOOL, explanation.nextAction)
    }

    @Test
    fun `each compiler error keeps its position code and message`() {
        val explanation = ChangeRunExplanation.Compilation(errors(total = 3), ChangeSourceState.RESTORED)

        val document = Json.encodeToJsonElement(ChangeRunExplanation.serializer(), explanation).jsonObject
        assertEquals(
            listOf("stage", "source", "message", "next_action", "compiler_errors", "compiler_error_count"),
            document.keys.toList(),
        )
        assertEquals("COMPILATION", document.getValue("stage").jsonPrimitive.content)
        assertEquals("CORRECT_EDIT", document.getValue("next_action").jsonPrimitive.content)
        assertEquals(
            listOf(
                ChangeCompilerErrorDocument(
                    "src/Greeter.kt",
                    4,
                    12,
                    "UNRESOLVED_REFERENCE",
                    "Unresolved reference 'missing'.",
                )
            ),
            explanation.compilerErrors,
        )
        assertEquals(3, explanation.compilerErrorCount)
        assertEquals(explanation, Json.decodeFromJsonElement(ChangeRunExplanation.serializer(), document))
    }

    @Test
    fun `an edit that Kast cannot compare sends the caller to another edit tool`() {
        val unsupported =
            ChangeRunExplanation.Verification(
                ChangeApplyUnverifiedReason.BINDING_COMPARISON_UNSUPPORTED,
                ChangeSourceState.RESTORED,
            )

        assertEquals(ChangeNextAction.USE_ANOTHER_EDIT_TOOL, unsupported.nextAction)
        assertTrue("companion object" in unsupported.message, unsupported.message)
    }

    @Test
    fun `a captured reference is a named cause that the caller corrects in the edit`() {
        val captured =
            ChangeRunExplanation.Verification(
                ChangeApplyUnverifiedReason.EXISTING_BINDING_CAPTURED,
                ChangeSourceState.RESTORED,
            )

        assertEquals(ChangeNextAction.CORRECT_EDIT, captured.nextAction)
        assertTrue("resolves to the added declaration" in captured.message, captured.message)
        assertEquals(ChangeSourceState.RESTORED, captured.source)
    }

    @Test
    fun `an incomplete read of the references is not reported as a preserved binding`() {
        val uncovered =
            ChangeRunExplanation.Verification(
                ChangeApplyUnverifiedReason.BINDING_SCOPE_NOT_COVERED,
                ChangeSourceState.RESTORED,
            )

        assertEquals(ChangeNextAction.CHECK_WORKSPACE_STATUS, uncovered.nextAction)
        assertTrue("could not read all references" in uncovered.message, uncovered.message)
    }

    @Test
    fun `an unconfirmed source always sends the caller to the source first`() {
        val source = ChangeSourceState.UNCONFIRMED
        val explanations =
            ChangeApplyUnverifiedReason.entries.map { ChangeRunExplanation.Verification(it, source) } +
                ChangeApplyRecoveryReason.entries.map { ChangeRunExplanation.Write(it, source) } +
                ChangePhaseFailure.entries.map {
                    ChangeRunExplanation.Phase(ChangeRunPhase.APPLICATION, it, source)
                } +
                ChangeRunExplanation.Compilation(errors(total = 1), source)

        for (explanation in explanations) {
            assertEquals(ChangeNextAction.INSPECT_SOURCE, explanation.nextAction)
            assertTrue("Look at the file" in explanation.message, explanation.message)
        }
    }

    @Test
    fun `an application rejection claims an unchanged source only before the write`() {
        val unchanged =
            ChangeApplyRejection.entries
                .filter { ChangeRunExplanation.Application(it).source == ChangeSourceState.UNCHANGED }
                .toSet()

        assertEquals(
            setOf(
                ChangeApplyRejection.PLAN_NOT_FOUND,
                ChangeApplyRejection.ROOT_MISMATCH,
                ChangeApplyRejection.GENERATION_STALE,
                ChangeApplyRejection.CONTENT_CHANGED,
                ChangeApplyRejection.WRITE_SCOPE_REJECTED,
                ChangeApplyRejection.EARLIER_EDIT_UNFINISHED,
            ),
            unchanged,
        )
    }

    @Test
    fun `an unfinished earlier edit names the command that ends it`() {
        val refused = ChangeRunExplanation.Application(ChangeApplyRejection.EARLIER_EDIT_UNFINISHED)
        assertEquals(ChangeNextAction.RESTORE_EARLIER_EDIT, refused.nextAction)
        assertTrue("Run kast edit restore" in refused.message, refused.message)
    }

    @Test
    fun `compiler errors reject an empty set an uncounted entry and more entries than the bound`() {
        val error = error()
        assertEquals(
            Refinement.Rejected(ChangeCompilerErrorsFailure.EMPTY),
            ChangeCompilerErrors.admit(emptyList(), 0),
        )
        assertEquals(
            Refinement.Rejected(ChangeCompilerErrorsFailure.TOTAL_BELOW_ENTRIES),
            ChangeCompilerErrors.admit(listOf(error, error), 1),
        )
        val excess = List(ChangeCompilerErrors.MAXIMUM_ENTRIES + 1) { error }
        assertEquals(
            Refinement.Rejected(ChangeCompilerErrorsFailure.TOO_MANY_ENTRIES),
            ChangeCompilerErrors.admit(excess, excess.size),
        )
        val document = ChangeCompilerErrorDocument.from(error)
        assertEquals(
            Refinement.Rejected(ChangeCompilerErrorsFailure.INVALID_ENTRY),
            ChangeCompilerErrors.admitDocuments(listOf(document.copy(column = 0)), 1),
        )
        assertFalse(ChangeCompilerErrors.admitDocuments(listOf(document), 1) is Refinement.Rejected)
    }

    private fun errors(total: Int) = ChangeCompilerErrors.admit(listOf(error()), total).refined()

    private fun error() =
        ChangeCompilerError(
            ChangePreviewPath.parse("src/Greeter.kt").refined(),
            SourceLineNumberDocument.parse(4).refined(),
            SourceColumnNumberDocument.parse(12).refined(),
            ProtocolText.parse("UNRESOLVED_REFERENCE").refined(),
            ProtocolText.parse("Unresolved reference 'missing'.").refined(),
        )

    private fun <T, F> Refinement<T, F>.refined(): T =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Expected refined value, got $failure")
        }
}
