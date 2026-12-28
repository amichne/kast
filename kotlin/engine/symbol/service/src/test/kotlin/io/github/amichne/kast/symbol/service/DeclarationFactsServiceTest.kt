package io.github.amichne.kast.symbol.service

import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.DeclarationClassName
import io.github.amichne.kast.symbol.contract.DeclarationClassNamesCompilation
import io.github.amichne.kast.symbol.contract.DeclarationClassNamesRequest
import io.github.amichne.kast.symbol.contract.DeclarationClassNamesResult
import io.github.amichne.kast.symbol.contract.DeclarationClassPresence
import io.github.amichne.kast.symbol.contract.DeclarationFactsCompilation
import io.github.amichne.kast.symbol.contract.DeclarationFactsCompilerPort
import io.github.amichne.kast.symbol.contract.ExactSymbolRequest
import io.github.amichne.kast.symbol.contract.SymbolExactCompilerRejection
import io.github.amichne.kast.symbol.contract.SymbolExactRejection
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ObservedLease
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import io.github.amichne.kast.workspace.contract.assumedImported
import io.github.amichne.kast.workspace.contract.assumedUnimported
import io.github.amichne.kast.workspace.contract.leaseValidation
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DeclarationFactsServiceTest {
    @Test
    fun `names are classified only under the authority that stays current`() {
        val current = ObservedLease.Current(WORKSPACE)
        val expected =
            mapOf(
                listOf(current, current) to DeclarationClassNamesResult.Classified(KNOWN),
                listOf(ObservedLease.Unavailable) to rejected(SymbolExactRejection.WORKSPACE_NOT_READY),
                listOf(current, ObservedLease.Current(lease(8L))) to rejected(SymbolExactRejection.STALE_GENERATION),
            )
        for ((observations, result) in expected) {
            val remaining = ArrayDeque(observations)
            val service =
                DeclarationFactsService(
                    leaseValidation { remaining.removeFirst() },
                    names(DeclarationClassNamesCompilation.Classified(KNOWN)),
                )
            assertEquals(result, runBlocking { service.classify(REQUEST) })
        }
    }

    @Test
    fun `an absent name keeps its proof and an uncovered workspace names its roots`() {
        val roots = assumedUnimported("core/src/main/kotlin")
        val expected =
            mapOf(
                DeclarationClassNamesCompilation.Absent(assumedImported) to
                    DeclarationClassNamesResult.Absent(assumedImported),
                DeclarationClassNamesCompilation.SourceRootsNotImported(roots) to
                    DeclarationClassNamesResult.SourceRootsNotImported(roots),
            )
        for ((compilation, result) in expected) {
            val service =
                DeclarationFactsService(leaseValidation { ObservedLease.Current(WORKSPACE) }, names(compilation))
            assertEquals(result, runBlocking { service.classify(REQUEST) })
        }
    }

    @Test
    fun `an answer for other names is a contract violation`() {
        val expected =
            mapOf(
                DeclarationClassNamesCompilation.Classified(emptyMap()) to
                    SymbolExactRejection.COMPILER_CONTRACT_VIOLATION,
                DeclarationClassNamesCompilation.Rejected(SymbolExactCompilerRejection.WORKSPACE_INDEX_UNAVAILABLE) to
                    SymbolExactRejection.WORKSPACE_INDEX_UNAVAILABLE,
            )
        for ((compilation, reason) in expected) {
            val service =
                DeclarationFactsService(leaseValidation { ObservedLease.Current(WORKSPACE) }, names(compilation))
            assertEquals(rejected(reason), runBlocking { service.classify(REQUEST) })
        }
    }

    private fun names(answer: DeclarationClassNamesCompilation): DeclarationFactsCompilerPort =
        object : DeclarationFactsCompilerPort {
            override suspend fun read(request: ExactSymbolRequest): DeclarationFactsCompilation =
                error("No facts read was expected")

            override suspend fun classify(request: DeclarationClassNamesRequest) = answer
        }

    private fun rejected(reason: SymbolExactRejection) = DeclarationClassNamesResult.Rejected(reason)

    private companion object {
        val WORKSPACE = lease(7L)
        val MARKER = DeclarationClassName.parse("sample.Marker").refined()
        val KNOWN = mapOf(MARKER to DeclarationClassPresence.CLASS)
        val REQUEST = DeclarationClassNamesRequest(WORKSPACE, setOf(MARKER))

        fun lease(generation: Long): SemanticReadLease =
            SemanticReadLease(
                CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")).refined(),
                readTestGeneration(generation).refined(),
            )

        fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
            when (this) {
                is Refinement.Refined -> value
                is Refinement.Rejected -> error(failure.toString())
            }
    }
}
