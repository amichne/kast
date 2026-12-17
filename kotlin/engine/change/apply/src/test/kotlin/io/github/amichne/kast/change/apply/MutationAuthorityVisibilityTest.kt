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
    fun `a detached adapter can inspect permissions and typed preimages`(@TempDir directory: Path) {
        compile(
            directory,
            """
            package consumer
            import io.github.amichne.kast.change.apply.*
            import io.github.amichne.kast.change.contract.ChangePlan
            import io.github.amichne.kast.change.recovery.*
            import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord
            import io.github.amichne.kast.change.verify.*
            fun read(proof: HistoricalLiveChangeReceipt) = LiveChangeReceiptLookup.Found(proof).identity
            fun issue(db: LiveChangeReceiptStore, proof: VerifiedLiveAddDeclarationReceipt) = db.issueReceipt(proof)
            fun body(db: LiveChangeReceiptStore, proof: VerifiedLiveReplaceBodyReceipt) = db.issueReceipt(proof)
            fun current(authority: MutationAuthority) = authority.planId
            fun prepared(permission: PreparedMutation) = permission.recovery.record
            """
                .trimIndent(),
            emptyList(),
        )
    }

    @Test
    fun `no writer or historical record can bypass preparation and observation`(@TempDir directory: Path) {
        compile(
            directory,
            """
            package consumer
            import io.github.amichne.kast.change.apply.*
            import io.github.amichne.kast.change.contract.ChangePlan
            import io.github.amichne.kast.change.recovery.*
            import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord
            fun historical(plan: ChangePlan, record: MutationRecoveryRecord.AppliedWritesDurable) =
                MutationAuthority.restore(plan, record)
            fun skipAdmission(proof: PreparedAddDeclarationRecovery) =
                MutationAuthority.issue(error("no admission"), proof)
            fun skipPreparation(p: AddDeclarationRecoveryPreparation, record: MutationRecoveryRecord.PreWriteDurable) =
                PreparedAddDeclarationRecovery(p, record)
            fun skipRecording(p: PreparedAddDeclarationRecovery, record: MutationRecoveryRecord.AppliedWritesDurable) =
                AppliedAddDeclarationRecovery(p, record)
            fun rebind(p: PreparedMutation) = PreparedMutation(p.authority, p.recovery)
            fun skipObservation(p: PreparedMutation, write: AppliedSourceWrite, record: AppliedAddDeclarationRecovery) =
                AppliedUnverified.issue(p.authority, write, record)
            """
                .trimIndent(),
            listOf(
                Diagnostic(7, "UNRESOLVED_REFERENCE", "restore"),
                Diagnostic(9, "INVISIBLE_REFERENCE", "issue"),
                Diagnostic(11, "INVISIBLE_REFERENCE", "PreparedAddDeclarationRecovery"),
                Diagnostic(13, "INVISIBLE_REFERENCE", "AppliedAddDeclarationRecovery"),
                Diagnostic(14, "INVISIBLE_REFERENCE", "PreparedMutation"),
                Diagnostic(16, "INVISIBLE_REFERENCE", "issue"),
            ),
        )
    }

    @Test
    fun `only matching historical data can identify a receipt and it cannot issue a write`(@TempDir directory: Path) {
        compile(
            directory,
            """
            package consumer
            import io.github.amichne.kast.change.verify.*

            fun issue(wrong: ChangeReceiptIdentity, proof: HistoricalLiveChangeReceipt) =
                LiveChangeReceiptIssuance.Issued(wrong, proof)
            fun read(wrong: ChangeReceiptIdentity, proof: HistoricalLiveChangeReceipt) =
                LiveChangeReceiptLookup.Found(wrong, proof)
            fun fabricate(input: String) = ChangeReceiptIdentity.parse(input)
            fun leak(identity: ChangeReceiptIdentity) = identity.value
            fun token(input: String) = BodyExactReference.parse(input)
            fun expose(reference: BodyExactReference) = reference.value
            fun replay(store: LiveChangeReceiptStore, proof: HistoricalLiveAddDeclarationReceipt) = store.issueReceipt(proof)
            fun fabricateProof(proof: HistoricalLiveAddDeclarationReceipt) = VerifiedLiveAddDeclarationReceipt(proof)
            fun fabricateBody(proof: HistoricalLiveReplaceBodyReceipt) = VerifiedLiveReplaceBodyReceipt(proof)
            fun view(proof: HistoricalLiveChangeReceipt) = LiveReceiptEncoding.identity(proof)
            fun leakAdd(proof: HistoricalLiveAddDeclarationReceipt) = LiveAddDeclarationReceiptCodec.encode(proof)
            fun leakBody(proof: HistoricalLiveReplaceBodyReceipt) = LiveReplaceBodyReceiptCodec.encode(proof)
            fun substitute(write: io.github.amichne.kast.change.apply.LiveAppliedSourceWrite,
                recovery: io.github.amichne.kast.change.recovery.AppliedAddDeclarationRecovery,
                proof: CompleteLiveReplaceBodyVerification) =
                VerifiedLiveReplaceBodyReceipt.admit(write, recovery, proof, "exact:v2:unrelated")
            """
                .trimIndent(),
            listOf(
                Diagnostic(5, "ARGUMENT_TYPE_MISMATCH", "HistoricalLiveChangeReceipt"),
                Diagnostic(5, "TOO_MANY_ARGUMENTS", "Issued"),
                Diagnostic(7, "ARGUMENT_TYPE_MISMATCH", "HistoricalLiveChangeReceipt"),
                Diagnostic(7, "TOO_MANY_ARGUMENTS", "Found"),
                Diagnostic(8, "UNRESOLVED_REFERENCE", "parse"),
                Diagnostic(9, "UNRESOLVED_REFERENCE", "value"),
                Diagnostic(10, "UNRESOLVED_REFERENCE", "parse"),
                Diagnostic(11, "UNRESOLVED_REFERENCE", "value"),
                Diagnostic(12, "NONE_APPLICABLE", "candidates"),
                Diagnostic(13, "INVISIBLE_REFERENCE", "VerifiedLiveAddDeclarationReceipt"),
                Diagnostic(14, "INVISIBLE_REFERENCE", "VerifiedLiveReplaceBodyReceipt"),
                Diagnostic(15, "OPT_IN_USAGE_ERROR", "receipt document"),
                Diagnostic(16, "OPT_IN_USAGE_ERROR", "receipt document"),
                Diagnostic(17, "OPT_IN_USAGE_ERROR", "receipt document"),
                Diagnostic(21, "ARGUMENT_TYPE_MISMATCH", "ProjectedBodyVerification"),
                Diagnostic(21, "TOO_MANY_ARGUMENTS", "admit"),
            ),
        )
    }

    private data class Diagnostic(val line: Int, val name: String, val member: String)

    private fun compile(directory: Path, text: String, expected: List<Diagnostic>) {
        val source = directory.resolve("Consumer.kt")
        source.writeText(text)
        val output = ByteArrayOutputStream()
        val status =
            PrintStream(output).use { messages ->
                K2JVMCompiler()
                    .exec(
                        messages,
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
        val exit = if (expected.isEmpty()) ExitCode.OK else ExitCode.COMPILATION_ERROR
        assertEquals(exit, status, diagnostics)
        val errors = diagnostics.lineSequence().filter { "error:" in it }.toList()
        assertEquals(expected.size, errors.size, diagnostics)
        for (diagnostic in expected) {
            val pattern =
                Regex("""Consumer\.kt:${diagnostic.line}:\d+: error: \[${diagnostic.name}].*${diagnostic.member}""")
            assertTrue(errors.any(pattern::containsMatchIn), diagnostics)
        }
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
