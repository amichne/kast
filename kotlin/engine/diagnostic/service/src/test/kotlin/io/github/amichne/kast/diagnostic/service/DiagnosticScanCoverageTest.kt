package io.github.amichne.kast.diagnostic.service

import io.github.amichne.kast.diagnostic.contract.DiagnosticScanInventory
import io.github.amichne.kast.diagnostic.contract.DiagnosticScanPage
import io.github.amichne.kast.diagnostic.contract.DiagnosticScanResult
import io.github.amichne.kast.diagnostic.contract.DiagnosticScopeCoverage
import io.github.amichne.kast.diagnostic.contract.DiagnosticSourceCoverage
import io.github.amichne.kast.workspace.contract.assumedImported
import io.github.amichne.kast.workspace.contract.assumedUnimported
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DiagnosticScanCoverageTest {
    private val page =
        DiagnosticScanPage(emptyList(), emptyList(), emptySet(), DiagnosticScanInventory.Exhausted(emptyList()))

    @Test
    fun `a covered scope keeps its complete result`() = runTest {
        val complete = DiagnosticScanResult.Complete(page, assumedImported)

        assertEquals(
            complete,
            DiagnosticScopeCoverage { DiagnosticSourceCoverage.Imported(assumedImported) }.settled(complete),
        )
    }

    @Test
    fun `a root that gained source between pages qualifies the last page`() = runTest {
        val roots = assumedUnimported("src/java")

        assertEquals(
            DiagnosticScanResult.Qualified(page.copy(unimportedRoots = roots.roots.map { it.sourceRoot })),
            DiagnosticScopeCoverage { DiagnosticSourceCoverage.NotImported(roots) }
                .settled(DiagnosticScanResult.Complete(page, assumedImported)),
        )
    }
}
