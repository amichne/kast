package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.CliBoundaryExitStatus
import io.github.amichne.kast.cli.boundaryExit
import io.github.amichne.kast.cli.rpc.ToolRpcFailure
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.cli.rpc.presentToolRpcExit
import io.github.amichne.kast.coordinator.query.PublicToolContract
import io.github.amichne.kast.coordinator.query.PublicToolInputFailure
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Exact public admission for one recorded invocation, without a Host or semantic executor. */
@Serializable
internal data class ReplayAdmissionReceipt(
    val type: ReplayAdmissionType,
    val argv: List<String>,
    val stdin: String,
    /** Contract-defined dynamic field: PublicToolContract.encode owns this admitted public document. */
    val arguments: JsonElement? = null,
    val cause: String? = null,
    val stdout: String = "",
    val stderr: String = "",
    val exitStatus: Int = 0,
    val nativeCalls: Int = 0,
    val invocation: ReplayInvocation? = null,
)

@Serializable
internal enum class ReplayAdmissionType {
    ADMITTED,
    ARGUMENT_REJECTED,
    INPUT_REJECTED,
    PUBLIC_REJECTED,
    METADATA,
    FIXTURE_FILE_REJECTED,
}

/** A command that opens its own session is admitted with no query input to replay. */
private fun PublicCliCommand.RuleCheck.replay(
    argv: List<String>,
    stdin: String,
    directory: Path,
): ReplayAdmissionReceipt =
    replaySession(
        argv = argv,
        stdin = stdin,
        operation = ReplayOperation.RULE_CHECK,
        workspace = workspace,
        directory = directory,
    )

private fun replaySession(
    argv: List<String>,
    stdin: String,
    operation: ReplayOperation,
    workspace: PublicCliWorkspace,
    directory: Path,
): ReplayAdmissionReceipt =
    ReplayAdmissionReceipt(
        ReplayAdmissionType.ADMITTED,
        argv,
        stdin,
        invocation = ReplayInvocation(operation, replayWorkspace(workspace, directory)),
    )

internal fun replayAdmission(
    argv: List<String>,
    stdin: String = "",
    directory: Path = Path.of("").toAbsolutePath(),
): ReplayAdmissionReceipt =
    presentReplayReceipt(
        when (val parsed = parsePublicCliArguments(argv)) {
            is Refinement.Rejected ->
                replayRejection(
                    argv,
                    stdin,
                    ReplayAdmissionType.ARGUMENT_REJECTED,
                    parsed.failure.token,
                    publicUsageRejection(argv),
                    publicCliArgumentDiagnostic(parsed.failure),
                )
            is Refinement.Refined ->
                replayCommand(command = parsed.value, argv = argv, stdin = stdin, directory = directory)
        }
    )

private fun replayCommand(
    command: PublicCliCommand,
    argv: List<String>,
    stdin: String,
    directory: Path,
): ReplayAdmissionReceipt =
    when (command) {
        is PublicCliCommand.Query ->
            replayQueryAdmission(
                argv,
                stdin,
                directory,
                command.input,
                ReplayInvocation(ReplayOperation.EXECUTE, replayWorkspace(command.workspace, directory)),
            )
        is PublicCliCommand.Plan ->
            replayQueryAdmission(
                argv,
                stdin,
                directory,
                command.input,
                ReplayInvocation(ReplayOperation.PLAN, replayWorkspace(command.workspace, directory)),
            )
        is PublicCliCommand.DeclaredEffectsCheck ->
            replaySession(argv, stdin, ReplayOperation.DECLARED_EFFECTS_CHECK, command.workspace, directory)
        is PublicCliCommand.RuleCheck -> command.replay(argv, stdin, directory)
        is PublicCliCommand.PlanCallReplacement ->
            replaySession(
                argv = argv,
                stdin = stdin,
                operation = ReplayOperation.CALL_REPLACEMENT_PLAN,
                workspace = command.workspace,
                directory = directory,
            )
        is PublicCliCommand.RestoreEdit ->
            replaySession(
                argv = argv,
                stdin = stdin,
                operation = ReplayOperation.EDIT_RESTORE,
                workspace = command.workspace,
                directory = directory,
            )
        is PublicCliCommand.Sites -> replaySession(argv, stdin, ReplayOperation.SITES, command.workspace, directory)
        is PublicCliCommand.Affected ->
            replaySession(argv, stdin, ReplayOperation.AFFECTED, command.workspace, directory)
        is PublicCliCommand.Impact -> replaySession(argv, stdin, ReplayOperation.IMPACT, command.workspace, directory)
        is PublicCliCommand.Callers -> replaySession(argv, stdin, ReplayOperation.CALLERS, command.workspace, directory)
        is PublicCliCommand.Help,
        is PublicCliCommand.NamespaceHelp,
        is PublicCliCommand.Describe,
        is PublicCliCommand.DescribeAgent -> replayMetadata(argv, stdin, directory)
    }

/** Every published reply is one JSON document; a replay that is not one is a fixture failure. */
private fun presentReplayReceipt(receipt: ReplayAdmissionReceipt): ReplayAdmissionReceipt =
    if (receipt.stdout.isEmpty() || receipt.type == ReplayAdmissionType.METADATA) receipt
    else
        receipt.also {
            val _ = Json.parseToJsonElement(it.stdout)
        }

private fun replayQueryAdmission(
    argv: List<String>,
    stdin: String,
    directory: Path,
    input: PublicCliInput,
    invocation: ReplayInvocation,
): ReplayAdmissionReceipt {
    // The production reader accepts paths. The replay capability restricts those paths to fixture-owned files.
    val ownedInput =
        when (val owned = fixtureInput(directory, input)) {
            is Refinement.Refined -> owned.value
            is Refinement.Rejected ->
                return ReplayAdmissionReceipt(
                    type = ReplayAdmissionType.FIXTURE_FILE_REJECTED,
                    argv = argv,
                    stdin = stdin,
                    cause = owned.failure.name,
                    exitStatus = 2,
                )
        }
    return when (
        val loaded =
            readPublicCliInput(ownedInput, stdin.byteInputStream(), PublicToolIdentity.QUERY_SYMBOLS, directory)
    ) {
        is Refinement.Rejected ->
            replayRejection(
                argv = argv,
                stdin = stdin,
                type = ReplayAdmissionType.INPUT_REJECTED,
                cause = loaded.failure.toString(),
                prepared = replayInputReadFailure(loaded.failure),
                diagnostic = publicCliInputDiagnostic(loaded.failure),
            )
        is Refinement.Refined ->
            replayPublicAdmission(
                argv = argv,
                stdin = stdin,
                request = loaded.value.arguments,
                invocation = invocation,
            )
    }
}

private enum class FixtureInputFailure {
    FIXTURE_FILE_REQUIRED
}

private fun fixtureInput(directory: Path, input: PublicCliInput): Refinement<PublicCliInput, FixtureInputFailure> =
    when (input) {
        is PublicCliInput.File -> {
            val root = directory.toRealPath()
            val selected = root.resolve(input.path).normalize()
            if (fixtureOwnedFile(root, selected)) Refinement.Refined(PublicCliInput.File(selected.toString()))
            else Refinement.Rejected(FixtureInputFailure.FIXTURE_FILE_REQUIRED)
        }
        // The reader resolves the same path, so this check covers the file that it reads.
        is PublicCliInput.Bound ->
            when (val document = fixtureInput(directory, input.document)) {
                is Refinement.Refined -> Refinement.Refined(input)
                is Refinement.Rejected -> document
            }
        is PublicCliInput.Lowered,
        PublicCliInput.Stdin -> Refinement.Refined(input)
    }

private fun replayPublicAdmission(
    argv: List<String>,
    stdin: String,
    request: JsonObject,
    invocation: ReplayInvocation,
): ReplayAdmissionReceipt =
    when (val admitted = PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, request)) {
        is Refinement.Refined ->
            ReplayAdmissionReceipt(
                ReplayAdmissionType.ADMITTED,
                argv,
                stdin,
                arguments = PublicToolContract.encode(admitted.value),
                invocation = invocation,
            )
        is Refinement.Rejected ->
            replayRejection(
                argv,
                stdin,
                ReplayAdmissionType.PUBLIC_REJECTED,
                publicCause(admitted.failure),
                preparePublicReply(ToolRpcReply.Rejected.publicInput(admitted.failure)),
            )
    }

private fun replayInputReadFailure(failure: PublicCliInputFailure): PublicPreparedOutput =
    when (failure) {
        PublicInputReadFailure.IO ->
            preparePublicReply(
                presentToolRpcExit(
                    PublicToolIdentity.QUERY_SYMBOLS,
                    boundaryExit(CliBoundaryExitStatus.TRANSPORT, "request-input-io"),
                )
            )
        PublicInputReadFailure.INVALID,
        is RuleFileFailure,
        is QueryFileFailure -> publicFailure(ToolRpcFailure.INVALID_ARGUMENTS)
        PublicInputReadFailure.TOO_LARGE -> publicFailure(ToolRpcFailure.REQUEST_TOO_LARGE)
    }

private fun fixtureOwnedFile(root: Path, selected: Path): Boolean {
    if (!selected.startsWith(root)) return false
    var component = root
    for (part in root.relativize(selected)) {
        component = component.resolve(part)
        if (Files.isSymbolicLink(component)) return false
    }
    return Files.isRegularFile(selected) && selected.toRealPath().startsWith(root)
}

private fun publicCause(failure: PublicToolInputFailure): String =
    when (failure) {
        PublicToolInputFailure.SchemaMismatch -> "SCHEMA_MISMATCH"
        PublicToolInputFailure.SchemaRejected -> "SCHEMA_REJECTED"
        PublicToolInputFailure.SyntaxRejected -> "SYNTAX_REJECTED"
        is PublicToolInputFailure.SourceAnchor -> "SOURCE_ANCHOR"
        is PublicToolInputFailure.Parameter -> failure.rule.name
    }

private fun replayRejection(
    argv: List<String>,
    stdin: String,
    type: ReplayAdmissionType,
    cause: String,
    prepared: PublicPreparedOutput,
    diagnostic: String = "",
): ReplayAdmissionReceipt =
    ReplayAdmissionReceipt(
        type,
        argv,
        stdin,
        cause = cause,
        stdout =
            when (prepared.content) {
                PublicOutputContent.ABSENT -> ""
                PublicOutputContent.DOCUMENT,
                PublicOutputContent.HELP,
                is PublicOutputContent.Projection -> prepared.text + "\n"
            },
        stderr = if (diagnostic.isEmpty()) "" else diagnostic + "\n",
        exitStatus = prepared.exit.code,
    )

private val replayJson = Json { encodeDefaults = true }
