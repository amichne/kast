package io.github.amichne.kast.kernel

import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class EvidenceContractTest {
    @Test
    fun `typed payloads retain their operation through every outcome`() {
        val payload = Payload("found")
        val operation = OperationId.parse("query.run").refinedValue()
        val generation = readTestGeneration(7).refinedValue()
        val evidence =
            EvidenceEnvelope(
                operation = operation,
                generation = generation,
                payload = payload,
            )
        val complete: OperationOutcome<Payload, Qualification, Failure> = OperationOutcome.Complete(evidence)
        val qualified: OperationOutcome<Payload, Qualification, Failure> =
            OperationOutcome.Qualified(evidence, Qualification.BOUNDED)
        val rejected: OperationOutcome<Payload, Qualification, Failure> = OperationOutcome.Rejected(Failure.NOT_READY)

        assertEquals(payload, complete.evidence().payload)
        assertEquals(Qualification.BOUNDED, qualified.qualification())
        assertEquals(Failure.NOT_READY, rejected.rejection())
    }

    @Test
    fun `invalid generation returns its finite failure`() {
        assertEquals(
            EvidenceGenerationFailure.NEGATIVE,
            readTestGeneration(-1).rejectedFailure(),
        )
    }

    private data class Payload(val value: String)

    private enum class Qualification {
        BOUNDED
    }

    private enum class Failure {
        NOT_READY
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
            is OperationOutcome.Rejected -> error("Rejected outcome: $reason")
        }

    private fun <Payload, Qualification, Rejection> OperationOutcome<Payload, Qualification, Rejection>.qualification():
        Qualification =
        when (this) {
            is OperationOutcome.Complete -> error("Complete outcome")
            is OperationOutcome.Qualified -> qualification
            is OperationOutcome.Rejected -> error("Rejected outcome: $reason")
        }

    private fun <Payload, Qualification, Rejection> OperationOutcome<Payload, Qualification, Rejection>.rejection():
        Rejection =
        when (this) {
            is OperationOutcome.Complete -> error("Complete outcome")
            is OperationOutcome.Qualified -> error("Qualified outcome: $qualification")
            is OperationOutcome.Rejected -> reason
        }
}
