package io.github.amichne.kast.kernel

import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class EvidenceOutcomeTest {
    @Test
    fun `semantic outcomes retain operation and generation evidence`() {
        val evidence =
            EvidenceEnvelope(
                operation = OperationId.parse("query.run").refinedValue(),
                generation = readTestGeneration(7).refinedValue(),
                payload = listOf("io.github.Example"),
            )

        val complete: OperationOutcome<List<String>, String, String> = OperationOutcome.Complete(evidence)
        val qualified: OperationOutcome<List<String>, String, String> = OperationOutcome.Qualified(evidence, "bounded")
        val rejected: OperationOutcome<List<String>, String, String> = OperationOutcome.Rejected("not-ready")

        assertEquals("query.run", complete.evidence().operation.value)
        assertEquals(EvidenceBasis.Published(readTestGeneration(7).refinedValue()), qualified.evidence().basis)
        assertEquals("not-ready", rejected.rejectionReason())
        assertEquals(
            EvidenceGenerationFailure.NEGATIVE,
            readTestGeneration(-1).rejectedFailure(),
        )
    }

    private fun <Strong, Failure> Refinement<Strong, Failure>.refinedValue(): Strong =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Expected refined value, got $failure")
        }

    private fun <Strong, Failure> Refinement<Strong, Failure>.rejectedFailure(): Failure =
        when (this) {
            is Refinement.Refined -> error("Expected rejection, got $value")
            is Refinement.Rejected -> failure
        }

    private fun <Payload, Qualification, Rejection> OperationOutcome<Payload, Qualification, Rejection>.evidence():
        EvidenceEnvelope<Payload> =
        when (this) {
            is OperationOutcome.Complete -> evidence
            is OperationOutcome.Qualified -> evidence
            is OperationOutcome.Rejected -> error("Rejected outcomes have no evidence: $reason")
        }

    private fun <Payload, Qualification, Rejection> OperationOutcome<Payload, Qualification, Rejection>
        .rejectionReason(): Rejection =
        when (this) {
            is OperationOutcome.Complete -> error("Complete outcomes are not rejected")
            is OperationOutcome.Qualified -> error("Qualified outcomes are not rejected")
            is OperationOutcome.Rejected -> reason
        }
}
