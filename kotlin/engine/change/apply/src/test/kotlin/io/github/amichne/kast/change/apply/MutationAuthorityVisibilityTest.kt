package io.github.amichne.kast.change.apply

import io.github.amichne.kast.change.contract.ChangePlan
import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord
import io.github.amichne.kast.kernel.Refinement
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Path
import kotlin.io.path.writeText
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Only production classes are on the consumer classpath. No friend paths. */
class MutationAuthorityVisibilityTest {
    @Test
    fun `an outside writer can inspect current permission but cannot derive it from history`(@TempDir directory: Path) {
        val source = directory.resolve("Consumer.kt")
        source.writeText(
            """
            package consumer
            import io.github.amichne.kast.change.apply.MutationAuthority
            import io.github.amichne.kast.change.contract.ChangePlan
            import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord
            fun current(authority: MutationAuthority) = authority.planId
            fun historical(plan: ChangePlan, record: MutationRecoveryRecord.AppliedWritesDurable) =
                MutationAuthority.restore(plan, record)
            """
                .trimIndent()
        )
        val output = ByteArrayOutputStream()
        val status =
            PrintStream(output).use {
                K2JVMCompiler()
                    .exec(
                        it,
                        "-no-stdlib",
                        "-no-reflect",
                        "-classpath",
                        dependencies,
                        "-jvm-target",
                        "25",
                        "-module-name",
                        "detached_writer",
                        "-Xrender-internal-diagnostic-names",
                        "-d",
                        directory.resolve("classes").toString(),
                        source.toString(),
                    )
            }
        val diagnostics = output.toString(Charsets.UTF_8)
        assertEquals(ExitCode.COMPILATION_ERROR, status, diagnostics)
        val errors = diagnostics.lineSequence().filter { "error:" in it }.toList()
        assertEquals(1, errors.size, diagnostics)
        assertTrue(
            Regex("""Consumer\.kt:7:\d+: error: \[UNRESOLVED_REFERENCE].*restore""").containsMatchIn(errors.single()),
            diagnostics,
        )
    }

    private val dependencies =
        listOf(
                Unit::class.java,
                Refinement::class.java,
                MutationAuthority::class.java,
                ChangePlan::class.java,
                MutationRecoveryRecord::class.java,
            )
            .joinToString(File.pathSeparator) { File(it.protectionDomain.codeSource.location.toURI()).path }
}
