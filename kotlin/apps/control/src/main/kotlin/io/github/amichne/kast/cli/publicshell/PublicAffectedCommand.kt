package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.kernel.Refinement
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask

/** `report affected --base REV [relation scope] [--accepted-completeness=partial]`. */
internal fun affectedCommand(
    arguments: LexicalArguments,
    workspace: PublicCliWorkspace,
): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val base = arguments[PublicCliFlag.BASE] ?: return PublicCliFlag.BASE.missingValue()
    val accepted =
        when (val parsed = parseAcceptedCompleteness(arguments)) {
            is Refinement.Rejected -> return parsed
            is Refinement.Refined -> parsed.value
        }
    val domain =
        when (val parsed = relationDomain(arguments)) {
            is Refinement.Rejected -> return parsed
            is Refinement.Refined -> parsed.value
        }
    return Refinement.Refined(PublicCliCommand.Affected(workspace, AffectedRequest(base, domain, accepted)))
}

/** Every query of one affected command runs in one invocation; git runs in the canonical workspace root. */
internal fun prepareAffected(
    command: PublicCliCommand.Affected,
    directory: Path,
    session: (Path) -> KastDirectToolSession?,
    git: (Path) -> AffectedGit,
): PublicPreparedOutput =
    prepareComposite(command.workspace, directory, session) { installed, root ->
        val collector =
            AffectedCollector(
                git(root),
                sessionSitesTool(installed),
                workspaceFiles(root),
                sessionDiagnostics(installed),
                AffectedReaders.HOST_CAPACITY,
            )
        presentAffected(collector.collect(command.request))
    }

internal fun presentAffected(outcome: Refinement<AffectedReport, AffectedRefusalReason>): PublicPreparedOutput =
    when (outcome) {
        is Refinement.Refined ->
            PublicPreparedOutput(
                sitesReportJson.encodeToString(AffectedReport.serializer(), outcome.value),
                // An unproven report keeps every use it found, and its status still says it is not complete.
                if (outcome.value.completeness.proven()) PublicShellExit.COMPLETE else PublicShellExit.SEMANTIC,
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
                        // In a submodule, these would name the repository around it, as in a hook of `git commit`.
                        if (SubmodulePath.isInside(arguments)) environment().keys.removeAll(repositoryVariables)
                        environment()["GIT_OPTIONAL_LOCKS"] = "0"
                        environment()["GIT_TERMINAL_PROMPT"] = "0"
                    }
                    .start()
            } catch (_: IOException) {
                return AffectedGitRun.Unavailable
            } catch (_: SecurityException) {
                return AffectedGitRun.Unavailable
            }
        // git reads no input: its standard input ends at once. The output is read apart, so a cancelled invocation
        // stops waiting for a git that has stalled; the child is stopped and reaped on every path.
        val output = FutureTask { process.inputStream.use { bounded(it) } }
        try {
            process.outputStream.close()
            Thread(output, "kast-affected-git").apply { isDaemon = true }.start()
            val read =
                try {
                    output.get()
                } catch (failure: ExecutionException) {
                    if (failure.cause is IOException) return AffectedGitRun.Unavailable
                    throw IllegalStateException("git output read failed", failure)
                } ?: return AffectedGitRun.OverLimit
            return AffectedGitRun.Exited(process.waitFor(), read)
        } catch (_: IOException) {
            return AffectedGitRun.Unavailable
        } finally {
            settle(process)
        }
    }

    private fun bounded(input: InputStream): ByteArray? {
        val output = input.readNBytes(limit + 1)
        return output.takeIf { it.size <= limit }
    }

    /** Stops a child that is still running and waits for its exit; an interrupt is restored after the child settles. */
    @Suppress("SwallowedException") // Restore interruption after the owned child settles, rather than abandoning it.
    private fun settle(process: Process) {
        if (process.isAlive) process.destroyForcibly()
        var interrupted = false
        while (true) {
            try {
                process.waitFor()
                break
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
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

        /** What `git rev-parse --local-env-vars` lists, without the configuration, which git also keeps there. */
        val repositoryVariables =
            setOf(
                "GIT_ALTERNATE_OBJECT_DIRECTORIES",
                "GIT_COMMON_DIR",
                "GIT_DIR",
                "GIT_GRAFT_FILE",
                "GIT_IMPLICIT_WORK_TREE",
                "GIT_INDEX_FILE",
                "GIT_OBJECT_DIRECTORY",
                "GIT_PREFIX",
                "GIT_SHALLOW_FILE",
                "GIT_WORK_TREE",
            )
    }
}

/** The diff of a large change fits easily; a larger output is not a diff this command can map. */
internal const val AFFECTED_GIT_BYTES = 64 * 1024 * 1024
