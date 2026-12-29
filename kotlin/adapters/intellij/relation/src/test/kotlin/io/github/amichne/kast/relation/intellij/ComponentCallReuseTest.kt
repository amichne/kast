package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.ReadLimitParameter
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.symbol.contract.CanonicalWorkspaceFilePath
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ComponentCallReuseTest {
    private val request = RelationReadTest().request(RelationMeaning.References)
    private val first = request.subject.lease
    private val retained = RetainedComponentCalls()

    @Test
    fun `a later request under an equal authority reads no file again`() {
        val reads = Reads()
        reads.of(retained.under(first, ReadLimits.Default), "First.kt", "Second.kt")
        reads.of(retained.under(leaseAt(FIRST_GENERATION), ReadLimits.Default), "First.kt", "Second.kt")
        assertEquals(listOf("First.kt", "Second.kt"), reads.files)
    }

    @Test
    fun `another authority drops every call, and so does the return to the first one`() {
        val reads = Reads()
        for (authority in listOf(first, leaseAt(LATER_GENERATION), first)) reads.of(
            retained.under(authority, ReadLimits.Default),
            "First.kt",
        )
        assertEquals(listOf("First.kt", "First.kt", "First.kt"), reads.files)
    }

    @Test
    fun `calls that a read adds under a moved authority reach no later read`() {
        val reads = Reads()
        val moved = retained.under(first, ReadLimits.Default)
        val current = retained.under(leaseAt(LATER_GENERATION), ReadLimits.Default)
        reads.of(moved, "First.kt")
        reads.of(current, "First.kt")
        assertEquals(listOf("First.kt", "First.kt"), reads.files)
    }

    /** The limit admits one file. The second file is read each time, and the first one stays. */
    @Test
    fun `a file beyond the byte limit is read each time and its calls are still returned`() {
        val reads = Reads()
        val bounded = retained.under(first, limitedTo(bytes = 500))
        repeat(2) { reads.of(bounded, "First.kt", "Second.kt") }
        assertEquals(listOf("First.kt", "Second.kt", "Second.kt"), reads.files)
    }

    @Test
    fun `an unreadable file is never retained`() {
        val calls = retained.under(first, ReadLimits.Default)
        var reads = 0
        repeat(2) {
            val completed =
                calls.visit(
                    files = listOf(file("First.kt")),
                    read = {
                        reads++
                        FileComponentCalls.Unreadable
                    },
                ) { _, found ->
                    found == FileComponentCalls.Unreadable
                }
            assertTrue(completed)
        }
        assertEquals(2, reads)
    }

    private inner class Reads {
        val files = mutableListOf<String>()

        fun of(calls: ComponentCallReuse, vararg names: String) {
            val named = names.associateBy(::file)
            val completed =
                calls.visit(
                    files = named.keys.toList(),
                    read = { file ->
                        files += named.getValue(file)
                        NO_CALLS
                    },
                ) { _, found ->
                    found == NO_CALLS
                }
            assertTrue(completed)
        }
    }

    private fun leaseAt(generation: Long) =
        SemanticReadLease(first.workspaceRoot, readTestGeneration(generation).refined())

    private fun file(name: String): SymbolDiscoveryFileIdentity =
        SymbolDiscoveryFileIdentity.Workspace(
            CanonicalWorkspaceFilePath.fromCanonicalPath(
                    first.workspaceRoot,
                    Path.of(first.workspaceRoot.value).resolve(name),
                )
                .refined()
        )

    private fun limitedTo(bytes: Int): ReadLimits =
        ReadLimits.resolve(mapOf(ReadLimitParameter.QUERY_CHECKPOINT_BYTES.environmentKey to "$bytes")).refined()

    private fun <Value> Refinement<Value, *>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Unexpected rejection: $failure")
        }

    private companion object {
        const val FIRST_GENERATION = 19L
        const val LATER_GENERATION = 20L
        val NO_CALLS = FileComponentCalls.Found(emptyList())
    }
}
