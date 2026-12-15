package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.registry.PublicToolCatalog
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/** `kast query affected --base REV [relation scope]`. */
internal fun affectedCommand(
    arguments: LexicalArguments,
    catalog: PublicToolCatalog,
    workspace: PublicCliWorkspace,
): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val base = arguments[PublicCliFlag.BASE] ?: return Refinement.Rejected(PublicCliArgumentFailure.MISSING_VALUE)
    return Refinement.Refined(
        PublicCliCommand.Affected(catalog, workspace, AffectedRequest(base, relationDomain(arguments)))
    )
}

/** Every query of one affected command runs in one invocation; git runs in the canonical workspace root. */
internal fun prepareAffected(
    command: PublicCliCommand.Affected,
    directory: Path,
    session: (Path, PublicToolCatalog) -> KastDirectToolSession?,
    git: (Path) -> AffectedGit,
): PublicPreparedOutput =
    prepareComposite(command.catalog, command.workspace, directory, session) { installed, root ->
        val collector = AffectedCollector(git(root), sessionSitesTool(installed), workspaceFiles(root))
        presentAffected(collector.collect(command.request))
    }

internal fun presentAffected(outcome: Refinement<AffectedReport, AffectedRefusalReason>): PublicPreparedOutput =
    when (outcome) {
        is Refinement.Refined ->
            PublicPreparedOutput(
                sitesReportJson.encodeToString(AffectedReport.serializer(), outcome.value),
                PublicShellExit.COMPLETE,
            )
        is Refinement.Rejected ->
            PublicPreparedOutput(
                sitesReportJson.encodeToString(AffectedRefusal.serializer(), AffectedRefusal(reason = outcome.failure)),
                outcome.failure.exit,
            )
    }

/**
 * git from the caller's PATH, with the caller's environment. Only an absolute PATH entry is searched, so the executable
 * never depends on the directory the command runs in. git takes no lock it can skip, asks for no credentials, and
 * prints at most [limit] bytes; a larger output is not read.
 */
internal class AffectedProcessGit(
    private val environment: Map<String, String>,
    private val limit: Int = AFFECTED_GIT_BYTES,
) {
    fun at(root: Path): AffectedGit = AffectedGit { arguments -> run(root, arguments) }

    private fun run(root: Path, arguments: List<String>): AffectedGitRun {
        val executable = executable(root) ?: return AffectedGitRun.Unavailable
        val process =
            try {
                ProcessBuilder(listOf(executable.toString()) + arguments)
                    .directory(root.toFile())
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .apply {
                        environment().clear()
                        environment().putAll(environment)
                        environment()["GIT_OPTIONAL_LOCKS"] = "0"
                        environment()["GIT_TERMINAL_PROMPT"] = "0"
                    }
                    .start()
            } catch (_: IOException) {
                return AffectedGitRun.Unavailable
            } catch (_: SecurityException) {
                return AffectedGitRun.Unavailable
            }
        try {
            // git reads no input: its standard input ends at once.
            process.outputStream.close()
            val output = process.inputStream.use { bounded(it) } ?: return AffectedGitRun.OverLimit
            return AffectedGitRun.Exited(process.waitFor(), output)
        } catch (_: IOException) {
            return AffectedGitRun.Unavailable
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private fun bounded(input: InputStream): ByteArray? {
        val output = input.readNBytes(limit + 1)
        return output.takeIf { it.size <= limit }
    }

    /** The first git executable on an absolute PATH entry, read in the file system of [root]. */
    private fun executable(root: Path): Path? =
        environment["PATH"].orEmpty().split(File.pathSeparatorChar).firstNotNullOfOrNull { entry ->
            try {
                val directory = root.fileSystem.getPath(entry)
                if (!directory.isAbsolute) return@firstNotNullOfOrNull null
                executableNames.map(directory::resolve).firstOrNull {
                    Files.isRegularFile(it) && Files.isExecutable(it)
                }
            } catch (_: InvalidPathException) {
                null
            }
        }

    private companion object {
        /** Windows names the executable git.exe; no other system has a file of that name on its PATH. */
        val executableNames = listOf("git", "git.exe")
    }
}

/** The diff of a large change fits easily; a larger output is not a diff this command can map. */
internal const val AFFECTED_GIT_BYTES = 64 * 1024 * 1024
