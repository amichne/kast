import conventions.VerifyJsonContractsTask
import conventions.jsoncontracts.JsonContractAllowance
import conventions.jsoncontracts.JsonContractBaselineDocument
import conventions.jsoncontracts.JsonContractEvidence
import conventions.jsoncontracts.JsonContractReport
import conventions.syntax.KotlinScanRequest
import conventions.jsoncontracts.JsonContractViolation
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlinx.serialization.KSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class KotlinScanTaskTest {
    @TempDir lateinit var root: Path

    @Test
    fun `both root gates run isolated syntax verification and reject changed contracts`() {
        val runner = fixture()
        val source = root.resolve("src/main/kotlin/Contract.kt")
        source.parent.createDirectories()
        source.writeText(
            """
            import kotlinx.serialization.Serializable
            import kotlinx.serialization.encodeToString
            import kotlinx.serialization.json.Json
            @Serializable data class Contract(val status: String)
            fun encode() = Json.encodeToString(Contract("ready"))
            """
                .trimIndent()
        )
        val ignored = root.resolve("build-logic/.kotlin/Unparsed.kt")
        ignored.parent.createDirectories()
        ignored.writeText("fun broken( {")
        baseline(emptyList())
        val accepted = runner.withArguments("check", "--configuration-cache", "--console=plain").build()
        assertEquals(TaskOutcome.SUCCESS, accepted.task(":verifyJsonContracts")?.outcome)
        assertEquals(JsonContractEvidence.KOTLIN_PSI_SYNTAX, report().evidence)
        assertTrue(report().violations.isEmpty())

        source.writeText(
            "import kotlinx.serialization.json.buildJsonObject\nfun encode() = buildJsonObject { put(\"status\", \"ready\") }"
        )
        runner.withArguments("check", "--configuration-cache", "--console=plain").buildAndFail()
        val finding = report().findings.single()
        assertTrue(report().violations.single() is JsonContractViolation.Unapproved)
        baseline(
            listOf(JsonContractAllowance(finding.fingerprint, finding.count, "Exact isolated negative test fixture."))
        )
        runner.withArguments("check", "--configuration-cache", "--console=plain").build()
        val before = root.resolve("config/json-contracts/baseline.json").readText()
        source.writeText(
            source.readText().replace("put(\"status\", \"ready\")", "put(\"status\", \"ready\"); put(\"extra\", true)")
        )
        val rejected =
            runner.withArguments("productBuildGate", "--configuration-cache", "--console=plain").buildAndFail()
        assertEquals(TaskOutcome.FAILED, rejected.task(":verifyJsonContracts")?.outcome)
        assertTrue(report().violations.any { it is JsonContractViolation.Unapproved })
        assertTrue(report().violations.any { it is JsonContractViolation.StaleAllowance })
        assertEquals(before, root.resolve("config/json-contracts/baseline.json").readText())
        assertFalse(root.resolve("build/reports/json-contracts/report.json").readText().contains("ready"))
    }

    @Test
    fun `a source module named build is scanned while gradle project outputs stay excluded`() {
        val runner = fixture()
        write("topology/build/build.gradle.kts", "")
        write("build/Output.kt", "fun broken( {")
        write("topology/build/build/Output.kt", "fun broken( {")
        write(
            "topology/build/src/main/kotlin/Contract.kt",
            "import kotlinx.serialization.json.buildJsonObject\nfun encode() = buildJsonObject { put(\"status\", \"ready\") }",
        )
        baseline(emptyList())
        val rejected = runner.withArguments("check", "--configuration-cache", "--console=plain").buildAndFail()
        assertEquals(TaskOutcome.FAILED, rejected.task(":verifyJsonContracts")?.outcome)
        assertEquals(
            listOf("topology/build/src/main/kotlin/Contract.kt"),
            report().findings.map { it.fingerprint.path },
        )
        assertTrue(report().violations.single() is JsonContractViolation.Unapproved)
    }

    @Test
    fun `a nested git checkout is another repository and is not scanned`() {
        val runner = fixture()
        val manual =
            "import kotlinx.serialization.json.buildJsonObject\nfun encode() = buildJsonObject { put(\"status\", \"ready\") }"
        write(".claude/worktrees/agent/.git", "gitdir: /elsewhere/.git/worktrees/agent\n")
        write(".claude/worktrees/agent/src/main/kotlin/Copy.kt", "fun broken( {")
        write("vendor/checkout/.git/HEAD", "ref: refs/heads/main\n")
        write("vendor/checkout/src/main/kotlin/Vendor.kt", manual)
        write("gitless/src/main/kotlin/Contract.kt", manual)
        baseline(emptyList())
        val rejected = runner.withArguments("check", "--configuration-cache", "--console=plain").buildAndFail()
        assertEquals(TaskOutcome.FAILED, rejected.task(":verifyJsonContracts")?.outcome)
        assertEquals(listOf("gitless/src/main/kotlin/Contract.kt"), report().findings.map { it.fingerprint.path })
    }

    @Test
    fun `both root gates reject an open form until its exact count is recorded`() {
        val runner = fixture()
        baseline(emptyList())
        write("src/main/kotlin/Open.kt", "fun f(a: Int?): Int? { val x = a ?: return null; return x }")
        for (gate in listOf("check", "productBuildGate")) {
            val rejected = runner.withArguments(gate, "--configuration-cache", "--console=plain").buildAndFail()
            assertEquals(TaskOutcome.FAILED, rejected.task(":verifyClosedFlow")?.outcome)
            assertTrue(rejected.output.contains("src/main/kotlin/Open.kt:1"))
        }
        write("config/closed-flow/baseline.tsv", "src/main/kotlin/Open.kt\tDISCARDS_REASON\t1\n")
        val accepted = runner.withArguments("check", "--configuration-cache", "--console=plain").build()
        assertEquals(TaskOutcome.SUCCESS, accepted.task(":verifyClosedFlow")?.outcome)
    }

    @Test
    fun `only the prohibited programs of the ratchet and the evals are not scanned`() {
        val runner = fixture()
        baseline(emptyList())
        val open = "fun f(a: Int?): Int? { val x = a ?: return null; return x }"
        write("config/build-rules/kotlin/reject/Open.kt", open)
        write("config/build-rules/changes/Open.kt", open)
        runner.withArguments("check", "--configuration-cache", "--console=plain").build()
        write("config/build-rules/kotlin/accept/Open.kt", open)
        val rejected = runner.withArguments("check", "--configuration-cache", "--console=plain").buildAndFail()
        assertTrue(rejected.output.contains("config/build-rules/kotlin/accept/Open.kt:1"))
        assertFalse(rejected.output.contains("config/build-rules/kotlin/reject/Open.kt"))
        assertFalse(rejected.output.contains("config/build-rules/changes/Open.kt"))
    }

    private fun write(path: String, text: String) {
        val file = root.resolve(path)
        file.parent.createDirectories()
        file.writeText(text)
    }

    private fun fixture(): GradleRunner {
        val taskClasspath =
            listOf(
                    VerifyJsonContractsTask::class.java,
                    KotlinScanRequest::class.java,
                    Json::class.java,
                    KSerializer::class.java,
                )
                .map { Path.of(it.protectionDomain.codeSource.location.toURI()).toString() }
        val parserClasspath = System.getProperty("kast.jsonContractParserClasspath").split(java.io.File.pathSeparator)
        root.resolve("settings.gradle").writeText("rootProject.name = 'kotlin-scan-fixture'\n")
        root
            .resolve("build.gradle")
            .writeText(
                """
            buildscript { dependencies { classpath files(${groovyPaths(taskClasspath)}) } }
            apply plugin: 'base'
            def parser = files(${groovyPaths(parserClasspath)})
            conventions.KotlinScanVerificationKt.registerJsonContractVerification(project, parser)
            conventions.KotlinScanVerificationKt.registerClosedFlowVerification(project, parser)
            tasks.register('productBuildGate')
        """
                    .trimIndent()
            )
        write("config/closed-flow/baseline.tsv", "")
        return GradleRunner.create().withProjectDir(root.toFile())
    }

    private fun groovyPaths(paths: List<String>): String =
        paths.joinToString(",") {
            "'" + it.replace("\\", "\\\\").replace("'", "\\'") + "'"
        }

    private fun baseline(allowances: List<JsonContractAllowance>) {
        val file = root.resolve("config/json-contracts/baseline.json")
        file.parent.createDirectories()
        file.writeText(Json.encodeToString(JsonContractBaselineDocument(1, allowances)))
    }

    private fun report(): JsonContractReport =
        Json.decodeFromString(root.resolve("build/reports/json-contracts/report.json").readText())
}
