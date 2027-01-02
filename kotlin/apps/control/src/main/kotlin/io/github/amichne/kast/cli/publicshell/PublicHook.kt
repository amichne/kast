package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.direct.ClientInstallationFailure
import io.github.amichne.kast.coordinator.DaemonOperationFailure
import io.github.amichne.kast.distribution.cli.SessionPreparationTrust
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationFailure
import io.github.amichne.kast.distribution.managed.CanonicalRoot
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.distribution.managed.CanonicalRootFailure
import io.github.amichne.kast.distribution.managed.CanonicalRootsBelow
import io.github.amichne.kast.distribution.managed.FilesystemCanonicalRootDiscovery
import io.github.amichne.kast.distribution.managed.canonicalRootsBelow
import io.github.amichne.kast.kernel.ElapsedTimeAllowance
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.IdeLifecycleStage
import java.io.InputStream
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal sealed interface HookWait {
    data object Configured : HookWait

    data object Background : HookWait

    data class Selected(val allowance: ElapsedTimeAllowance) : HookWait
}

@Serializable internal data class HookWaitDocument(val mode: HookWaitMode, val timeoutMillis: Long?)

@Serializable
internal enum class HookWaitMode {
    BOUNDED,
    INDEFINITE,
}

@Serializable
internal sealed interface HookPreparation {
    val wait: HookWaitDocument

    @Serializable @SerialName("ready") data class Ready(override val wait: HookWaitDocument) : HookPreparation

    @Serializable
    @SerialName("preparing")
    data class Preparing(
        val requestId: String,
        val host: String,
        val stage: IdeLifecycleStage,
        override val wait: HookWaitDocument,
    ) : HookPreparation
}

@Serializable private data class HookAccepted(val preparation: HookPreparation, val additionalContext: String)

@Serializable private data class HookContextOnly(val additionalContext: String)

@Serializable
private data class HookRejected(
    val failure: HookFailure,
    val cause: HookPreparationFailure? = null,
    @Required val type: String = "rejected",
)

@Serializable
internal sealed interface HookPreparationFailure {
    @Serializable
    @SerialName("installation")
    data class Installation(val failure: ClientInstallationFailure) : HookPreparationFailure

    @Serializable
    @SerialName("configuration")
    data class Configuration(val key: String, val failure: ConfigurationFailure) : HookPreparationFailure

    @Serializable @SerialName("stopped") data object Stopped : HookPreparationFailure

    @Serializable @SerialName("unproven") data object Unproven : HookPreparationFailure

    @Serializable @SerialName("native") data class Native(val failure: DaemonOperationFailure) : HookPreparationFailure

    @Serializable
    @SerialName("managed")
    data class Managed(val failure: io.github.amichne.kast.distribution.cli.ContainerFailure) : HookPreparationFailure

    @Serializable
    @SerialName("lifecycle")
    data class Lifecycle(val result: io.github.amichne.kast.protocol.contract.IdeLifecycleResult.Blocked) :
        HookPreparationFailure
}

@Serializable
private data class AgentHookContext(val additionalContext: String, val hookEventName: String = "SessionStart")

@Serializable private data class AgentHookOutput(val hookSpecificOutput: AgentHookContext)

/** An empty reply adds nothing to an agent's session. */
@Serializable private class AgentHookSilence

@Serializable private data class HookProgress(val wait: String, val state: String = "preparing")

private val hookJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * A session hook grants no trust. It starts background preparation only for a root an earlier query trusted, directly
 * or through its worktree's checkout; explicit workspace waiting reaches the preparation owner.
 */
internal fun preparePublicHook(
    argv: List<String>,
    input: InputStream,
    diagnostic: (String) -> Unit = {},
    session: SessionPreparation = installedSessionPreparation(),
    prepare: (CanonicalRoot, HookWait) -> Refinement<HookPreparation, HookPreparationFailure> = { root, wait ->
        prepareInstalledHook(root, wait, diagnostic)
    },
): PublicPreparedOutput {
    if (argv in hookHelpCommands)
        return PublicPreparedOutput(HOOK_HELP, PublicShellExit.COMPLETE, PublicOutputContent.HELP)
    val waitCommand = argv.take(2) == listOf("workspace", "wait")
    if (!waitCommand && argv.take(2) != listOf("hook", "session-start"))
        return hookRejected(HookFailure.INVALID_COMMAND, PublicShellExit.INPUT)
    val arguments =
        when (val parsed = readHookArguments(argv, input, waitCommand)) {
            is Refinement.Refined -> parsed.value
            is Refinement.Rejected ->
                return hookRejected(
                    parsed.failure,
                    if (parsed.failure == HookFailure.INPUT_UNAVAILABLE) PublicShellExit.IO else PublicShellExit.INPUT,
                )
        }
    return if (waitCommand) waitForProject(arguments, diagnostic, prepare) else startSession(arguments, session)
}

private fun waitForProject(
    arguments: HookArguments,
    diagnostic: (String) -> Unit,
    prepare: (CanonicalRoot, HookWait) -> Refinement<HookPreparation, HookPreparationFailure>,
): PublicPreparedOutput =
    when (val root = FilesystemCanonicalRootDiscovery.discover(arguments.workspace)) {
        is CanonicalRootDiscovery.Rejected -> hookRootRejected(root.failure)
        is CanonicalRootDiscovery.Discovered -> prepareProjectHook(root.root, arguments, diagnostic, prepare)
    }

private fun startSession(
    arguments: HookArguments,
    session: SessionPreparation,
): PublicPreparedOutput =
    when (val root = FilesystemCanonicalRootDiscovery.discover(arguments.workspace)) {
        is CanonicalRootDiscovery.Rejected ->
            if (root.failure == CanonicalRootFailure.ROOT_MARKER_NOT_FOUND) hookAboveProjects(arguments, session)
            else hookRootRejected(root.failure)
        is CanonicalRootDiscovery.Discovered -> hookContext(arguments.host, sessionContext(session.start(root.root)))
    }

private fun sessionContext(preparation: HookEagerPreparation): String =
    when (preparation) {
        HookEagerPreparation.STARTED_WORKSPACE ->
            "Kast is preparing this workspace in the background. An earlier query trusted its build code."
        HookEagerPreparation.STARTED_WORKTREE ->
            "Kast is preparing this worktree in the background. An earlier query trusted its checkout's build code."
        HookEagerPreparation.PASSIVE ->
            "Kast defers workspace preparation to the first semantic query. Session hooks do not grant trust."
        HookEagerPreparation.LAUNCH_FAILED ->
            "Kast could not start background preparation. The first semantic query prepares this workspace."
    } + "\n\n" + SESSION_ROUTING

/**
 * The session hook is the only Kast text that is always in an agent's context in a Gradle project. An earlier version
 * routed only explicit usage questions; in the December 2, 2026 natural-task smoke, repair episodes then looked up
 * symbols with rg and never queried Kast. This version routes every symbol lookup, including those inside a repair, to
 * `kast find`, which also returns the text matches. The paragraph is re-sent on every model turn, so it stays short:
 * the December 3 smoke counted it among the fixed context that made the Kast arm cost more per turn.
 */
internal const val SESSION_ROUTING =
    "Kast answers Kotlin and Java symbol lookups in this Gradle project from the compiler. " +
        "Run `kast find NAME...` instead of grep or rg for class, function, or property names, " +
        "including inside a bug fix. It lists each same-named declaration with its line span and counts its uses " +
        "per file; add `--fields lines` for the use lines. " +
        "Use grep or rg for strings, comments, docs, and build files."

private val hookHelpCommands =
    listOf(
        listOf("workspace", "--help"),
        listOf("workspace", "wait", "--help"),
    )
private const val HOOK_HELP =
    "kast workspace wait [--workspace ABSOLUTE_PATH] [--wait indefinite|TIMEOUT_MS]\n" +
        "A positive timeout is in milliseconds. Indefinite waiting has no preparation deadline.\n" +
        "Omitted --wait uses KAST_WORKSPACE_PREPARATION_WAIT and saved configuration (default 1020000 ms).\n" +
        "Waiting stops on cancellation, native failure, editor closure, or a changed host.\n" +
        "Without --workspace, the command uses the current directory."

/**
 * A session can start above its checkouts. One project below is prepared as if the session had started in it. Of
 * several, only a single one that an earlier query used is prepared, because each Host needs its own memory.
 */
private fun hookAboveProjects(
    arguments: HookArguments,
    session: SessionPreparation,
): PublicPreparedOutput =
    when (val below = canonicalRootsBelow(arguments.workspace)) {
        is CanonicalRootsBelow.One ->
            hookContext(
                arguments.host,
                "Run Kast commands from the Gradle project ${below.root.path}. " +
                    sessionContext(session.start(below.root)),
            )
        is CanonicalRootsBelow.Several ->
            hookContext(
                arguments.host,
                "Run each Kast command from inside its Gradle project: ${namedProjects(below)}. " +
                    severalContext(usedProjects(below, session), session),
            )
        CanonicalRootsBelow.None,
        CanonicalRootsBelow.Unreadable -> hookOutsideProjects(arguments.host)
    }

private sealed interface UsedProjects {
    data object None : UsedProjects

    data class One(val root: CanonicalRoot) : UsedProjects

    data object Several : UsedProjects
}

/** A worktree does not count, because its trust comes from a checkout that can be in the same folder. */
private fun usedProjects(below: CanonicalRootsBelow.Several, session: SessionPreparation): UsedProjects {
    val used = below.roots.filter { session.trust(it) == SessionPreparationTrust.TRUSTED_WORKSPACE }
    return when (used.size) {
        0 -> UsedProjects.None
        1 -> UsedProjects.One(used[0])
        else -> UsedProjects.Several
    }
}

private fun severalContext(used: UsedProjects, session: SessionPreparation): String =
    when (used) {
        is UsedProjects.One ->
            "Earlier queries used only ${used.root.path}. ${sessionContext(session.start(used.root))}"
        UsedProjects.None,
        UsedProjects.Several -> sessionContext(HookEagerPreparation.PASSIVE)
    }

private const val MAX_NAMED_PROJECTS = 5

private fun namedProjects(below: CanonicalRootsBelow.Several): String {
    val named = below.roots.take(MAX_NAMED_PROJECTS).joinToString { it.path.toString() }
    val more = below.roots.size - MAX_NAMED_PROJECTS
    return if (more > 0) "$named and $more more" else named
}

private fun hookOutsideProjects(host: HookHost): PublicPreparedOutput =
    when (host) {
        // A user-wide agent hook runs in every directory, and most are not Gradle projects.
        HookHost.AGENT,
        HookHost.PLAIN -> PublicPreparedOutput(hookJson.encodeToString(AgentHookSilence()), PublicShellExit.COMPLETE)
        HookHost.CLI ->
            hookContext(host, "Kast workspace preparation skipped: this directory has no Gradle settings owner.")
    }

private fun hookRootRejected(failure: CanonicalRootFailure): PublicPreparedOutput =
    hookRejected(
        HookFailure.INVALID_WORKSPACE,
        PublicShellExit.WORKSPACE,
        HookPreparationFailure.Native(DaemonOperationFailure.Root(failure)),
    )

private fun prepareProjectHook(
    root: CanonicalRoot,
    arguments: HookArguments,
    diagnostic: (String) -> Unit,
    prepare: (CanonicalRoot, HookWait) -> Refinement<HookPreparation, HookPreparationFailure>,
): PublicPreparedOutput {
    diagnostic(hookJson.encodeToString(HookProgress(waitDescription(arguments.wait))))
    return when (val result = prepare(root, arguments.wait)) {
        is Refinement.Refined -> acceptedHookOutput(arguments.host, result.value)
        is Refinement.Rejected ->
            if (result.failure.isPreparationTimeout())
                hookRejected(HookFailure.PREPARATION_TIMED_OUT, PublicShellExit.ELAPSED, result.failure)
            else hookRejected(HookFailure.PREPARATION_REJECTED, PublicShellExit.RUNTIME, result.failure)
    }
}

private fun waitDescription(wait: HookWait): String =
    when (wait) {
        HookWait.Background -> "background"
        HookWait.Configured -> "configured by KAST_WORKSPACE_PREPARATION_WAIT or saved configuration"
        is HookWait.Selected -> wait.allowance.protocolMillis()?.let { "bounded: ${it}ms" } ?: "indefinite"
    }

private fun acceptedHookOutput(host: HookHost, state: HookPreparation): PublicPreparedOutput {
    val mode =
        when (state.wait.mode) {
            HookWaitMode.BOUNDED -> "bounded (${state.wait.timeoutMillis} ms)"
            HookWaitMode.INDEFINITE -> "indefinite (no preparation deadline)"
        }
    val text =
        when (state) {
            is HookPreparation.Ready -> "Kast workspace is ready. Wait mode: $mode."
            is HookPreparation.Preparing ->
                "Kast workspace is being prepared (${state.stage}); this is pending. " +
                    "Startup continues in the background. Requested preparation allowance: $mode. " +
                    "Use kast workspace wait --wait TIMEOUT_MS for a bounded wait, " +
                    "or kast workspace wait --wait indefinite. " +
                    "Waiting observes native failure, lifecycle changes, editor closure and cancellation."
        }
    return hookContext(host, text, HookAccepted(state, text))
}

private fun hookContext(host: HookHost, context: String, reply: HookAccepted? = null): PublicPreparedOutput =
    PublicPreparedOutput(
        when (host) {
            HookHost.CLI ->
                if (reply == null) hookJson.encodeToString(HookContextOnly(context)) else hookJson.encodeToString(reply)
            HookHost.AGENT -> hookJson.encodeToString(AgentHookOutput(AgentHookContext(context)))
            HookHost.PLAIN -> hookJson.encodeToString(HookContextOnly(context))
        },
        PublicShellExit.COMPLETE,
    )

private fun hookRejected(failure: HookFailure, exit: PublicShellExit, cause: HookPreparationFailure? = null) =
    PublicPreparedOutput(hookJson.encodeToString(HookRejected(failure, cause)), exit)

private fun HookPreparationFailure.isPreparationTimeout(): Boolean =
    when (this) {
        is HookPreparationFailure.Native ->
            when (val native = failure) {
                is DaemonOperationFailure.Preparation ->
                    native.reason ==
                        io.github.amichne.kast.coordinator.runtime.WorkspacePreparationFailure.DEADLINE_EXCEEDED
                is DaemonOperationFailure.Workspace ->
                    (native.cause as? io.github.amichne.kast.coordinator.runtime.WorkspaceDemandCause.Lifecycle)
                        ?.reason == io.github.amichne.kast.protocol.contract.IdeLifecycleFailure.DEADLINE_EXCEEDED
                is DaemonOperationFailure.Host,
                is DaemonOperationFailure.Input,
                is DaemonOperationFailure.ManagedWorkspace,
                is DaemonOperationFailure.Protocol,
                is DaemonOperationFailure.Root -> false
            }
        is HookPreparationFailure.Lifecycle ->
            result.reason == io.github.amichne.kast.protocol.contract.IdeLifecycleFailure.DEADLINE_EXCEEDED
        is HookPreparationFailure.Managed ->
            failure == io.github.amichne.kast.distribution.cli.ContainerFailure.PREPARATION_WAIT_EXPIRED
        is HookPreparationFailure.Configuration,
        is HookPreparationFailure.Installation,
        HookPreparationFailure.Stopped,
        HookPreparationFailure.Unproven -> false
    }
