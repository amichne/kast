package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.CliBoundaryExitStatus
import io.github.amichne.kast.cli.boundaryExit
import io.github.amichne.kast.cli.direct.InstalledToolAdmission
import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.cli.rpc.InvocationRecordKind
import io.github.amichne.kast.cli.rpc.QueryCostPlanFailure
import io.github.amichne.kast.cli.rpc.QueryCostPlanReply
import io.github.amichne.kast.cli.rpc.ToolRpcFailure
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.cli.rpc.costAdvice
import io.github.amichne.kast.cli.rpc.presentToolRpcExit
import io.github.amichne.kast.coordinator.CoordinatorOperationalLimits
import io.github.amichne.kast.coordinator.query.AdmittedPublicTool
import io.github.amichne.kast.coordinator.query.PublicToolCanonical
import io.github.amichne.kast.coordinator.query.PublicToolContract
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.nio.channels.Channels
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.system.exitProcess
import kotlinx.serialization.json.Json

/** Public shell adapter. Metadata and admission precede installation composition. */
object KastPublicCliMain {
    @JvmStatic
    fun main(args: Array<String>) {
        exitProcess(
            run { input, directory ->
                preparePublicCli(args.toList(), input, directory, diagnostic = System.err::println)
            }
        )
    }

    internal fun coordinated(
        args: Array<String>,
        installation: Path,
        environment: Map<String, String>,
    ): Nothing {
        val started = System.nanoTime()
        val exit = run { input, directory ->
            if (args.firstOrNull() == "workspace")
                preparePublicHook(args.toList(), input, System.err::println) { root, wait ->
                    coordinatedHookPreparation(installation, environment, root, wait, System.err::println)
                }
            else
                preparePublicCli(
                    args.toList(),
                    input,
                    directory,
                    session = { workspace ->
                        coordinatedPublicSession(installation, workspace, environment)
                    },
                    diagnostic = System.err::println,
                    git = AffectedProcessGit(environment)::at,
                )
        }
        io.github.amichne.kast.distribution.cli.ControlStageTrace.record(
            io.github.amichne.kast.distribution.cli.ControlStage.END_TO_END,
            if (exit == 0) io.github.amichne.kast.distribution.cli.ControlStageOutcome.COMPLETED
            else io.github.amichne.kast.distribution.cli.ControlStageOutcome.REJECTED,
            started,
        )
        exitProcess(exit)
    }

    private fun run(prepare: (InputStream, Path) -> PublicPreparedOutput): Int {
        val output = Channels.newOutputStream(FileOutputStream(FileDescriptor.out).channel)
        return runPublicCliInvocation({ prepare(PublicStdin(), Path.of("").toAbsolutePath()) }, output).code
    }
}

/**
 * On Java 21 the channel stream's readNBytes(Int) seeks even when stdin is a pipe. FilterInputStream inherits
 * InputStream's bounded read loop and delegates each read to the interruptible channel without reading ahead.
 */
private class PublicStdin : FilterInputStream(Channels.newInputStream(FileInputStream(FileDescriptor.`in`).channel))

internal fun nativeControlEnvironment(): Map<String, String> = System.getenv()

private fun helpOutput(help: String): PublicPreparedOutput =
    PublicPreparedOutput(help.trimEnd(), PublicShellExit.COMPLETE, PublicOutputContent.HELP)

internal fun preparePublicCli(
    argv: List<String>,
    input: InputStream,
    directory: Path,
    session: (Path) -> KastDirectToolSession? = { root ->
        val environment = System.getenv()
        KastDirectToolSession.installed(root, environment)
    },
    invoke: (KastDirectToolSession, AdmittedPublicTool) -> PublicPreparedOutput = ::invokeInstalledPublic,
    diagnostic: (String) -> Unit = {},
    jqExecutor: PublicJqExecutor = PublicJqWorkers.process,
    /** git in a workspace root, with the caller's environment. */
    git: (Path) -> AffectedGit = AffectedProcessGit(nativeControlEnvironment())::at,
    today: () -> LocalDate = ::utcDate,
): PublicPreparedOutput =
    if (argv.firstOrNull() in setOf("hook", "workspace")) preparePublicHook(argv, input, diagnostic)
    else
        when (val parsed = parsePublicCliArguments(argv)) {
            is Refinement.Rejected -> rejectArguments(argv, parsed.failure, diagnostic)
            is Refinement.Refined ->
                prepareProjectedPublicCli(parsed.value, jqExecutor, diagnostic) {
                    when (val command = parsed.value) {
                        is PublicCliCommand.Help -> helpOutput(publicCliHelp(command.command))
                        is PublicCliCommand.NamespaceHelp -> helpOutput(publicCliHelp(command.namespace.commands))
                        is PublicCliCommand.Describe -> preparePublicDescriptor(command)
                        is PublicCliCommand.DescribeAgent -> describeAgentCommand(command)
                        is PublicCliCommand.DeclaredEffectsCheck ->
                            prepareDeclaredEffectsCheck(command, directory, session)
                        is PublicCliCommand.RuleCheck ->
                            prepareRuleCheck(command, directory, session, today) { rejectInput(it, diagnostic) }
                        is PublicCliCommand.RuleBaseline -> prepareRuleBaseline(command, directory, session, diagnostic)
                        is PublicCliCommand.PlanCallReplacement ->
                            PublicCallReplacementPlan(
                                    directory = directory,
                                    session = session,
                                    today = today,
                                    diagnostic = diagnostic,
                                )
                                .prepare(command, input)
                        is PublicCliCommand.RestoreEdit -> prepareEditRestore(command, directory, session)
                        is PublicCliCommand.Inspect -> prepareInspection(command, directory, session, diagnostic)
                        is PublicCliCommand.Sites -> prepareSites(command, directory, session)
                        is PublicCliCommand.Affected -> prepareAffected(command, directory, session, git)
                        is PublicCliCommand.Impact -> prepareImpact(command, directory, session)
                        is PublicCliCommand.Callers -> prepareCallers(command, directory, session)
                        is PublicCliCommand.Query ->
                            prepareQuery(
                                command.input,
                                input,
                                directory,
                                diagnostic,
                                command.identity,
                            ) { admitted ->
                                prepareInstalledQuery(command, directory, admitted, session, invoke)
                            }
                        is PublicCliCommand.Plan -> prepareQueryPlan(command, input, directory, diagnostic)
                    }
                }
        }

private fun prepareQueryPlan(
    command: PublicCliCommand.Plan,
    input: InputStream,
    directory: Path,
    diagnostic: (String) -> Unit,
): PublicPreparedOutput =
    prepareQuery(
        command.input,
        input,
        directory,
        diagnostic,
        use = ::preparePlan,
    )

private fun rejectArguments(
    argv: List<String>,
    failure: PublicCliArgumentFailure,
    diagnostic: (String) -> Unit,
): PublicPreparedOutput {
    diagnostic(publicCliArgumentDiagnostic(failure))
    return publicUsageRejection(argv)
}

private fun preparePublicDescriptor(command: PublicCliCommand.Describe): PublicPreparedOutput {
    val descriptor = describePublicCli(command)
    val rejected =
        descriptor is PublicCliDescriptor.SchemaPage && descriptor.value.content is PublicSchemaPageReply.Rejected
    return PublicPreparedOutput(
        encodePublicCliDescriptor(descriptor),
        if (rejected) PublicShellExit.INPUT else PublicShellExit.COMPLETE,
    )
}

private fun prepareInstalledQuery(
    command: PublicCliCommand.Query,
    directory: Path,
    admitted: AdmittedPublicTool,
    session: (Path) -> KastDirectToolSession?,
    invoke: (KastDirectToolSession, AdmittedPublicTool) -> PublicPreparedOutput,
): PublicPreparedOutput {
    val root =
        try {
            when (val selection = command.workspace) {
                PublicCliWorkspace.Current -> directory
                is PublicCliWorkspace.Selected -> directory.resolve(selection.path).normalize()
            }
        } catch (_: InvalidPathException) {
            return publicFailure(ToolRpcFailure.INVALID_ARGUMENTS)
        }
    val installed = session(root) ?: return publicFailure(ToolRpcFailure.CATALOG_UNAVAILABLE)
    return invoke(installed, admitted)
}

internal fun preparePlan(admitted: AdmittedPublicTool): PublicPreparedOutput {
    val canonical = admitted.canonical
    val request = (canonical as? PublicToolCanonical.Query)?.request
    val planned =
        if (request is QueryRunRequest.Run) QueryCostPlanReply.Planned(request, request.costAdvice())
        else QueryCostPlanReply.Rejected(QueryCostPlanFailure.RUN_REQUIRED)
    return PublicPreparedOutput(
        publicShellJson.encodeToString(QueryCostPlanReply.serializer(), planned),
        when (planned) {
            is QueryCostPlanReply.Planned -> PublicShellExit.COMPLETE
            is QueryCostPlanReply.Rejected -> PublicShellExit.INPUT
        },
    )
}

private fun prepareQuery(
    input: PublicCliInput,
    stdin: InputStream,
    directory: Path,
    diagnostic: (String) -> Unit,
    identity: PublicToolIdentity = PublicToolIdentity.QUERY_SYMBOLS,
    use: (AdmittedPublicTool) -> PublicPreparedOutput,
): PublicPreparedOutput {
    val request =
        when (val loaded = readPublicCliInput(input, stdin, identity, directory)) {
            is Refinement.Refined -> loaded.value
            is Refinement.Rejected -> return rejectInput(loaded.failure, diagnostic)
        }
    val admitted =
        when (val admission = PublicToolContract.admit(identity, request.arguments)) {
            is Refinement.Refined -> admission.value
            is Refinement.Rejected -> return preparePublicReply(ToolRpcReply.Rejected.publicInput(admission.failure))
        }
    return when (request) {
        is PublicCliRequest.Single -> use(admitted)
        is PublicCliRequest.QueryFile ->
            when (val run = admitQueryFileRun(admitted)) {
                is Refinement.Refined -> use(run.value)
                is Refinement.Rejected -> rejectInput(run.failure, diagnostic)
            }
    }
}

internal fun rejectInput(failure: PublicCliInputFailure, diagnostic: (String) -> Unit): PublicPreparedOutput {
    diagnostic(publicCliInputDiagnostic(failure))
    return when (failure) {
        is PublicInputReadFailure -> rejectUnread(failure)
        is RuleFileFailure.Unread -> rejectUnread(failure.reason)
        is RuleBaselineFailure.Unread -> rejectUnread(failure.reason)
        is InspectionProfileUnread -> rejectUnread(failure.reason)
        is RuleFileFailure,
        is RuleBaselineFailure,
        is RuleSarifFailure,
        is QueryFileFailure -> publicFailure(ToolRpcFailure.INVALID_ARGUMENTS)
    }
}

private fun rejectUnread(failure: PublicInputReadFailure): PublicPreparedOutput =
    when (failure) {
        PublicInputReadFailure.IO ->
            preparePublicReply(
                presentToolRpcExit(
                    PublicToolIdentity.QUERY_SYMBOLS,
                    boundaryExit(CliBoundaryExitStatus.TRANSPORT, "request-input-io"),
                )
            )
        PublicInputReadFailure.TOO_LARGE -> publicFailure(ToolRpcFailure.REQUEST_TOO_LARGE)
        PublicInputReadFailure.INVALID -> publicFailure(ToolRpcFailure.INVALID_ARGUMENTS)
    }

private fun invokeInstalledPublic(session: KastDirectToolSession, admitted: AdmittedPublicTool): PublicPreparedOutput =
    session.beginInvocation(InvocationRecordKind.RPC)?.use { invokePublicSession(session, admitted) }
        ?: publicFailure(ToolRpcFailure.OBSERVATION_UNAVAILABLE)

/** Public admission finishes before this function can receive a request. No automatic replay or drain exists. */
internal fun invokePublicSession(session: KastDirectToolSession, admitted: AdmittedPublicTool): PublicPreparedOutput =
    when {
        session.admission() != InstalledToolAdmission.AVAILABLE -> publicFailure(ToolRpcFailure.INSTALLATION_STOPPED)
        !session.supports(admitted.identity) -> publicFailure(ToolRpcFailure.UNKNOWN_TOOL)
        else ->
            when (val root = session.root()) {
                is CanonicalRootDiscovery.Rejected -> preparePublicReply(ToolRpcReply.Rejected.outOfScope(root.failure))
                is CanonicalRootDiscovery.Discovered -> {
                    prepareSessionExit(session.invokeAdmitted(admitted), admitted)
                }
            }
    }

private fun prepareSessionExit(exit: io.github.amichne.kast.cli.CliExit, admitted: AdmittedPublicTool) =
    preparePublicReply(
            presentToolRpcExit(admitted.identity, exit),
            elapsedGrant(admitted),
            classifier(admitted),
        )
        .withRuntimeExit(exit)

/** A controlled edit answers with a change run document; every other tool answers with a read document. */
private fun classifier(admitted: AdmittedPublicTool): (ToolRpcReply, PublicElapsedGrant) -> PublicShellExit =
    when (admitted.canonical) {
        is PublicToolCanonical.Change -> { reply, _ ->
            classifyChangeReply(reply)
        }
        is PublicToolCanonical.Query,
        is PublicToolCanonical.Source,
        is PublicToolCanonical.Diagnostics -> ::classifyPublicReply
    }

/** A runtime boundary rejection keeps its own exit status; every other exit keeps the reply's classification. */
internal fun PublicPreparedOutput.withRuntimeExit(exit: io.github.amichne.kast.cli.CliExit): PublicPreparedOutput =
    when (exit) {
        is io.github.amichne.kast.cli.CliExit.BoundaryRejected ->
            when (val cause = exit.cause) {
                io.github.amichne.kast.cli.CliFailureCause.Unspecified -> this
                is io.github.amichne.kast.cli.CliFailureCause.Runtime ->
                    copy(exit = classifyPublicRuntimeFailure(cause.rejection))
            }
        is io.github.amichne.kast.cli.CliExit.Complete,
        is io.github.amichne.kast.cli.CliExit.Qualified,
        is io.github.amichne.kast.cli.CliExit.OperationRejected,
        is io.github.amichne.kast.cli.CliExit.PublicInputRejected -> this
    }

internal fun elapsedGrant(admitted: AdmittedPublicTool): PublicElapsedGrant =
    when (val canonical = admitted.canonical) {
        is PublicToolCanonical.Query ->
            if (canonical.request.executionBudget?.maxElapsedMillis != null) PublicElapsedGrant.EXPLICIT
            else PublicElapsedGrant.ABSENT
        is PublicToolCanonical.Source ->
            if (canonical.request.executionBudget?.maxElapsedMillis != null) PublicElapsedGrant.EXPLICIT
            else PublicElapsedGrant.ABSENT
        is PublicToolCanonical.Change,
        is PublicToolCanonical.Diagnostics -> PublicElapsedGrant.ABSENT
    }

internal fun preparePublicReply(
    reply: ToolRpcReply,
    grant: PublicElapsedGrant = PublicElapsedGrant.ABSENT,
    classify: (ToolRpcReply, PublicElapsedGrant) -> PublicShellExit = ::classifyPublicReply,
): PublicPreparedOutput {
    val classified = classify(reply, grant)
    val text = publicShellJson.encodeToString(ToolRpcReply.serializer(), reply)
    return if (text.toByteArray(Charsets.UTF_8).size > CoordinatorOperationalLimits.maximumToolRpcResponseBytes) {
        val failure =
            presentToolRpcExit(
                PublicToolIdentity.QUERY_SYMBOLS,
                boundaryExit(CliBoundaryExitStatus.TRANSPORT, "response-output-limit"),
            )
        PublicPreparedOutput(publicShellJson.encodeToString(ToolRpcReply.serializer(), failure), PublicShellExit.IO)
    } else {
        val recovery =
            if (classified == PublicShellExit.COMPLETE && reply is ToolRpcReply.Complete)
                retainedJqRecovery(reply.document)
            else null
        PublicPreparedOutput(text, classified, recovery = recovery, answer = semanticAnswer(reply, classified))
    }
}

/** A document whose completeness fails classification is protocol evidence, never an answer to project. */
private fun semanticAnswer(reply: ToolRpcReply, classified: PublicShellExit): PublicSemanticAnswer =
    if (classified == PublicShellExit.PROTOCOL) PublicSemanticAnswer.ABSENT
    else
        when (reply) {
            is ToolRpcReply.Qualified -> PublicSemanticAnswer.PARTIAL
            is ToolRpcReply.RejectedDocument ->
                if (isSemanticRejection(reply.document)) PublicSemanticAnswer.REJECTED else PublicSemanticAnswer.ABSENT
            is ToolRpcReply.Catalog,
            is ToolRpcReply.Complete,
            is ToolRpcReply.Rejected -> PublicSemanticAnswer.ABSENT
        }

internal fun publicFailure(failure: ToolRpcFailure): PublicPreparedOutput =
    preparePublicReply(ToolRpcReply.Rejected(failure))

/**
 * A usage rejection writes its document only for a caller that selects machine output with `--json` or `--jq`. Any
 * other caller reads the stderr guidance alone. Both keep the input status.
 */
internal fun publicUsageRejection(argv: List<String>): PublicPreparedOutput =
    if (argv.any(::selectsMachineOutput)) publicFailure(ToolRpcFailure.INVALID_COMMAND)
    else PublicPreparedOutput("", PublicShellExit.INPUT, PublicOutputContent.ABSENT)

private fun selectsMachineOutput(argument: String): Boolean =
    argument == PublicCliFlag.JSON.spelling ||
        argument == PublicCliFlag.JQ.spelling ||
        argument.startsWith(PublicCliFlag.JQ.spelling + "=")

private val publicShellJson = Json { encodeDefaults = true }

/** The one place where Control reads the date. A waiver ends on it, so the date is the same on each machine. */
private fun utcDate(): LocalDate = LocalDate.now(ZoneOffset.UTC)
