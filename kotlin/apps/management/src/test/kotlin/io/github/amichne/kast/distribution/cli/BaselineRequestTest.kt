package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.baseline.BaselineComponentKind
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** The argument vectors that the Go Control sends. Each one has one meaning, and nothing else is a request. */
class BaselineRequestTest {
    private val root = Path.of("/work")
    private val file = Path.of("/work/document")

    @Test
    fun `each request of a replacement has its own operands`() {
        val released = setOf(BaselineComponentKind.GRADLE_MODULES, BaselineComponentKind.WORKSPACE_INDEX)
        for ((arguments, request) in
            listOf(
                "assess /work /work/document" to BaselineRequest.Assess(root, file),
                "assess /work /work/document GRADLE_MODULES WORKSPACE_INDEX" to
                    BaselineRequest.Assess(root, file, released),
                "import /work /work/document 5 keep" to import(ExistingSnapshot.KEEP),
                "import /work /work/document 5 replace" to import(ExistingSnapshot.REPLACE),
                "vacate /work check workspace" to
                    BaselineRequest.Vacate(root, VacancyMode.CHECK, VacancyScope.WORKSPACE),
                "vacate /work stop gradle-home" to
                    BaselineRequest.Vacate(root, VacancyMode.STOP, VacancyScope.GRADLE_HOME),
                "retire /work" to BaselineRequest.Retire(root),
                "discard /work" to BaselineRequest.Discard(root),
            )) assertEquals(request, parse(arguments), arguments)
    }

    @Test
    fun `an incomplete or unknown request is rejected`() {
        for (arguments in
            listOf(
                "assess /work /work/document MODULES",
                "import /work /work/document 5",
                "import /work /work/document 5 merge",
                "vacate /work stop",
                "vacate /work force gradle-home",
                "retire",
                "retire /work now",
                "discard work",
            )) assertThrows(ManagementRejected::class.java) { parse(arguments) }
    }

    private fun import(existing: ExistingSnapshot) =
        BaselineRequest.Import(workspace = root, document = file, expandedBytes = 5, existing = existing)

    private fun parse(arguments: String) = BaselineRequest.parse(listOf("--internal-baseline") + arguments.split(" "))
}
