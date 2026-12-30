package io.github.amichne.kast.runtime.hosted

import com.intellij.codeInspection.ex.InspectionProfileImpl
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.module.ModuleType
import io.github.amichne.kast.change.intellij.CleanedSource
import io.github.amichne.kast.change.intellij.CleanedSourceWrite
import io.github.amichne.kast.change.intellij.writeCleanedSources
import io.github.amichne.kast.diagnostic.intellij.inspection.FileCleanup
import io.github.amichne.kast.diagnostic.intellij.inspection.FileInspection
import io.github.amichne.kast.diagnostic.intellij.inspection.InspectedFiles
import io.github.amichne.kast.diagnostic.intellij.inspection.InspectionProfileSelection
import io.github.amichne.kast.diagnostic.intellij.inspection.InspectionPurpose
import io.github.amichne.kast.diagnostic.intellij.inspection.IntellijInspections
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.InspectionRunResult
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedPreWriteObservation
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedReadPublicationFixture
import java.nio.file.Files
import java.nio.file.Path

/** Runs the inspections that a profile names on real Kotlin files of an open project. */
@Suppress("AbstractClassCanBeConcreteClass")
abstract class NativeInspectionFixtureTest : NativeCallReplacementFixtureTest() {
    override fun getModuleType(): ModuleType<*> = JavaModuleType.getModuleType()

    /** A test project has no inspections until a test asks for them, and every other test expects none. */
    override fun setUp() {
        InspectionProfileImpl.INIT_INSPECTIONS = true
        super.setUp()
    }

    override fun tearDown() {
        try {
            super.tearDown()
        } finally {
            InspectionProfileImpl.INIT_INSPECTIONS = false
        }
    }

    protected fun source(text: String, name: String = "app/A.kt"): Path = sources(mapOf(name to text)).single()

    protected fun sources(texts: Map<String, String>): List<Path> {
        val fixture = fixture(texts)
        check(fixture.sourceProtocol().toString().isNotEmpty())
        val root = checkNotNull(getOrCreateProjectBaseDir().findFileByRelativePath("replacement/src")).toNioPath()
        return texts.keys.map { root.resolve(it) }
    }

    protected suspend fun inspect(
        files: List<Path>,
        profile: String,
        purpose: InspectionPurpose = InspectionPurpose.REPORT,
    ): InspectedFiles =
        when (val admitted = InspectionProfileSelection.admit(packetQueryText(profile), project)) {
            is Refinement.Refined ->
                IntellijInspections(project, ReadLimits.Default).inspect(files, admitted.value, purpose)
            is Refinement.Rejected -> error("The profile is not valid: ${admitted.failure}")
        }

    protected fun InspectedFiles.report(): InspectionRunResult = report(files, emptyList())

    protected fun InspectedFiles.edits(): List<CleanedSource> = files.flatMap { file ->
        when (file) {
            is FileInspection.NotInspected -> emptyList()
            is FileInspection.Inspected ->
                when (val cleanup = file.cleanup) {
                    FileCleanup.None -> emptyList()
                    is FileCleanup.Edited -> listOf(CleanedSource(file.path, cleanup.inspected, cleanup.cleaned))
                }
        }
    }

    protected fun currentRead(): HostedPreWriteObservation {
        val context = HostedReadPublicationFixture().context
        return when (val captured = context.prepareWriteObservation(context.authority.reference, context.model)) {
            is Refinement.Refined -> captured.value
            is Refinement.Rejected -> error("The fixture read is not current: ${captured.failure}")
        }
    }

    protected fun InspectedFiles.write(guard: HostedPreWriteObservation = currentRead()): CleanedSourceWrite =
        writeCleanedSources(project, edits(), guard)

    protected suspend fun cleaned(path: Path, profile: String): InspectedFiles {
        val inspected = inspect(listOf(path), profile, InspectionPurpose.CLEANUP)
        assertEquals(CleanedSourceWrite.Written(emptySet()), inspected.write())
        return inspected
    }

    protected fun InspectionRunResult.rules() = findings.values.map { it.problem.rule.value }

    protected fun InspectionRunResult.cleanups() = findings.values.map { "${it.problem.rule.value}:${it.cleanup.name}" }

    protected fun Path.text(): String = Files.readString(this)
}

/** A profile that runs exactly [rules], as a team writes one: every other inspection is off. */
internal fun profileOf(vararg rules: String, inner: String = ""): String =
    """
    <profile version="1.0" is_locked="true">
      <option name="myName" value="Team" />
      ${rules.joinToString("\n") { """<inspection_tool class="$it" enabled="true" level="WARNING" enabled_by_default="true">$inner</inspection_tool>""" }}
    </profile>
    """
        .trimIndent()
