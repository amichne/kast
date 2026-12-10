package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class QueryRelationRecoveryTest {
    @Test
    fun `each relation failure gives the direction written for it here`() {
        // Written out apart from the mapping: a value moved to another direction changes this test's result.
        val expected =
            mapOf(
                ReadRecoveryAction.WAIT_FOR_WORKSPACE to setOf("WORKSPACE_NOT_READY", "WORKSPACE_INDEX_UNAVAILABLE"),
                ReadRecoveryAction.REACQUIRE_AUTHORITY to
                    setOf("WORKSPACE_ROOT_MISMATCH", "STALE_GENERATION", "STALE_SELECTOR", "CONTINUATION_CURSOR_MOVED"),
                ReadRecoveryAction.CORRECT_REQUEST to
                    setOf(
                        "SCOPE_SOURCE_SET_NOT_IN_MODEL",
                        "SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS",
                        "SCOPE_DIRECTORY_ABSENT",
                        "OUTSIDE_SCOPE",
                        "AMBIGUOUS_SUBJECT",
                        "UNSUPPORTED_SUBJECT",
                    ),
                ReadRecoveryAction.REPORT_FAILURE to
                    setOf(
                        "SCOPE_REJECTED",
                        "COMPILER_IDENTITY_UNAVAILABLE",
                        "COMPILER_CONTRACT_VIOLATION",
                        "COMPILER_RUNTIME_FAILURE",
                        "COMPILER_LINKAGE_FAILURE",
                    ),
            )
        assertEquals(
            expected,
            QueryRelationFailureDocument.entries.groupBy({ it.recoveryAction() }, { it.name }).mapValues {
                it.value.toSet()
            },
        )
    }

    @Test
    fun `a read that failed only on a correctable relation reason is a request to correct`() {
        assertEquals(
            ReadRecoveryAction.CORRECT_REQUEST,
            relationOnly(QueryRelationFailureDocument.UNSUPPORTED_SUBJECT).relationRecoveryAction(),
        )
        assertEquals(
            ReadRecoveryAction.CORRECT_REQUEST,
            walkOnly(QueryRelationFailureDocument.SCOPE_DIRECTORY_ABSENT).relationRecoveryAction(),
        )
    }

    @Test
    fun `a compiler failure is reported and an unavailable index is waited for`() {
        assertEquals(
            ReadRecoveryAction.REPORT_FAILURE,
            relationOnly(QueryRelationFailureDocument.COMPILER_RUNTIME_FAILURE).relationRecoveryAction(),
        )
        assertEquals(
            ReadRecoveryAction.WAIT_FOR_WORKSPACE,
            relationOnly(QueryRelationFailureDocument.WORKSPACE_INDEX_UNAVAILABLE).relationRecoveryAction(),
        )
    }

    @Test
    fun `mixed directions, other failure kinds and no failure all report the failure`() {
        val mixed =
            relationOnly(
                QueryRelationFailureDocument.UNSUPPORTED_SUBJECT,
                QueryRelationFailureDocument.COMPILER_RUNTIME_FAILURE,
            )
        val withPredicate =
            relationOnly(QueryRelationFailureDocument.UNSUPPORTED_SUBJECT)
                .copy(
                    failureKinds =
                        bounded(listOf(QueryEvidenceFailureKind.RELATION, QueryEvidenceFailureKind.PREDICATE))
                )
        val brokenWalk =
            walkOnly(QueryRelationFailureDocument.UNSUPPORTED_SUBJECT)
                .copy(
                    walkReasons =
                        bounded(
                            listOf(
                                QueryEvidenceWalkFailureKind.ONE_HOP,
                                QueryEvidenceWalkFailureKind.TRAVERSAL_CONTRACT_VIOLATION,
                            )
                        )
                )
        val none = QueryOriginalEvidenceSummaryDocument(offset(0), offset(0), offset(1))
        for (summary in listOf(mixed, withPredicate, brokenWalk, none)) {
            assertEquals(ReadRecoveryAction.REPORT_FAILURE, summary.relationRecoveryAction(), summary.toString())
        }
    }

    private fun relationOnly(vararg reasons: QueryRelationFailureDocument) =
        QueryOriginalEvidenceSummaryDocument(
            offset(reasons.size),
            offset(0),
            offset(reasons.size),
            failureKinds = bounded(listOf(QueryEvidenceFailureKind.RELATION)),
            relationReasons = bounded(reasons.toList()),
        )

    private fun walkOnly(reason: QueryRelationFailureDocument) =
        QueryOriginalEvidenceSummaryDocument(
            offset(1),
            offset(0),
            offset(1),
            failureKinds = bounded(listOf(QueryEvidenceFailureKind.WALK)),
            walkOneHopReasons = bounded(listOf(reason)),
            walkReasons = bounded(listOf(QueryEvidenceWalkFailureKind.ONE_HOP)),
        )

    private fun offset(value: Int): ProtocolOffset = (ProtocolOffset.parse(value) as Refinement.Refined).value

    private fun <Value> bounded(values: List<Value>): BoundedProtocolList<Value> =
        (BoundedProtocolList.create(values) as Refinement.Refined).value
}
