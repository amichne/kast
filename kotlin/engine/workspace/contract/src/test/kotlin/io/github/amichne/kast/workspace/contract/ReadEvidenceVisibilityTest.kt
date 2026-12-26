package io.github.amichne.kast.workspace.contract

import io.github.amichne.kast.kernel.EvidenceGeneration
import io.github.amichne.kast.kernel.Refinement
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Path
import kotlin.io.path.writeText
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Compile as a separate module. No friend paths, fixture dependencies or Gradle test classpath. */
class ReadEvidenceVisibilityTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `a consumer compares published evidence and handles every refusal`() {
        val _ =
            compile(
                ExitCode.OK,
                """
                fun current(a: SemanticReadLease, b: SemanticReadLease) =
                    a.workspaceRoot == b.workspaceRoot && a.generation >= b.generation
                fun later(a: EvidenceGeneration, b: EvidenceGeneration) =
                    SemanticReadRevisionKey.published(a).compareTo(SemanticReadRevisionKey.published(b))
                fun describe(failure: LiveReadEvidenceFailure): String = when (failure) {
                    LiveReadEvidenceFailure.INVALID_ROOT -> "root"
                    LiveReadEvidenceFailure.INVALID_EPOCH -> "epoch"
                    LiveReadEvidenceFailure.UNSUPPORTED_VERSION -> "version"
                }
                """
                    .trimIndent(),
            )
    }

    @Test
    fun `a consumer cannot replace published evidence with a live epoch or omit a refusal`() {
        reject(
            "ARGUMENT_TYPE_MISMATCH" to
                "fun swap(root: CanonicalWorkspaceRoot, live: LiveReadEvidence) = SemanticReadLease(root, live.epoch)",
            "NO_ELSE_IN_WHEN" to
                "fun partial(x: LiveReadEvidenceFailure) = when (x) { LiveReadEvidenceFailure.INVALID_ROOT -> 0 }",
            "INVISIBLE_REFERENCE" to "fun manufacture() = EvidenceGeneration(-1L)",
            "INVISIBLE_REFERENCE" to "fun mixed(x: CompleteFields<Int, String>) = x.generation",
            "INVISIBLE_REFERENCE" to "fun scalar(x: GenerationField) = x.admit()",
            "OPT_IN_USAGE_ERROR" to "fun probe(k: SemanticReadRevisionKey) = CanonicalMaterial.build { append(k) }",
            "OPT_IN_USAGE_ERROR" to "fun publish(g: PositiveGeneration) = PublishedFields(0, g)",
            "UNRESOLVED_REFERENCE" to "fun alter(x: CompleteFields<Int, String>) = x.copy(live = null)",
            "OPT_IN_USAGE_ERROR" to "fun issue(g: EvidenceGeneration) = GenerationField.published(g)",
            "OPT_IN_USAGE_ERROR" to "fun consume(x: CompleteFields<Int, String>) = x.readBasis()",
            "UNRESOLVED_REFERENCE" to "fun project(g: EvidenceGeneration) = g.value",
            "UNRESOLVED_REFERENCE" to "fun parse() = EvidenceGeneration.parse(-1L)",
            "UNRESOLVED_REFERENCE" to "fun codec() = EvidenceGeneration.serializer()",
            "UNRESOLVED_REFERENCE" to "fun revision(k: SemanticReadRevisionKey) = k.value",
            "INVISIBLE_REFERENCE" to "fun read() = EvidenceGeneration.read(1L)",
            "INVISIBLE_REFERENCE" to "fun encoded(g: EvidenceGeneration) = g.encoded()",
            "INVISIBLE_REFERENCE" to "fun text(k: SemanticReadRevisionKey) = k.text()",
            "INVISIBLE_REFERENCE" to "fun forgeKey() = SemanticReadRevisionKey(\"-1\")",
            "ARGUMENT_TYPE_MISMATCH" to "fun epoch(e: IdeReadEpochRevision) = SemanticReadRevisionKey.published(e)",
        )
    }

    private fun reject(vararg attempts: Pair<String, String>) {
        val output = compile(ExitCode.COMPILATION_ERROR, attempts.joinToString("\n") { it.second })
        val diagnostic = Regex("""Consumer\.kt:(\d+):\d+: error: \[([A-Z_]+)]""")
        val observed = diagnostic.findAll(output).map { it.groupValues[1].toInt() to it.groupValues[2] }.toList()
        val first = imports.lines().size + 1
        assertEquals(attempts.mapIndexed { index, attempt -> first + index to attempt.first }, observed, output)
    }

    private fun compile(expected: ExitCode, body: String): String {
        val source = directory.resolve("Consumer.kt")
        source.writeText("$imports\n$body\n")
        val dependencies =
            listOf(
                    Unit::class.java,
                    Refinement::class.java,
                    EvidenceGeneration::class.java,
                    SemanticReadLease::class.java,
                )
                .joinToString(File.pathSeparator) { File(it.protectionDomain.codeSource.location.toURI()).path }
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
                        "detached_consumer",
                        "-Xrender-internal-diagnostic-names",
                        "-d",
                        directory.resolve("classes").toString(),
                        source.toString(),
                    )
            }
        val diagnostics = output.toString(Charsets.UTF_8)
        assertEquals(expected, status, diagnostics)
        return diagnostics
    }

    private val imports =
        """
        package external
        import io.github.amichne.kast.workspace.contract.*
        import io.github.amichne.kast.kernel.*
        import io.github.amichne.kast.evidence.read.*
        """
            .trimIndent()
}
