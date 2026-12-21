package io.github.amichne.kast.distribution.cli

import com.github.ajalt.clikt.core.BaseCliktCommand
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.PrintHelpMessage
import com.github.ajalt.clikt.core.PrintMessage
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.eagerOption
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parsers.CommandLineParser
import kotlin.system.exitProcess

fun main(arguments: Array<String>) {
    ControlStageTrace.configure(System.getenv())
    if (arguments.firstOrNull() == "--internal-install") {
        executeInternalInstall(arguments.toList())
        return
    }
    when (val parsed = parseManagementCommand(arguments.toList())) {
        is ManagementParsing.Selected ->
            try {
                perform(parsed.command)
            } catch (failure: ManagementRejected) {
                System.err.println("kast: ${failure.stage}: ${failure.reason}")
                exitProcess(1)
            }
        is ManagementParsing.Print -> {
            (if (parsed.error) System.err else System.out).println(parsed.text)
            if (parsed.error) exitProcess(2)
        }
    }
}

internal sealed interface ManagementParsing {
    data class Selected(val command: ManagementCommand) : ManagementParsing

    data class Print(val text: String, val error: Boolean) : ManagementParsing
}

/** Publish only the exact, successful help vectors that need no installation or workspace. */
fun managementRootHelp(): Map<String, String> =
    listOf("--help", "-h").associateWith { flag ->
        val help = parseManagementCommand(listOf(flag))
        check(help is ManagementParsing.Print && !help.error && help.text.isNotBlank())
        help.text
    }

internal fun parseManagementCommand(arguments: List<String>): ManagementParsing {
    if (arguments.firstOrNull() in publicQueryNamespaces)
        return ManagementParsing.Selected(ManagementCommand.PublicQuery(arguments.toList()))
    val root =
        ManagementRoot()
            .subcommands(AgentVerb.entries.map(::AgentVerbCommand))
            .subcommands(ControlCommandNode(ControlCommand.AGENT), ControlCommandNode(ControlCommand.RECIPE))
            .subcommands(
                workspaceConfigCommand(),
                StatusCommand(),
                StopCommand(),
                workspaceIndexCommand(),
                InstallCommand(),
                VersionsCommand(),
                UpgradeCommand(),
                UninstallCommand(),
                ControlCommandNode(ControlCommand.RESET),
                PublicQueryNamespace("query"),
                PublicQueryNamespace("result"),
                PublicQueryNamespace("source"),
                PublicQueryNamespace("diagnostic"),
                PublicQueryNamespace("declared-effects"),
                PublicQueryNamespace("edit"),
                PublicQueryNamespace("describe"),
            )
    var selected: ManagementCommand? = null
    return try {
        val parsed = CommandLineParser.parse(root, arguments)
        CommandLineParser.run(parsed.invocation) { command -> command.selection()?.let { selected = it } }
        selected?.let(ManagementParsing::Selected) ?: ManagementParsing.Print(root.getFormattedHelp().orEmpty(), true)
    } catch (version: PrintMessage) {
        ManagementParsing.Print(version.message.orEmpty(), false)
    } catch (help: PrintHelpMessage) {
        ManagementParsing.Print(root.getFormattedHelp(help).orEmpty(), help.error)
    } catch (failure: CliktError) {
        ManagementParsing.Print(root.getFormattedHelp(failure).orEmpty(), true)
    }
}

/**
 * An agent command that the Go Control runs through the shipped recipe command before this parser starts. It is a
 * subcommand here only so that root help lists it first; it selects nothing.
 */
private enum class AgentVerb(val verb: String, val summary: String) {
    FIND("find", "List each declaration named NAME, with its file and line span and its uses per file."),
    CALLERS(
        "callers",
        "List each caller of --ref REF with its calls. Source uses with no proven caller are listed apart.",
    ),
    USES("uses", "List uses by declaration line or --ref REF. --dispatch adds calls through overrides and supers."),
    CALLEES("callees", "List each declaration that --ref REF calls."),
    IMPLEMENTATIONS("implementations", "List each implementation of --ref REF. --supers lists what it overrides."),
    WALK("walk", "List each declaration that --relation reaches from --ref REF within --depth N hops, by depth."),
    AFFECTED("affected", "List each use that the diff from --base REVISION leaves unedited."),
    IMPACT("impact", "Follow the value of one call to --ref REF."),
    CHECK("check", "Read the compiler diagnostics of a file, or of every file below a directory."),
}

private class AgentVerbCommand(private val agentVerb: AgentVerb) : ManagementNode(agentVerb.verb) {
    override fun help(context: Context) = agentVerb.summary

    override fun selection(): ManagementCommand? = null
}

/**
 * A command that the Go Control serves before this parser starts. It is a subcommand here only so that root help lists
 * it; it selects nothing.
 */
private enum class ControlCommand(val command: String, val summary: String) {
    AGENT("agent", "Install, remove or refresh the Kast plugin in coding agents. See kast agent --help."),
    RECIPE("recipe", "Run any agent command above, or the advanced recipe collect."),
    RESET("reset", "Return a damaged installation to nothing installed, without a record, a runtime or a JVM."),
}

private class ControlCommandNode(private val controlCommand: ControlCommand) : ManagementNode(controlCommand.command) {
    override fun help(context: Context) = controlCommand.summary

    override fun selection(): ManagementCommand? = null
}

internal abstract class ManagementNode(name: String) : BaseCliktCommand<ManagementNode>(name) {
    abstract fun selection(): ManagementCommand?
}

internal class ManagementRoot : ManagementNode("kast") {
    override val invokeWithoutSubcommand = true
    override val printHelpOnEmptyArgs = false

    init {
        eagerOption("--version", help = "Print this executable's version") { throw PrintMessage(MANAGEMENT_VERSION) }
    }

    override fun help(context: Context) = "Query Kotlin and Java, and manage agent integrations."

    // The Go Control serves these commands before this parser starts.
    override fun helpEpilog(context: Context) =
        "For a known declaration, run kast uses --name NAME --file PATH --line LINE. " +
            "Add --relation-in DIR to limit the uses. Get REF from kast find NAME --fields ref. " +
            "Each agent command prints text. Add --json for one JSON document. " +
            "Run kast agent install to connect a coding agent."

    override fun selection() = if (currentContext.invokedSubcommand == null) ManagementCommand.Status(false) else null
}

private class StatusCommand : ManagementNode("status") {
    private val json by option("--json", help = "Print a typed JSON status document").flag()
    private val workspace by option("--workspace", help = "Inspect one Gradle workspace.")
    private val all by option("--all", help = "Inspect every recorded workspace, including unreadable records.").flag()

    override fun help(context: Context) = "Show installation and runtime status without startup."

    override fun selection() = ManagementCommand.Status(json, selectWorkspaceScope(workspace, all))
}

private class StopCommand : ManagementNode("stop") {
    private val json by option("--json", help = "Print the typed lifecycle outcome.").flag()
    private val workspace by option("--workspace", help = "Select one Gradle workspace.")
    private val all by option("--all", help = "Stop every recorded workspace Host.").flag()

    override fun help(context: Context) = "Stop owned workspace Hosts; the next semantic request may restart them."

    override fun selection() = ManagementCommand.Stop(selectWorkspaceScope(workspace, all), json)
}

private class UpgradeCommand : ManagementNode("upgrade") {
    private val channel by option("--channel", help = "Select stable or preview.")
    private val version by option("--version", help = "Pin an exact stable release.")
    private val commit by
        option("--commit", help = "Pin a published main revision or its displayed 12-character prefix.")
    private val repair by
        option("--repair", help = "Reinstall the exact selected product, including its runtime.").flag()
    private val dryRun by
        option("--dry-run", help = "Admit the selected artifacts without installation effects.").flag()
    private val json by option("--json", help = "Print one terminal management result.").flag()

    override fun help(context: Context) = "Install the latest verified release on the selected channel."

    override fun selection(): ManagementCommand =
        when (val selected = admitBuildRequest(channel, version, commit, repair)) {
            is SelectionAdmission.Admitted ->
                ManagementCommand.Upgrade(
                    request = selected.value,
                    dryRun = dryRun,
                    json = json,
                )
            is SelectionAdmission.Rejected -> throw CliktError(selected.reason.name)
        }
}

private class VersionsCommand : ManagementNode("versions") {
    private val json by option("--json", help = "Print the captured build catalog.").flag()

    override fun help(context: Context) = "List stable and the five newest selectable published main builds."

    override fun selection() = ManagementCommand.Versions(json)
}

private class InstallCommand : ManagementNode("install") {
    private val target by argument("skill")
    private val output by
        option("--output", help = "Select the parent skill directory. The default is ./.agents/skills.")
    private val json by option("--json", help = "Print one terminal provisioning result.").flag()

    override fun help(context: Context) =
        "Export the Kast agent skill on Linux or macOS. The filesystem must support an atomic rename " +
            "that preserves an existing directory. To connect a coding agent, use kast agent install."

    override fun selection(): ManagementCommand =
        if (target == "skill") ManagementCommand.InstallSkill(output, json)
        else throw CliktError("Select skill; to connect a coding agent, use kast agent install")
}

private class UninstallCommand : ManagementNode("uninstall") {
    private val force by
        option("--force", help = "Reset legacy state; managed products require ordinary uninstall.").flag()
    private val json by option("--json", help = "Print the force reset result.").flag()

    override fun help(context: Context) = "Remove this installation."

    override fun selection(): ManagementCommand {
        if (json && !force) throw CliktError("--json requires --force")
        return if (force) ManagementCommand.ForceUninstall(json) else ManagementCommand.Uninstall
    }
}

internal data class ManagementRejected(val stage: String, val reason: String) : RuntimeException()

/** Each user has one installation; an explicit root can only bind that same installation. */
internal fun resolveManagementRoot(environment: Map<String, String>): ManagementRootResolution {
    val home = environment["HOME"] ?: return ManagementRootResolution.Rejected(ManagementRootFailure.HOME_UNAVAILABLE)
    return ManagementRootResolution.Selected.admit(home, environment["KAST_INSTALL_ROOT"])
}
