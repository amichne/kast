package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationCompilerRejection
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.workspace.intellij.read.IntellijReadContributor
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadTermination
import io.github.amichne.kast.workspace.intellij.read.IntellijReadUnexpectedFailure
import io.github.amichne.kast.workspace.intellij.read.IntellijReadUnexpectedKind
import kotlinx.coroutines.runBlocking

/**
 * A fault inside a relation read is a compiler failure, and each kind keeps its own value. Neither reads as an index
 * that is not ready, which a caller would wait for.
 */
class NativeRelationCompilerFailureTest : NativeConventionFixture() {
    override val fixtureSdkName = "relation-compiler-failure-jdk"

    fun testARuntimeFaultInsideTheReadIsACompilerRuntimeFailure() {
        val observation = FaultingObservation { IllegalStateException("fault") }
        assertEquals(RelationCompilerRejection.COMPILER_RUNTIME_FAILURE, rejection(observation))
        assertEquals(listOf(IntellijReadUnexpectedKind.RUNTIME), observation.unexpected.map { it.kind })
    }

    fun testALinkageFaultInsideTheReadIsACompilerLinkageFailure() {
        val observation = FaultingObservation { NoSuchMethodError("fault") }
        assertEquals(RelationCompilerRejection.COMPILER_LINKAGE_FAILURE, rejection(observation))
        assertEquals(listOf(IntellijReadUnexpectedKind.LINKAGE), observation.unexpected.map { it.kind })
    }

    private fun rejection(observation: IntellijReadObservation): RelationCompilerRejection {
        val fixture = conventionFixture("package consumer\nfun caller() = proof.target()\n")
        val result = runBlocking { fixture.read(RelationMeaning.References, observation) }
        assertTrue("Expected a rejection, received $result", result is RelationCompilation.Rejected)
        return (result as RelationCompilation.Rejected).reason
    }
}

/** Raises one fault from the first count the read reports: a point inside the adapter that needs no platform fault. */
private class FaultingObservation(private val fault: () -> Throwable) : IntellijReadObservation {
    val unexpected = mutableListOf<IntellijReadUnexpectedFailure>()
    private var raised = false

    override fun unexpected(failure: IntellijReadUnexpectedFailure) {
        unexpected += failure
    }

    override fun count(counter: IntellijReadCounter, contributor: IntellijReadContributor, amount: Int) {
        if (raised) return
        raised = true
        throw fault()
    }

    override fun terminated(reason: IntellijReadTermination, contributor: IntellijReadContributor) = Unit
}
