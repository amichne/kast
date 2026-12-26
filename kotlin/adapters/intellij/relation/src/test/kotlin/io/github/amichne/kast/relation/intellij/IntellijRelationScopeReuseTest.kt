package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationCompilerRejection
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSelector
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCall
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCallScope
import io.github.amichne.kast.workspace.intellij.read.IntellijReadContributor
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadTermination
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

class IntellijRelationScopeReuseTest {
    private val first = RelationReadTest().request(RelationMeaning.References)
    private val later = RelationReadTest().request(RelationMeaning.References, resultLimit = 3)

    @Test
    fun `a later read under the same authority rebinds the first compiled scope`() {
        val observation = Counted()
        val reuse = IntellijRelationScopeReuse.Retained(observation, Scope::boundTo)
        val compiler = Compiler()
        val compiled = reuse.compiled(first, first.searchScope, first.searchConstraints) { compiler.compile(first) }
        val rebound = reuse.compiled(later, later.searchScope, later.searchConstraints) { compiler.compile(later) }
        assertEquals(1, compiler.calls)
        val original = assertInstanceOf<Refinement.Refined<Scope>>(compiled).value
        val reused = assertInstanceOf<Refinement.Refined<Scope>>(rebound).value
        assertEquals(original.compilation, reused.compilation)
        assertSame(later, reused.request)
        assertEquals(1, observation.reused)
    }

    @Test
    fun `another scope, constraint set, or authority compiles again`() {
        val subject = (first.subject as RelationEndpoint.Subject).selector
        val workspace = first.searchScope as SymbolSearchScope.Workspace
        val authored = workspace.copy(generatedSources = SymbolGeneratedSourcePolicy.EXCLUDE)
        val moved =
            RelationRequest.start(
                SymbolSelector.issue(
                    SemanticReadLease(
                        subject.lease.workspaceRoot,
                        (readTestGeneration(20L) as Refinement.Refined).value,
                    ),
                    subject.scope,
                    CompilerGroundedSymbolEvidence.fromSelector(subject),
                    subject.constraints,
                ),
                first.meaning,
                first.budget,
            )
        for ((request, selected) in listOf(first to authored, moved to moved.searchScope)) {
            val observation = Counted()
            val reuse = IntellijRelationScopeReuse.Retained(observation, Scope::boundTo)
            val compiler = Compiler()
            val _ = reuse.compiled(first, first.searchScope, first.searchConstraints) { compiler.compile(first) }
            val _ = reuse.compiled(request, selected, request.searchConstraints) { compiler.compile(request) }
            assertEquals(2, compiler.calls, "$selected")
            assertEquals(0, observation.reused)
        }
    }

    @Test
    fun `a rejection is never retained`() {
        val reuse = IntellijRelationScopeReuse.Retained(Counted(), Scope::boundTo)
        val compiler = Compiler(reject = true)
        repeat(2) {
            val result = reuse.compiled(first, first.searchScope, first.searchConstraints) { compiler.compile(first) }
            assertEquals(Refinement.Rejected(RelationCompilerRejection.SCOPE_REJECTED), result)
        }
        assertEquals(2, compiler.calls)
    }

    private data class Scope(val request: RelationRequest, val compilation: Int) {
        fun boundTo(question: RelationRequest): Scope = copy(request = question)
    }

    private class Compiler(private val reject: Boolean = false) {
        var calls = 0

        fun compile(request: RelationRequest): Refinement<Scope, RelationCompilerRejection> {
            calls++
            return if (reject) Refinement.Rejected(RelationCompilerRejection.SCOPE_REJECTED)
            else Refinement.Refined(Scope(request, calls))
        }
    }

    private class Counted : IntellijReadObservation {
        var reused = 0

        override fun enterCall(call: IntellijReadCall): IntellijReadCallScope = error("Unexpected call $call")

        override fun count(counter: IntellijReadCounter, contributor: IntellijReadContributor, amount: Int) {
            assertEquals(IntellijReadCounter.RELATION_SCOPES_REUSED, counter)
            reused += amount
        }

        override fun terminated(reason: IntellijReadTermination, contributor: IntellijReadContributor) =
            error("Unexpected termination $reason")
    }
}
