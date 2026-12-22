package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.change.contract.LiveAddDeclarationCompilationFailure
import io.github.amichne.kast.change.contract.LiveReplaceBodyCompilationFailure
import io.github.amichne.kast.change.verify.LiveVerificationFailure
import io.github.amichne.kast.protocol.contract.ChangePlanRejection
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class HostedPlanRejectionTest {
    @Test
    fun `the caller can tell each unsupported replace body target apart`() {
        assertEquals(
            listOf(
                ChangePlanRejection.FUNCTION_TARGET_REQUIRED,
                ChangePlanRejection.INLINE_FUNCTION_UNSUPPORTED,
                ChangePlanRejection.FUNCTION_BODY_ABSENT,
                ChangePlanRejection.BLOCK_BODY_REQUIRED,
                ChangePlanRejection.CONTRACT_FUNCTION_UNSUPPORTED,
                ChangePlanRejection.BODY_SYNTAX_REJECTED,
            ),
            listOf(
                    LiveReplaceBodyCompilationFailure.TARGET_NOT_FUNCTION,
                    LiveReplaceBodyCompilationFailure.TARGET_INLINE,
                    LiveReplaceBodyCompilationFailure.TARGET_WITHOUT_BODY,
                    LiveReplaceBodyCompilationFailure.TARGET_EXPRESSION_BODY,
                    LiveReplaceBodyCompilationFailure.TARGET_CONTRACT,
                    LiveReplaceBodyCompilationFailure.BODY_REJECTED,
                )
                .map(LiveReplaceBodyCompilationFailure::planRejection),
        )
    }

    @Test
    fun `no compilation failure loses its cause in the general intent rejection`() {
        val rejections =
            LiveReplaceBodyCompilationFailure.entries.map(LiveReplaceBodyCompilationFailure::planRejection) +
                LiveAddDeclarationCompilationFailure.entries.map(LiveAddDeclarationCompilationFailure::planRejection)

        assertFalse(ChangePlanRejection.INTENT_REJECTED in rejections)
        assertEquals(
            LiveReplaceBodyCompilationFailure.entries.size,
            LiveReplaceBodyCompilationFailure.entries.map { it.planRejection() }.distinct().size,
        )
        assertEquals(
            LiveAddDeclarationCompilationFailure.entries.size,
            LiveAddDeclarationCompilationFailure.entries.map { it.planRejection() }.distinct().size,
        )
    }

    @Test
    fun `each verification failure keeps its own reason`() {
        assertEquals(
            LiveVerificationFailure.entries.map { it.name },
            LiveVerificationFailure.entries.map { it.unverifiedReason().name },
        )
    }
}
