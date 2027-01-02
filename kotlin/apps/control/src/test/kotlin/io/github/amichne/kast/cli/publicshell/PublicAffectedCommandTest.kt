package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.recipeResult
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class PublicAffectedCommandTest {
    private val budget = listOf("--max-returned-bytes", "16000000", "--max-results", "1000")

    @Test
    fun `each composed action equals the lowered flags of the query the recipe shell ran`() {
        val result = recipeResult.value
        val kinds = listOf("class", "constructor", "enum-entry", "function", "property", "type-alias")
        val cases =
            listOf(
                listingAction("src/main/a.kt") to
                    listOf("query", "--all", "--in", "src/main/a.kt") +
                        kinds.flatMap { listOf("--kind", it) } +
                        listOf("--fields", "name,location", "--retain") +
                        budget,
                retainedAction(result) to
                    listOf("result", "read", "--ref", result, "--cursor", "0", "--output", "symbols") +
                        listOf("--fields", "name,location") +
                        budget,
                supersAction("exact:v5:A") to
                    listOf(
                        "query",
                        "--ref",
                        "exact:v5:A",
                        "--relation",
                        "supers",
                        "--fields",
                        "name,signature,location",
                    ) + listOf("--retain") + budget,
            )
        for ((action, argv) in cases) {
            val composed = flagJson.encodeToJsonElement(CliEnvelope.serializer(), CliEnvelope(action)).jsonObject
            assertEquals(lowered(argv), composed, argv.joinToString(" "))
        }
    }

    @Test
    fun `affected flags select the base and keep the relation scope`() {
        val parsed =
            parsePublicCliArguments(
                listOf(
                    "report",
                    "affected",
                    "--base",
                    "origin/main",
                    "--relation-sources=production",
                    "--workspace",
                    "w",
                )
            )

        assertEquals(
            PublicCliCommand.Affected(
                PublicCliWorkspace.Selected("w"),
                AffectedRequest(
                    "origin/main",
                    CliSourceDomain(null, null, CliSourcePolicy.PRODUCTION_ONLY, CliGeneratedSources.INCLUDE),
                ),
            ),
            assertRefined(parsed),
        )
    }

    @Test
    fun `affected rejects a missing base and every flag outside its scope`() {
        val cases =
            mapOf(
                listOf("report", "affected") to
                    PublicCliArgumentFailure.Flag(PublicCliFlag.BASE, PublicCliFlagProblem.MISSING_VALUE),
                listOf("report", "affected", "--base", "main", "--ref", "exact:v5:A") to
                    PublicCliArgumentFailure.Flag(PublicCliFlag.REF, PublicCliFlagProblem.IRRELEVANT_OPTION),
                listOf("report", "affected", "--base", "main", "--list-callable-references") to
                    PublicCliArgumentFailure.Flag(
                        PublicCliFlag.LIST_CALLABLE_REFERENCES,
                        PublicCliFlagProblem.IRRELEVANT_OPTION,
                    ),
                listOf("query", "--ref", "exact:v5:A", "--base", "main") to
                    PublicCliArgumentFailure.Flag(PublicCliFlag.BASE, PublicCliFlagProblem.IRRELEVANT_OPTION),
            )
        for ((argv, failure) in cases) assertEquals(
            Refinement.Rejected(failure),
            parsePublicCliArguments(argv),
            "$argv",
        )
    }

    @Test
    fun `installed git accepts every fixed flag and reports the working tree against the base`(@TempDir root: Path) {
        val environment = System.getenv()
        fun git(vararg arguments: String) = runGit(root, *arguments)
        Files.createDirectories(root.resolve("src"))
        Files.writeString(root.resolve("src/A.kt"), "fun a() {\n    call()\n}\n")
        Files.writeString(root.resolve("src/Gone.kt"), "fun gone() = 1\n")
        git("init", "-q")
        git("add", "src")
        git("-c", "commit.gpgsign=false", "commit", "-q", "-m", "base")
        Files.writeString(root.resolve("src/A.kt"), "fun a() {\n    call() // changed\n}\n")
        Files.delete(root.resolve("src/Gone.kt"))
        Files.writeString(root.resolve("src/New.kt"), "fun new() = 1\n")

        val changes = affectedChanges(AffectedProcessGit(environment).at(root), "HEAD")

        assertEquals(
            Refinement.Refined(
                AffectedChanges(
                    AffectedDiff(
                        listOf(AffectedRange("src/A.kt", 2, 2, AffectedHunk.CHANGED)),
                        listOf("src/Gone.kt"),
                        listOf(
                            AffectedEdit("src/A.kt", 2, listOf("    call()"), listOf("    call() // changed")),
                            AffectedEdit("src/Gone.kt", 0, listOf("fun gone() = 1"), emptyList()),
                        ),
                    ),
                    listOf("src/New.kt"),
                    AffectedSubmodules(held = emptyList(), changed = emptyList()),
                )
            ),
            changes,
        )
        assertEquals(
            Refinement.Rejected(AffectedRefusalReason.BASE_UNRESOLVED),
            affectedChanges(AffectedProcessGit(environment).at(root), "no-such-revision"),
        )
    }

    @Test
    fun `installed git names each submodule that it holds and each whose source differs from the base`(
        @TempDir root: Path
    ) {
        val names =
            listOf("absent", "broken", "copied", "edited", "extended", "inner", "moved", "removed", "resources", "same")
        val top = topWithSubmodules(root, names.map { "workspace/$it" } + "beside")
        val workspace = top.resolve("workspace")
        // Each of these settings hides a change from `git status` and from a plain `git diff` of the top repository.
        for (path in names) runGit(top, "config", "submodule.workspace/$path.ignore", "all")
        runGit(workspace.resolve("inner"), "config", "submodule.nested.ignore", "all")
        runGit(workspace.resolve("moved"), "config", "submodule.nested.ignore", "all")
        runGit(workspace.resolve("extended"), "config", "status.showUntrackedFiles", "no")
        Files.writeString(workspace.resolve("broken/.git"), "gitdir: ${root.resolve("gone")}\n")
        // A copy of the files without the Git data. Only the source itself shows that it can differ.
        Files.delete(workspace.resolve("copied/.git"))
        Files.writeString(workspace.resolve("edited/A.kt"), "fun a() = 2\n")
        Files.writeString(workspace.resolve("extended/New.kt"), "fun new() = 1\n")
        Files.writeString(workspace.resolve("inner/nested/N.kt"), "fun n() = 2\n")
        Files.writeString(workspace.resolve("moved/nested/N.kt"), "fun n() = 2\n")
        commit(workspace.resolve("moved/nested"))
        Files.writeString(workspace.resolve("resources/data.yaml"), "a: 2\n")
        Files.writeString(workspace.resolve("resources/new.yaml"), "a: 2\n")
        commit(workspace.resolve("resources"))
        Files.writeString(top.resolve("beside/A.kt"), "fun a() = 2\n")
        runGit(top, "rm", "-q", "--cached", "workspace/removed")
        runGit(top, "submodule", "deinit", "-q", "-f", "workspace/absent")

        val changes = affectedChanges(AffectedProcessGit(System.getenv()).at(workspace), "HEAD")

        val present = listOf("edited", "extended", "inner", "moved", "resources", "same")
        assertEquals(
            AffectedSubmodules(
                held =
                    listOf("absent", "broken", "copied").map { HeldSubmodule(submodule(it), SubmoduleIndex.UNREAD) } +
                        present
                            .flatMap { listOf(it, "$it/nested") }
                            .map { HeldSubmodule(submodule(it), SubmoduleIndex.READ) },
                changed = listOf("broken", "copied", "removed").map(::submodule),
                source =
                    SourceChanges(
                        replaced("edited/A.kt", "a") +
                            replaced("inner/nested/N.kt", "n") +
                            replaced("moved/nested/N.kt", "n"),
                        listOf("extended/New.kt"),
                    ),
            ),
            assertRefined(changes).submodules,
        )
        assertEquals(assertRefined(changes).submodules.source.diff, assertRefined(changes).diff)
        assertEquals(listOf("extended/New.kt"), assertRefined(changes).untracked)
    }

    @Test
    fun `installed git reads a submodule from the commit that the base holds for it`(@TempDir root: Path) {
        val top = topWithSubmodules(root, listOf("moved", "shallow", "added"))
        runGit(top, "rm", "-q", "--cached", "added")
        commitStaged(top)
        runGit(top, "add", "added")
        for (path in listOf("moved", "shallow")) {
            Files.writeString(top.resolve("$path/A.kt"), "fun a() = 2\n")
            commit(top.resolve(path))
        }
        // A shallow clone does not have the commit of an earlier base.
        Files.delete(baseCommitObject(top, "shallow"))

        val submodules = assertRefined(affectedChanges(AffectedProcessGit(System.getenv()).at(top), "HEAD")).submodules

        assertEquals(listOf("added", "shallow").map(::submodule), submodules.changed)
        assertEquals(SourceChanges(replaced("moved/A.kt", "a"), emptyList()), submodules.source)
    }

    /** The loose object of the commit that the index of [top] holds for the submodule at [path]. */
    private fun baseCommitObject(top: Path, path: String): Path {
        val commit = ProcessBuilder("git", "rev-parse", "HEAD:$path").directory(top.toFile()).start()
        val name = commit.inputStream.bufferedReader().readText().trim()
        return top.resolve(".git/modules/$path/objects/${name.take(2)}/${name.drop(2)}")
    }

    /** The diff of [file], whose one line now declares [name]. */
    private fun replaced(file: String, name: String) =
        AffectedDiff(
            listOf(AffectedRange(file = file, first = 1, last = 1, hunk = AffectedHunk.CHANGED)),
            emptyList(),
            listOf(
                AffectedEdit(
                    file = file,
                    newStart = 1,
                    removed = listOf("// ${file.substringAfterLast('/')}"),
                    added = listOf("fun $name() = 2"),
                )
            ),
        )

    private operator fun AffectedDiff.plus(other: AffectedDiff) =
        AffectedDiff(ranges + other.ranges, deleted + other.deleted, edits + other.edits)

    @Test
    fun `the variables of a git hook do not lead git out of a submodule`(@TempDir root: Path) {
        val top = topWithSubmodules(root, listOf("lib"))
        Files.writeString(top.resolve("lib/nested/N.kt"), "fun n() = 2\n")
        val hook = mapOf("GIT_INDEX_FILE" to "$top/.git/index", "GIT_WORK_TREE" to "$top", "GIT_DIR" to "$top/.git")

        val changes = affectedChanges(AffectedProcessGit(System.getenv() + hook).at(top), "HEAD")

        assertEquals(
            AffectedSubmodules(
                listOf("lib", "lib/nested").map { HeldSubmodule(submodule(it), SubmoduleIndex.READ) },
                emptyList(),
                SourceChanges(replaced("lib/nested/N.kt", "n"), emptyList()),
            ),
            assertRefined(changes).submodules,
        )
    }

    /** A repository with a submodule at each of [paths]. Each one has source, resources and the submodule "nested". */
    private fun topWithSubmodules(root: Path, paths: List<String>): Path {
        val nested = repository(root.resolve("nested"), "N.kt", "data.yaml")
        val library = repository(root.resolve("library"), "A.kt", "data.yaml")
        submodule(library, nested, "nested")
        commit(library)
        val top = Files.createDirectories(root.resolve("top"))
        runGit(top, "init", "-q")
        for (path in paths) submodule(top, library, path)
        runGit(top, "-c", "protocol.file.allow=always", "submodule", "update", "-q", "--init", "--recursive")
        commit(top)
        return top
    }

    private fun repository(directory: Path, vararg files: String): Path {
        Files.createDirectories(directory)
        for (file in files) Files.writeString(directory.resolve(file), "// $file\n")
        runGit(directory, "init", "-q")
        commit(directory)
        return directory
    }

    private fun submodule(repository: Path, source: Path, path: String) =
        runGit(repository, "-c", "protocol.file.allow=always", "submodule", "add", "-q", source.toString(), path)

    private fun commit(repository: Path) {
        runGit(repository, "add", ".")
        commitStaged(repository)
    }

    private fun commitStaged(repository: Path) {
        runGit(repository, "-c", "commit.gpgsign=false", "commit", "-q", "-m", "change")
    }

    @Test
    fun `git that is on no absolute PATH entry is unavailable`(@TempDir root: Path) {
        val git =
            AffectedProcessGit(mapOf("PATH" to "relative/bin${java.io.File.pathSeparator}${root.resolve("none")}"))

        assertEquals(Refinement.Rejected(AffectedRefusalReason.GIT_UNAVAILABLE), affectedChanges(git.at(root), "HEAD"))
    }

    @Test
    fun `an output past the limit is not read`(@TempDir root: Path) {
        val git = AffectedProcessGit(System.getenv(), limit = 4).at(root)

        assertEquals(AffectedGitRun.OverLimit, git.run(listOf("--version")))
    }

    @Test
    fun `an interrupt stops a git that has stalled and reaps it`(@TempDir root: Path) {
        // The scripted git names its process through a FIFO, then holds its output open and never exits.
        val bin = Files.createDirectory(root.resolve("bin"))
        val fifo = root.resolve("started")
        check(ProcessBuilder("mkfifo", fifo.toString()).start().waitFor() == 0)
        val script = bin.resolve("git")
        Files.writeString(script, "#!/bin/sh\necho \$\$ > \"\$STARTED\"\nexec /bin/sleep 600\n")
        script.toFile().setExecutable(true)
        val git = AffectedProcessGit(mapOf("PATH" to bin.toString(), "STARTED" to fifo.toString())).at(root)
        val outcome = AtomicReference<Any>()
        val runner = Thread { outcome.set(runCatching { git.run(listOf("status")) }.exceptionOrNull()) }
        runner.start()
        val child = ProcessHandle.of(Files.readString(fifo).trim().toLong()).orElseThrow()
        try {
            runner.interrupt()
            runner.join(JOIN_BOUND_MILLIS)

            assertFalse(runner.isAlive, "the read did not stop on the interrupt")
            assertInstanceOf(InterruptedException::class.java, outcome.get())
            assertFalse(child.isAlive, "the stalled git was not stopped")
        } finally {
            child.destroyForcibly()
        }
    }

    private fun runGit(directory: Path, vararg arguments: String) {
        val process =
            ProcessBuilder(listOf("git", "-c", "user.name=t", "-c", "user.email=t@example.invalid") + arguments)
                .directory(directory.toFile())
                .redirectErrorStream(true)
                .start()
        val output = process.inputStream.readAllBytes().decodeToString()
        check(process.waitFor() == 0) { "git ${arguments.toList()}: $output" }
    }

    private fun lowered(argv: List<String>): JsonObject {
        val lexed = assertRefined(lexPublicCliArguments(argv))
        val command = PublicCliCommandId.entries.single { it.argv == lexed.words }
        return assertRefined(lowerFlags(command, lexed))
    }

    private fun <T> assertRefined(refinement: Refinement<T, *>): T =
        when (refinement) {
            is Refinement.Refined -> refinement.value
            is Refinement.Rejected -> error("Rejected: ${refinement.failure}")
        }

    private companion object {
        /** Bounds a broken read only; a working one ends as soon as the child is stopped. */
        const val JOIN_BOUND_MILLIS = 30_000L
    }
}
