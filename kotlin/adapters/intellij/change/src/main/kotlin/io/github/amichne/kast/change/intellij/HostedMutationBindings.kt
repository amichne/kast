package io.github.amichne.kast.change.intellij

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.project.Project
import io.github.amichne.kast.change.apply.LiveMutationAuthority
import io.github.amichne.kast.change.apply.LiveRecoveryAuthority
import io.github.amichne.kast.change.apply.LiveSourceWriteResult
import io.github.amichne.kast.change.apply.MutationDurabilityBarrier
import io.github.amichne.kast.change.apply.SourceObservationResult
import io.github.amichne.kast.change.contract.LiveAddDeclarationCompiler
import io.github.amichne.kast.change.contract.LiveReplaceBodyCompiler
import io.github.amichne.kast.change.recovery.AddDeclarationRollbackResult
import io.github.amichne.kast.change.recovery.EditFilePort
import io.github.amichne.kast.change.recovery.RecoverySourceObservation
import io.github.amichne.kast.change.verify.EditedSourceErrorObservation
import io.github.amichne.kast.change.verify.LiveAddDeclarationVerifier
import io.github.amichne.kast.change.verify.LiveReplaceBodyVerifier
import io.github.amichne.kast.diagnostic.contract.DiagnosticOperations
import io.github.amichne.kast.evidence.contract.RecoverySourcePath
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedPreWriteObservation
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedSemanticReadContext

/** Bind reads for the lifetime of the supplied context. No project discovery or new read admission occurs here. */
fun bindAddDeclarationCompiler(project: Project, context: HostedSemanticReadContext): LiveAddDeclarationCompiler =
    LiveAddDeclarationCompiler { selector, input ->
        HostedLiveAddDeclarationCompiler.compile(
            project = project,
            context = context,
            selector = selector,
            input = input,
        )
    }

fun bindReplaceBodyCompiler(project: Project, context: HostedSemanticReadContext): LiveReplaceBodyCompiler =
    LiveReplaceBodyCompiler { selector, input ->
        HostedLiveReplaceBodyCompiler.compile(project = project, context = context, selector = selector, input = input)
    }

fun bindAddDeclarationVerifier(project: Project, context: HostedSemanticReadContext): LiveAddDeclarationVerifier =
    LiveAddDeclarationVerifier { plan, postimage, replay ->
        HostedLiveAddDeclarationVerifier.verify(
            project = project,
            context = context,
            plan = plan,
            expectedPostimage = postimage,
            replay = replay,
        )
    }

fun bindReplaceBodyVerifier(project: Project, context: HostedSemanticReadContext): LiveReplaceBodyVerifier =
    LiveReplaceBodyVerifier { plan, postimage, diagnostics ->
        HostedLiveReplaceBodyVerifier.verify(
            project = project,
            context = context,
            plan = plan,
            expectedPostimage = postimage,
            diagnostics = diagnostics,
        )
    }

/** Compiler errors of the edited file in the supplied read. This is an explanation, never verification evidence. */
suspend fun observeEditedSourceErrors(
    project: Project,
    context: HostedSemanticReadContext,
    file: SymbolDiscoveryFileIdentity.Workspace,
    diagnostics: DiagnosticOperations,
): EditedSourceErrorObservation = HostedEditedSourceErrors.observe(project, context, file, diagnostics)

/** Exact current bytes and writability of one edit target. It grants no write capability. */
fun observeChangeSource(
    project: Project,
    file: SymbolDiscoveryFileIdentity.Workspace,
    limits: ReadLimits,
): SourceObservationResult = IntellijMutationSourceObserver(project).observe(file, limits)

/** Hosted writes consume the original IDE observation. The observer alone cannot write. */
fun interface HostedMutationWriter {
    fun write(
        authority: LiveMutationAuthority,
        observation: HostedPreWriteObservation,
        durability: MutationDurabilityBarrier,
    ): LiveSourceWriteResult
}

fun bindHostedMutationWriter(project: Project): HostedMutationWriter = HostedLiveSourceWriter(project)

interface HostedRecoverySource {
    fun observe(
        source: RecoverySourcePath,
        limits: ReadLimits,
    ): Refinement<RecoverySourceObservation, LiveRecoverySourceFailure>

    fun rollback(authority: LiveRecoveryAuthority, observation: HostedPreWriteObservation): AddDeclarationRollbackResult
}

fun bindHostedRecoverySource(project: Project): HostedRecoverySource = HostedLiveSourceRecovery(project)

/** The file of a started edit. [guard] permits at most one write, and only while its read is current. */
fun bindHostedEditFile(
    project: Project,
    source: RecoverySourcePath,
    guard: HostedPreWriteObservation,
    limits: ReadLimits,
): EditFilePort =
    HostedEditFile(
        project = project,
        path = PathManager.getSystemDir().fileSystem.getPath(source.value),
        guard = guard,
        limits = limits,
    )
