package io.github.amichne.kast.cli

import io.github.amichne.kast.appserver.query.PublicToolContract
import io.github.amichne.kast.cli.publicshell.KastPublicCliMain
import io.github.amichne.kast.cli.publicshell.PrivateReport
import io.github.amichne.kast.cli.publicshell.PublicCliCommand
import io.github.amichne.kast.cli.publicshell.PublicCliInput
import io.github.amichne.kast.cli.publicshell.PublicJqWorker
import io.github.amichne.kast.cli.publicshell.PublicShellExit
import io.github.amichne.kast.cli.publicshell.nativeControlEnvironment
import io.github.amichne.kast.cli.publicshell.parsePublicCliArguments
import io.github.amichne.kast.cli.publicshell.preparePlan
import io.github.amichne.kast.distribution.cli.ControlStage
import io.github.amichne.kast.distribution.cli.ControlStageOutcome
import io.github.amichne.kast.distribution.cli.ControlStageTrace
import io.github.amichne.kast.distribution.cli.main as runManagement
import io.github.amichne.kast.distribution.cli.selectedPublicQueryInstallation
import io.github.amichne.kast.distribution.contract.NativeControlEntry
import io.github.amichne.kast.distribution.contract.admitNativeControlInvocation
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import java.nio.file.Path
import kotlin.system.exitProcess

/**
 * The single JVM entry behind the installed Control executable. Each entry keeps its existing command and lifecycle
 * owner; the executable selects the entry and runs this class from `<installation>/lib`.
 */
object KastControlMain {
    @JvmStatic
    fun main(arguments: Array<String>) {
        val started = System.nanoTime()
        val environment = nativeControlEnvironment()
        ControlStageTrace.configure(environment)
        ControlStageTrace.record(ControlStage.PROCESS_START, ControlStageOutcome.CREATED, started)
        when (val admitted = admitNativeControlInvocation(arguments.toList())) {
            is Refinement.Rejected -> unsupportedEntry()
            is Refinement.Refined -> {
                val invocation = admitted.value
                val args = invocation.arguments.toTypedArray()
                when (invocation.entry) {
                    NativeControlEntry.MANAGEMENT -> {
                        val installation = coordinatedQueryInstallation(invocation.arguments, environment)
                        if (installation != null) KastPublicCliMain.coordinated(args, installation, environment)
                        runManagement(args)
                    }
                    NativeControlEntry.QUERY -> {
                        // A private report reads through the same session as the public query commands.
                        if (args.firstOrNull() == PrivateReport.NAMESPACE) {
                            val installation = selectedPublicQueryInstallation(environment)
                            if (installation != null) KastPublicCliMain.coordinated(args, installation, environment)
                        }
                        KastPublicCliMain.main(args)
                    }
                    NativeControlEntry.JQ -> PublicJqWorker.main(args)
                    NativeControlEntry.RETIRED_MCP -> unsupportedEntry()
                    NativeControlEntry.SERVICE -> KastServiceMain.main(args)
                    NativeControlEntry.DAEMON -> KastDaemonMain.main(args)
                    NativeControlEntry.INSTALLER -> io.github.amichne.kast.cli.main(args)
                    NativeControlEntry.ARCHIVE_TRAINING -> trainControlArchive()
                }
            }
        }
    }
}

private fun unsupportedEntry(): Nothing {
    System.err.println("kast: unsupported internal entrypoint")
    exitProcess(2)
}

/** Load command parsing and query planning once during installation. Only help reaches stdout. */
private fun trainControlArchive() {
    runManagement(arrayOf("--help"))
    val parsed = parsePublicCliArguments(listOf("query", "plan", "--name", "Kast", "--json"))
    check(parsed is Refinement.Refined)
    val command = parsed.value
    check(command is PublicCliCommand.Plan)
    val input = command.input
    check(input is PublicCliInput.Lowered)
    val admitted = PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, input.arguments, command.catalog)
    check(admitted is Refinement.Refined)
    check(preparePlan(admitted.value).exit == PublicShellExit.COMPLETE)
}

private fun coordinatedQueryInstallation(
    args: List<String>,
    environment: Map<String, String>,
): Path? {
    val namespace = args.firstOrNull()
    if (namespace != "workspace" && !io.github.amichne.kast.distribution.cli.isPublicQueryNamespace(namespace))
        return null
    return selectedPublicQueryInstallation(environment)
}
