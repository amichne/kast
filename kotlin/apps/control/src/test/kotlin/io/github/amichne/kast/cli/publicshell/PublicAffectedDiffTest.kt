package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PublicAffectedDiffTest {
    /** The ranges and deleted files of a parse; the hunk lines have their own test. */
    private fun parsed(diff: String): Refinement<AffectedDiff, AffectedRefusalReason> =
        withoutEdits(parseAffectedDiff(diff.toByteArray(Charsets.UTF_8)))

    private fun withoutEdits(parse: Refinement<AffectedDiff, AffectedRefusalReason>) =
        when (parse) {
            is Refinement.Refined -> Refinement.Refined(parse.value.copy(edits = emptyList()))
            is Refinement.Rejected -> parse
        }

    private fun ranges(vararg ranges: AffectedRange, deleted: List<String> = emptyList()) =
        Refinement.Refined(AffectedDiff(ranges.toList(), deleted))

    @Test
    fun `each hunk keeps its removed and added lines and a deleted file keeps every line`() {
        val diff =
            """
            diff --git a/src/A.kt b/src/A.kt
            --- a/src/A.kt
            +++ b/src/A.kt
            @@ -2 +2 @@ fun a() {
            -    call()
            +    call() // changed
            @@ -9,2 +8,0 @@
            -fun d() = 4
            -fun e() = 5
            diff --git a/src/Gone.kt b/src/Gone.kt
            deleted file mode 100644
            --- a/src/Gone.kt
            +++ /dev/null
            @@ -1,2 +0,0 @@
            -package demo
            -fun gone() = 1
            """
                .trimIndent() + "\n"

        val parse = parseAffectedDiff(diff.toByteArray(Charsets.UTF_8))

        assertEquals(
            listOf(
                AffectedEdit("src/A.kt", 2, listOf("    call()"), listOf("    call() // changed")),
                AffectedEdit("src/A.kt", 8, listOf("fun d() = 4", "fun e() = 5"), emptyList()),
                AffectedEdit("src/Gone.kt", 0, listOf("package demo", "fun gone() = 1"), emptyList()),
            ),
            (parse as Refinement.Refined).value.edits,
        )
        assertEquals(listOf("src/Gone.kt"), parse.value.deleted)
    }

    @Test
    fun `each hunk is the new lines it changes and a pure deletion is the line before it`() {
        val diff =
            """
            diff --git a/src/A.kt b/src/A.kt
            index 1..2 100644
            --- a/src/A.kt
            +++ b/src/A.kt
            @@ -2 +2 @@ fun a() {
            -    call()
            +    call() // changed
            @@ -5,0 +6,2 @@
            +fun c() = 3
            +
            @@ -9,2 +10,0 @@
            -fun d() = 4
            -fun e() = 5
            @@ -1 +0,0 @@
            -package demo
            """
                .trimIndent() + "\n"

        assertEquals(
            ranges(
                AffectedRange("src/A.kt", 2, 2, AffectedHunk.CHANGED),
                AffectedRange("src/A.kt", 6, 7, AffectedHunk.INSERTED),
                AffectedRange("src/A.kt", 10, 10, AffectedHunk.CHANGED),
                AffectedRange("src/A.kt", 1, 1, AffectedHunk.CHANGED),
            ),
            parsed(diff),
        )
    }

    @Test
    fun `a removed line that starts with two dashes is a line, not a file header`() {
        val diff =
            """
            diff --git a/d.kt b/d.kt
            --- a/d.kt
            +++ b/d.kt
            @@ -1 +0,0 @@
            --- x
            diff --git a/e.kt b/e.kt
            --- a/e.kt
            +++ b/e.kt
            @@ -1 +1 @@
            -+++ y
            ++++ z
            """
                .trimIndent() + "\n"

        assertEquals(
            ranges(
                AffectedRange("d.kt", 1, 1, AffectedHunk.CHANGED),
                AffectedRange("e.kt", 1, 1, AffectedHunk.CHANGED),
            ),
            parsed(diff),
        )
    }

    @Test
    fun `a deleted file is listed apart and a created file is all inserted`() {
        val diff =
            """
            diff --git a/del.kt b/del.kt
            deleted file mode 100644
            --- a/del.kt
            +++ /dev/null
            @@ -1 +0,0 @@
            -gone
            \ No newline at end of file
            diff --git a/new.kt b/new.kt
            new file mode 100644
            --- /dev/null
            +++ b/new.kt
            @@ -0,0 +1 @@
            +n
            """
                .trimIndent() + "\n"

        assertEquals(
            ranges(AffectedRange("new.kt", 1, 1, AffectedHunk.INSERTED), deleted = listOf("del.kt")),
            parsed(diff),
        )
    }

    @Test
    fun `a name with a space loses the tab git ends it with and a UTF-8 name is decoded`() {
        val diff =
            "diff --git a/a b.kt b/a b.kt\n--- a/a b.kt\t\n+++ b/a b.kt\t\n@@ -1,0 +2 @@\n+c\n" +
                "diff --git a/é.kt b/é.kt\n--- a/é.kt\n+++ b/é.kt\n@@ -1 +1 @@\n-x\n+z\n"

        assertEquals(
            ranges(
                AffectedRange("a b.kt", 2, 2, AffectedHunk.INSERTED),
                AffectedRange("é.kt", 1, 1, AffectedHunk.CHANGED),
            ),
            parsed(diff),
        )
    }

    @Test
    fun `a changed line in another encoding is skipped without decoding`() {
        val header = "diff --git a/L.java b/L.java\n--- a/L.java\n+++ b/L.java\n@@ -1 +1 @@\n-"
        val bytes = header.toByteArray() + byteArrayOf(0xE9.toByte()) + "\n+e\n".toByteArray()

        assertEquals(
            ranges(AffectedRange("L.java", 1, 1, AffectedHunk.CHANGED)),
            withoutEdits(parseAffectedDiff(bytes)),
        )
    }

    @Test
    fun `a quoted name is not representable and a short or headless hunk is unreadable`() {
        val quoted = "diff --git \"a/q\\\"t.kt\" \"b/q\\\"t.kt\"\n--- \"a/q\\\"t.kt\"\n+++ \"b/q\\\"t.kt\"\n"
        val short = "diff --git a/s.kt b/s.kt\n--- a/s.kt\n+++ b/s.kt\n@@ -1,2 +1 @@\n-a\n"
        val headless = "@@ -1 +1 @@\n-a\n+b\n"
        val stray = "diff --git a/s.kt b/s.kt\n--- a/s.kt\n+++ b/s.kt\n@@ -1 +1 @@\n a\n"

        assertEquals(Refinement.Rejected(AffectedRefusalReason.PATH_NOT_REPRESENTABLE), parsed(quoted))
        for (diff in listOf(short, headless, stray)) assertEquals(
            Refinement.Rejected(AffectedRefusalReason.DIFF_UNREADABLE),
            parsed(diff),
            diff,
        )
    }

    @Test
    fun `the base resolves to one commit whose diff and untracked sources are read with fixed flags`() {
        val commit = "0123456789abcdef0123456789abcdef01234567"
        val git =
            ScriptedGit(
                listOf("rev-parse", "--verify", "--quiet", "main^{commit}") to exited("$commit\n"),
                diffArguments(commit) to
                    exited("diff --git a/A.kt b/A.kt\n--- a/A.kt\n+++ b/A.kt\n@@ -1 +1 @@\n-a\n+b\n"),
                untrackedArguments to exited("src/New.kt\u0000src/é.kt\u0000"),
                stagedArguments to exited("100644 $commit 0\tA.kt\u0000${stagedSubmodule("libs/é money")}"),
                changedEntryArguments(commit) to
                    exited(
                        ":100644 100644 1111111 0000000 M\u0000A.kt\u0000" +
                            ":160000 000000 1111111 0000000 D\u0000libs/gone\u0000" +
                            ":000000 160000 0000000 1111111 A\u0000libs/é money\u0000"
                    ),
                inSubmodule("libs/é money", stagedArguments) to AffectedGitRun.Exited(128, byteArrayOf()),
            )

        val changes = affectedChanges(git, "main")

        git.assertConsumed()
        assertEquals(
            Refinement.Refined(
                AffectedChanges(
                    AffectedDiff(
                        listOf(AffectedRange("A.kt", 1, 1, AffectedHunk.CHANGED)),
                        emptyList(),
                        listOf(AffectedEdit("A.kt", 1, listOf("a"), listOf("b"))),
                    ),
                    listOf("src/New.kt", "src/é.kt"),
                    AffectedSubmodules(
                        listOf(HeldSubmodule(submodule("libs/é money"), SubmoduleIndex.UNREAD)),
                        listOf(submodule("libs/gone"), submodule("libs/é money")),
                    ),
                )
            ),
            changes,
        )
        assertEquals("--no-textconv", diffArguments(commit)[4])
    }

    @Test
    fun `git that does not start, a base it cannot resolve and an option-shaped base are refused`() {
        val unavailable =
            ScriptedGit(listOf("rev-parse", "--verify", "--quiet", "main^{commit}") to AffectedGitRun.Unavailable)
        val unresolved =
            ScriptedGit(
                listOf("rev-parse", "--verify", "--quiet", "nope^{commit}") to AffectedGitRun.Exited(1, byteArrayOf())
            )
        val optionShaped = ScriptedGit()

        assertEquals(Refinement.Rejected(AffectedRefusalReason.GIT_UNAVAILABLE), affectedChanges(unavailable, "main"))
        assertEquals(Refinement.Rejected(AffectedRefusalReason.BASE_UNRESOLVED), affectedChanges(unresolved, "nope"))
        assertEquals(Refinement.Rejected(AffectedRefusalReason.BASE_UNRESOLVED), affectedChanges(optionShaped, "--all"))
        listOf(unavailable, unresolved, optionShaped).forEach(ScriptedGit::assertConsumed)
    }

    @Test
    fun `a failed or oversized diff is unreadable and so is a failed listing`() {
        val commit = "0123456789abcdef0123456789abcdef01234567"
        val resolve = listOf("rev-parse", "--verify", "--quiet", "main^{commit}") to exited("$commit\n")
        val cases =
            listOf(
                ScriptedGit(resolve, diffArguments(commit) to AffectedGitRun.Exited(128, byteArrayOf())) to
                    AffectedRefusalReason.DIFF_UNREADABLE,
                ScriptedGit(resolve, diffArguments(commit) to AffectedGitRun.OverLimit) to
                    AffectedRefusalReason.DIFF_UNREADABLE,
                ScriptedGit(
                    resolve,
                    diffArguments(commit) to exited(""),
                    untrackedArguments to AffectedGitRun.Exited(1, byteArrayOf()),
                ) to AffectedRefusalReason.UNTRACKED_UNREADABLE,
                ScriptedGit(
                    resolve,
                    diffArguments(commit) to exited(""),
                    untrackedArguments to exited(""),
                    stagedArguments to AffectedGitRun.Exited(128, byteArrayOf()),
                ) to AffectedRefusalReason.SUBMODULES_UNREADABLE,
                ScriptedGit(
                    resolve,
                    diffArguments(commit) to exited(""),
                    untrackedArguments to exited(""),
                    stagedArguments to exited(""),
                    changedEntryArguments(commit) to exited(":160000 160000 1111111 1111111 M\u0000"),
                ) to AffectedRefusalReason.SUBMODULES_UNREADABLE,
            )
        for ((git, reason) in cases) {
            assertEquals(Refinement.Rejected(reason), affectedChanges(git, "main"))
            git.assertConsumed()
        }
    }
}

internal fun submodule(path: String): SubmodulePath =
    checkNotNull(SubmodulePath.staged(stagedSubmodule(path).removeSuffix("\u0000"))).path

/** The run of git with [arguments] in the submodule at [path]. */
internal fun inSubmodule(path: String, arguments: List<String>): List<String> =
    listOf("-C", path, "--git-dir=.git") + arguments

internal fun exited(output: String): AffectedGitRun = AffectedGitRun.Exited(0, output.toByteArray(Charsets.UTF_8))

/** git that answers exactly these argument lists, in order, and fails any other call. */
internal class ScriptedGit(vararg expected: Pair<List<String>, AffectedGitRun>) : AffectedGit {
    private val remaining = ArrayDeque(expected.toList())
    private val failures = mutableListOf<String>()

    override fun run(arguments: List<String>): AffectedGitRun {
        val next = remaining.removeFirstOrNull()
        if (next == null || next.first != arguments) {
            failures += "unexpected git $arguments, expected ${next?.first}"
            throw AssertionError(failures.last())
        }
        return next.second
    }

    fun assertConsumed() {
        assertEquals(emptyList<String>(), failures)
        assertEquals(emptyList<List<String>>(), remaining.map { it.first })
    }
}

/** Diagnostics read once per expected file, in order; any other check fails the test. */
internal class ScriptedDiagnostics(vararg expected: Pair<String, AffectedDiagnosticRead>) : AffectedDiagnostics {
    private val remaining = ArrayDeque(expected.toList())
    private val failures = mutableListOf<String>()

    override fun check(file: String): AffectedDiagnosticRead {
        val next = remaining.removeFirstOrNull()
        if (next == null || next.first != file) {
            failures += "unexpected diagnostics of $file, expected ${next?.first}"
            throw AssertionError(failures.last())
        }
        return next.second
    }

    fun assertConsumed() {
        assertEquals(emptyList<String>(), failures)
        assertEquals(emptyList<String>(), remaining.map { it.first })
    }
}
