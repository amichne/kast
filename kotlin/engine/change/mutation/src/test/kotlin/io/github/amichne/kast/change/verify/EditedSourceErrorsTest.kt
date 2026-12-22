package io.github.amichne.kast.change.verify

import io.github.amichne.kast.diagnostic.contract.DiagnosticFact
import io.github.amichne.kast.diagnostic.contract.DiagnosticScope
import io.github.amichne.kast.diagnostic.contract.DiagnosticSeverity
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.MovingLiveReadAuthorityFixture
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

class EditedSourceErrorsTest {
    private val text = "package sample\n\nfun service() {\n    return missing\n}\n"
    private val scope = run {
        val authority =
            MovingLiveReadAuthorityFixture(CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")).refined())
                .admit()
        DiagnosticScope.fromCanonicalPaths(
                authority,
                listOf(Path.of(authority.workspaceRoot.value).resolve("src/Service.kt")),
            )
            .refined()
    }

    @Test
    fun `errors carry one-based positions in source order without warnings`() {
        val observed =
            assertInstanceOf<EditedSourceErrorObservation.Observed>(
                EditedSourceErrors.observe(
                    text,
                    listOf(
                        fact(text.indexOf("missing"), DiagnosticSeverity.ERROR, "UNRESOLVED_REFERENCE"),
                        fact(0, DiagnosticSeverity.WARNING, "UNUSED"),
                        fact(0, DiagnosticSeverity.ERROR, "FIRST"),
                    ),
                )
            )

        assertEquals(
            listOf("FIRST" to (1 to 1), "UNRESOLVED_REFERENCE" to (4 to 12)),
            observed.errors.all.map { it.code.value to (it.position.line to it.position.column) },
        )
    }

    @Test
    fun `warnings alone explain nothing`() {
        assertEquals(
            EditedSourceErrorObservation.NoErrors,
            EditedSourceErrors.observe(text, listOf(fact(0, DiagnosticSeverity.WARNING, "UNUSED"))),
        )
    }

    @Test
    fun `a position outside the text proves another source`() {
        assertEquals(
            EditedSourceErrorObservation.Unavailable,
            EditedSourceErrors.observe(text, listOf(fact(text.length + 1, DiagnosticSeverity.ERROR, "MOVED"))),
        )
    }

    private fun fact(start: Int, severity: DiagnosticSeverity, code: String): DiagnosticFact =
        DiagnosticFact.fromBoundary(scope, scope.files.single(), start, start + 1, severity, code, "Message.").refined()

    private fun <T, F> Refinement<T, F>.refined(): T = assertInstanceOf<Refinement.Refined<T>>(this).value
}
