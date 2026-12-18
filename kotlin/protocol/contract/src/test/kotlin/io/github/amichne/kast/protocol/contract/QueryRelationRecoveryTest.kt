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
            UnprovenReadDirection.Rerun(RelationRerun.CORRECT),
            relationOnly(QueryRelationFailureDocument.UNSUPPORTED_SUBJECT).relationDirection(),
        )
        assertEquals(
            UnprovenReadDirection.Rerun(RelationRerun.CORRECT),
            walkOnly(QueryRelationFailureDocument.SCOPE_DIRECTORY_ABSENT).relationDirection(),
        )
    }

    @Test
    fun `a compiler failure names no change and an unavailable index is waited for`() {
        assertEquals(
            UnprovenReadDirection.Unattributed,
            relationOnly(QueryRelationFailureDocument.COMPILER_RUNTIME_FAILURE).relationDirection(),
        )
        assertEquals(
            UnprovenReadDirection.Rerun(RelationRerun.WAIT),
            relationOnly(QueryRelationFailureDocument.WORKSPACE_INDEX_UNAVAILABLE).relationDirection(),
        )
    }

    @Test
    fun `mixed directions, other failure kinds and no failure name no change`() {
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
            assertEquals(UnprovenReadDirection.Unattributed, summary.relationDirection(), summary.toString())
        }
    }

    @Test
    fun `retained rows replace report_failure with a read, and a known change still comes first`() {
        val compiler = captured(relationOnly(QueryRelationFailureDocument.COMPILER_RUNTIME_FAILURE))
        val correctable = captured(relationOnly(QueryRelationFailureDocument.UNSUPPORTED_SUBJECT))
        val expected =
            listOf(
                Triple(QueryEvidenceSummaryState.Uncaptured, true, ReadRecoveryAction.READ_RETAINED_RESULT),
                Triple(compiler, true, ReadRecoveryAction.READ_RETAINED_RESULT),
                Triple(correctable, true, ReadRecoveryAction.CORRECT_REQUEST),
                Triple(QueryEvidenceSummaryState.Uncaptured, false, ReadRecoveryAction.REPORT_FAILURE),
                Triple(compiler, false, ReadRecoveryAction.REPORT_FAILURE),
                Triple(correctable, false, ReadRecoveryAction.CORRECT_REQUEST),
            )
        for ((summary, retained, action) in expected) {
            val evidence =
                if (retained)
                    QueryCompletionEvidenceDocument.Retained(
                        (QueryResultReference.parse("result:v1:00000000-0000-0000-0000-000000000003")
                                as Refinement.Refined)
                            .value,
                        bounded(emptyList()),
                        offset(0),
                        QueryQuestionDocument(
                            QueryFromDocument.Location(
                                (ProtocolText.parse("Fixture.kt") as Refinement.Refined).value,
                                offset(0),
                            ),
                            bounded(emptyList()),
                            QueryOutputDocument.Occurrences,
                        ),
                        summary,
                    )
                else QueryCompletionEvidenceDocument.Unavailable(QueryCompletionRetentionFailure.UNAVAILABLE, summary)
            val rejection =
                QueryRunRejection.CompletionUnproven(
                    QueryStaticModelDocument.COMPILER_RESOLVED_STATIC_V1,
                    QueryCompletionCauseDocument.ItemFailure,
                    QueryCompletionCoverageDocument.Complete,
                    QueryInvocationStop.TERMINAL_INCOMPLETE,
                    evidence,
                )
            assertEquals(action, (rejection as QueryRunFailure).recoveryAction(), "$summary retained=$retained")
        }
    }

    @Test
    fun `a refusal before the read names the same request that accepts a partial answer`() {
        val correctable = captured(relationOnly(QueryRelationFailureDocument.UNSUPPORTED_SUBJECT))
        val expected =
            listOf(
                QueryEvidenceSummaryState.Uncaptured to ReadRecoveryAction.RERUN_ACCEPTING_PARTIAL,
                captured(relationOnly(QueryRelationFailureDocument.COMPILER_RUNTIME_FAILURE)) to
                    ReadRecoveryAction.RERUN_ACCEPTING_PARTIAL,
                correctable to ReadRecoveryAction.CORRECT_REQUEST,
            )
        for ((summary, action) in expected) {
            val refused = QueryCompletionEvidenceDocument.Refused(bounded(listOf(conventionGap())), summary)
            val rejection =
                QueryRunRejection.CompletionUnproven(
                    QueryStaticModelDocument.COMPILER_RESOLVED_STATIC_V1,
                    QueryCompletionCauseDocument.IncompleteExecution,
                    QueryCompletionCoverageDocument.Complete,
                    QueryInvocationStop.TERMINAL_INCOMPLETE,
                    refused,
                )
            assertEquals(action, (rejection as QueryRunFailure).recoveryAction(), summary.toString())
        }
        val original =
            QueryRunRequest.Run(
                QueryFromDocument.Location((ProtocolText.parse("Fixture.kt") as Refinement.Refined).value, offset(0)),
                bounded(emptyList()),
                QueryOutputDocument.Occurrences,
                QueryExecutionDocument(QueryExecutionKindDocument.EXHAUSTIVE, QueryExecutionBudgetDocument.INTERACTIVE),
            )
        assertEquals(QueryAcceptedCompletenessDocument.COMPLETE, original.acceptedCompleteness)
        val rerun = QueryCompletionEvidenceDocument.Refused(bounded(listOf(conventionGap()))).rerunRequest(original)
        assertEquals(original.copy(acceptedCompleteness = QueryAcceptedCompletenessDocument.PARTIAL), rerun)
    }

    private fun conventionGap() =
        QueryRelationOmissionDocument(
            QueryReferenceDocument.ExactSymbol((ProtocolText.parse("exact:v2:opaque") as Refinement.Refined).value),
            RelationKindDocument.REFERENCES,
            (RelationOmissionDocument.create(
                    RelationProviderDocument.INTELLIJ_REFERENCES_V2,
                    RelationLimitationDocument.PROVIDER_INCOMPLETE,
                    RelationOmissionMeasurementDocument.UnmeasuredOnPage,
                    (RelationOmissionSamplesDocument.complete(bounded(emptyList())) as Refinement.Refined).value,
                    RelationOmissionCauseDocument.ConventionSearch(ConventionSearchGapDocument.CompiledDeclaration),
                ) as Refinement.Refined)
                .value,
        )

    private fun captured(summary: QueryOriginalEvidenceSummaryDocument) = QueryEvidenceSummaryState.Captured(summary)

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
