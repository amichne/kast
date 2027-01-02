package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.AffectedReplyFixtures
import io.github.amichne.kast.cli.rpc.SitesReplyFixtures
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.cli.rpc.recipeResult
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.SymbolKindDocument
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class PublicAffectedRemovedTest {
    private val file = "src/main/a.kt"
    private val use = "src/main/Use.kt"
    private val current = "fun new() = 1\n"
    private val rename =
        "diff --git a/$file b/$file\n--- a/$file\n+++ b/$file\n@@ -1 +1 @@\n-fun old() = 1\n+fun new() = 1\n"
    private val rowNew =
        AffectedReplyFixtures.declaration("exact:v5:N", SymbolKindDocument.FUNCTION, "new", file, 0, current.length - 1)
    private val listed = listingAction(file) to AffectedReplyFixtures.listed(file, rowNew)
    private val usesOfNew =
        firstAction(SitesRequest("exact:v5:N", null, SitesCallableReferences.LISTED, SitesAccounting.OMITTED)) to
            SitesReplyFixtures.page()
    private val setOfNew = listOf(changedSetAction(listOf("exact:v5:N")) to AffectedReplyFixtures.changedSet(rowNew))
    private val noOther = searchAction("old") to AffectedReplyFixtures.listed(file)
    private val spelledInUse = spellingArguments(setOf("old")) to exited("$use\u0000")
    private val brokenUse = use to AffectedDiagnosticRead.Checked(listOf(AffectedError(3, 5), AffectedError(0, 3)))
    private val sources = mapOf(file to current, use to "old()\n")

    private fun collect(
        diff: String,
        calls: List<Pair<CliAction, ToolRpcReply>>,
        grep: List<Pair<List<String>, AffectedGitRun>>,
        checks: List<Pair<String, AffectedDiagnosticRead>>,
        texts: Map<String, String> = sources,
        domain: CliSourceDomain? = null,
        changedSet: List<Pair<CliAction, ToolRpcReply>> = setOfNew,
    ): AffectedReport {
        val git =
            ScriptedGit(
                listOf("rev-parse", "--verify", "--quiet", "main^{commit}") to exited("$AFFECTED_COMMIT\n"),
                diffArguments(AFFECTED_COMMIT) to exited(diff),
                untrackedArguments to exited(""),
                stagedArguments to exited(""),
                changedEntryArguments(AFFECTED_COMMIT) to exited(""),
                *grep.toTypedArray(),
            )
        val tool = ScriptedSites(*calls.toTypedArray(), *changedSet.toTypedArray())
        val diagnostics = ScriptedDiagnostics(*checks.toTypedArray())
        val collected =
            AffectedCollector(git, tool, files(texts), diagnostics, AffectedReaders.ONE)
                .collect(AffectedRequest("main", domain))
        git.assertConsumed()
        tool.assertConsumed()
        diagnostics.assertConsumed()
        return (collected as? Refinement.Refined)?.value ?: throw AssertionError("refused: $collected")
    }

    @Test
    fun `a renamed declaration lists each use of its old name that no longer compiles`() {
        val report = collect(rename, listOf(listed, usesOfNew, noOther), listOf(spelledInUse), listOf(brokenUse))

        // The error at offset 3 spells `()`, not the old name, so it is no use of it.
        val expected = resource("affected/rename.expected.json").replace("RESULT", recipeResult.value)
        assertEquals(
            Json.encodeToString(Json.parseToJsonElement(expected)),
            presentAffected(Refinement.Refined(report)).text,
        )
    }

    @Test
    fun `a removed name that is still declared stays unproven but keeps its broken uses`() {
        val other =
            AffectedReplyFixtures.declaration("exact:v5:O", SymbolKindDocument.FUNCTION, "old", "src/main/b.kt", 0, 3)
        val still = searchAction("old") to AffectedReplyFixtures.listed("src/main/b.kt", other)
        val report = collect(rename, listOf(listed, usesOfNew, still), listOf(spelledInUse), listOf(brokenUse))

        val removed = report.removed.single()
        assertEquals(listOf("REMOVED_STILL_DECLARED:old"), report.completeness.reasons)
        assertEquals(Triple(false, listOf("$use:1"), listOf("REMOVED_STILL_DECLARED:old")), removed.summary())
        assertFalse(report.completeness.proven())
    }

    @Test
    fun `a deleted file lists its removed declarations, and its census is never proven`() {
        val gone = "src/main/Gone.kt"
        val deletion =
            "diff --git a/$gone b/$gone\ndeleted file mode 100644\n--- a/$gone\n+++ /dev/null\n" +
                "@@ -1,2 +0,0 @@\n-package demo\n-fun gone() = 1\n"
        val report =
            collect(
                diff = deletion,
                calls = listOf(searchAction("gone") to AffectedReplyFixtures.listed(gone)),
                grep = listOf(spellingArguments(setOf("gone")) to AffectedGitRun.Exited(1, ByteArray(0))),
                checks = emptyList(),
                changedSet = emptyList(),
            )

        assertEquals(AffectedChangedSet.Empty, report.changedSet)
        assertEquals(listOf("REMOVED_CENSUS_UNVERIFIED:$gone"), report.completeness.reasons)
        assertEquals(listOf(gone), report.deletedFiles)
        val removed = report.removed.single()
        assertEquals(listOf("gone", gone, "2"), listOf(removed.name, removed.file, removed.baseLine.toString()))
        assertEquals(Triple(false, emptyList<String>(), emptyList<String>()), removed.summary())
    }

    @Test
    fun `hunks that do not rebuild the base from the working tree name no removal`() {
        val stale = rename.replace("+fun new() = 1", "+fun new() = 2")
        val report = collect(stale, listOf(listed, usesOfNew), emptyList(), emptyList())

        assertEquals(listOf("REMOVED_BASE_UNREADABLE:$file"), report.completeness.reasons)
        assertEquals(emptyList<AffectedRemovedEntry>(), report.removed)
    }

    @Test
    fun `a name spelled by too many files is not checked`() {
        val many = (0..AFFECTED_REMOVED_FILES).joinToString("") { "src/main/U$it.kt\u0000" }
        val report =
            collect(
                rename,
                listOf(listed, usesOfNew, noOther),
                listOf(spellingArguments(setOf("old")) to exited(many)),
                emptyList(),
            )

        assertEquals(listOf("REMOVED_CHECK_LIMIT:old"), report.completeness.reasons)
    }

    @Test
    fun `files past the check limit are left unchecked in removal order`() {
        val names = listOf("one", "two", "three")
        val threeRemoved =
            "diff --git a/$file b/$file\n--- a/$file\n+++ b/$file\n@@ -1,3 +1 @@\n" +
                names.joinToString("") { "-fun $it() = 1\n" } +
                "+fun new() = 1\n"
        // The first two names fill the limit exactly; the third shares one checked file and adds one.
        val spelling =
            names.take(2).associateWith { name -> (1..AFFECTED_REMOVED_FILES).map { "src/main/$name$it.kt" } }
        val third = listOf("src/main/one1.kt", "src/main/three.kt")
        val greps =
            (spelling + ("three" to third)).map { (name, files) ->
                spellingArguments(setOf(name)) to exited(files.joinToString("") { "$it\u0000" })
            }
        val report =
            collect(
                threeRemoved,
                listOf(listed, usesOfNew) + names.map { searchAction(it) to AffectedReplyFixtures.listed(file) },
                greps,
                spelling.values.flatten().map { it to AffectedDiagnosticRead.Checked(emptyList()) },
            )

        assertEquals(AFFECTED_CHECKED_FILES, spelling.values.flatten().size)
        assertEquals(listOf("REMOVED_CHECK_LIMIT:three"), report.completeness.reasons)
        assertEquals(listOf(true, true, false), report.removed.map { it.completeness.proven() })
    }

    @Test
    fun `a file whose diagnostics are not proven, or a search that is not, leaves the removal unproven`() {
        val qualified =
            collect(
                rename,
                listOf(listed, usesOfNew, noOther),
                listOf(spelledInUse),
                listOf(use to AffectedDiagnosticRead.Qualified),
            )
        val rejected =
            AffectedReplyFixtures.executionRejected(QueryExecutionRejectionDocument.DISCOVERY_SOURCE_SET_NOT_IN_MODEL)
        val unsearched =
            collect(
                rename,
                listOf(listed, usesOfNew, searchAction("old") to rejected),
                listOf(spellingArguments(setOf("old")) to AffectedGitRun.Exited(1, ByteArray(0))),
                emptyList(),
            )

        assertEquals(listOf("REMOVED_DIAGNOSTICS_UNPROVEN:old:$use"), qualified.completeness.reasons)
        assertEquals(listOf("REMOVED_SEARCH_UNPROVEN:old"), unsearched.completeness.reasons)
    }

    @Test
    fun `an operator, an override or a data component leaves the removal unproven`() {
        val operator = "operator fun plus(other: A) = other\n"
        val removal = "diff --git a/$file b/$file\n--- a/$file\n+++ b/$file\n@@ -2 +1,0 @@\n-$operator"
        val report =
            collect(
                removal,
                listOf(
                    listingAction(file) to AffectedReplyFixtures.listed(file, rowNew),
                    usesOfNew,
                    searchAction("plus") to AffectedReplyFixtures.listed(file),
                ),
                listOf(spellingArguments(setOf("plus")) to AffectedGitRun.Exited(1, ByteArray(0))),
                emptyList(),
            )

        assertEquals(listOf("REMOVED_OPERATOR:plus"), report.completeness.reasons)
    }

    @Test
    fun `a relation directory holds the text search, and a source policy leaves each removal unproven`() {
        val inMain = listOf("--", "src/main/*.kt", "src/main/*.kts", "src/main/*.java")
        fun scoped(policy: CliSourcePolicy): AffectedReport {
            val domain = CliSourceDomain(null, "src/main/", policy, CliGeneratedSources.INCLUDE)
            val request = SitesRequest("exact:v5:N", domain, SitesCallableReferences.LISTED, SitesAccounting.OMITTED)
            return collect(
                rename,
                listOf(listed, firstAction(request) to SitesReplyFixtures.page(), noOther),
                listOf(spellingArguments(setOf("old"), inMain) to exited("$use\u0000")),
                listOf(brokenUse),
                domain = domain,
            )
        }

        val directory = scoped(CliSourcePolicy.PRODUCTION_AND_TEST)
        val production = scoped(CliSourcePolicy.PRODUCTION_ONLY)

        assertEquals(Triple(true, listOf("$use:1"), emptyList<String>()), directory.removed.single().summary())
        assertEquals(listOf("REMOVED_DOMAIN_UNAPPLIED:old"), production.completeness.reasons)
        assertEquals(
            Triple(false, listOf("$use:1"), listOf("REMOVED_DOMAIN_UNAPPLIED:old")),
            production.removed.single().summary(),
        )
    }

    @Test
    fun `a directory that a pathspec cannot hold exactly is not applied`() {
        fun patterns(directory: String) =
            removedPatterns(
                CliSourceDomain(null, directory, CliSourcePolicy.PRODUCTION_AND_TEST, CliGeneratedSources.INCLUDE)
            )

        assertEquals(listOf("--", "*.kt", "*.kts", "*.java"), patterns("."))
        assertEquals(listOf("--", "a/b/*.kt", "a/b/*.kts", "a/b/*.java"), patterns("a/b"))
        assertEquals(listOf(null, null, null, null), listOf("a/*", "../a", "a//b", ":(top)a").map(::patterns))
    }

    @Test
    fun `a call through an import alias is a broken use, and a type alias leaves the removal unproven`() {
        fun checked(text: String, vararg spelled: String): AffectedReport {
            // Each error covers the name at the first place of its spelled text; a call is spelled with its `()`.
            val errors = spelled.map {
                AffectedError(text.indexOf(it), text.indexOf(it) + it.removeSuffix("()").length)
            }
            return collect(
                rename,
                listOf(listed, usesOfNew, noOther),
                listOf(spelledInUse),
                listOf(use to AffectedDiagnosticRead.Checked(errors)),
                texts = mapOf(file to current, use to text),
            )
        }

        val imported = checked("import demo.old as renamed\nfun use() = renamed()\n", "old", "renamed()")
        val aliased = checked("typealias Legacy = old\n", "old")
        val multiline = checked("typealias Legacy =\n    old\n", "old")
        val nextLine = checked("typealias Other = Int\nfun use() = old()\n", "old")
        val importedType = checked("import demo.old as Renamed\ntypealias Legacy = Renamed\n", "old")

        assertEquals(Triple(true, listOf("$use:1", "$use:2"), emptyList<String>()), imported.removed.single().summary())
        assertEquals(listOf("REMOVED_TYPE_ALIASED:old:$use"), aliased.completeness.reasons)
        assertEquals(
            Triple(false, listOf("$use:1"), listOf("REMOVED_TYPE_ALIASED:old:$use")),
            aliased.removed.single().summary(),
        )
        assertEquals(listOf("REMOVED_TYPE_ALIASED:old:$use"), multiline.completeness.reasons)
        assertEquals(Triple(true, listOf("$use:2"), emptyList<String>()), nextLine.removed.single().summary())
        assertEquals(listOf("REMOVED_TYPE_ALIASED:old:$use"), importedType.completeness.reasons)
    }

    @Test
    fun `a removed type that its source names Companion is checked`() {
        val removal = rename.replace("-fun old() = 1", "-object Companion")
        val report =
            collect(
                removal,
                listOf(listed, usesOfNew, searchAction("Companion") to AffectedReplyFixtures.listed(file)),
                listOf(spellingArguments(setOf("Companion")) to AffectedGitRun.Exited(1, ByteArray(0))),
                emptyList(),
            )

        assertEquals(listOf("Companion"), report.removed.map { it.name })
        assertEquals(Triple(true, emptyList<String>(), emptyList<String>()), report.removed.single().summary())
    }

    @Test
    fun `an enum entry behind a qualified annotation is removed under its own name`() {
        val enumFile = "enum class E {\n    KEPT,\n}\n"
        val removal =
            "diff --git a/$file b/$file\n--- a/$file\n+++ b/$file\n@@ -2 +1,0 @@\n" +
                "-    @kotlin.Deprecated(\"old\") GONE,\n"
        val type = AffectedReplyFixtures.declaration("exact:v5:E", SymbolKindDocument.CLASSLIKE, "E", file, 0, 28)
        val kept = AffectedReplyFixtures.declaration("exact:v5:K", SymbolKindDocument.ENUM_ENTRY, "KEPT", file, 19, 23)
        val usesOfType =
            firstAction(SitesRequest("exact:v5:E", null, SitesCallableReferences.LISTED, SitesAccounting.OMITTED)) to
                SitesReplyFixtures.page()
        val report =
            collect(
                diff = removal,
                calls =
                    listOf(
                        listingAction(file) to AffectedReplyFixtures.listed(file, type, kept),
                        usesOfType,
                        searchAction("GONE") to AffectedReplyFixtures.listed(file),
                    ),
                grep = listOf(spellingArguments(setOf("GONE")) to AffectedGitRun.Exited(1, ByteArray(0))),
                checks = emptyList(),
                texts = mapOf(file to enumFile),
                changedSet = listOf(changedSetAction(listOf("exact:v5:E")) to AffectedReplyFixtures.changedSet(type)),
            )

        assertEquals(listOf("GONE"), report.removed.map { it.name })
        assertEquals(Triple(true, emptyList<String>(), emptyList<String>()), report.removed.single().summary())
    }

    @Test
    fun `syntax that the base census does not read leaves each removal of its file unproven`() {
        val unread = rename.replace("-fun old() = 1", "-fun old() = 1; fun stray = 2")
        val report = collect(unread, listOf(listed, usesOfNew, noOther), listOf(spelledInUse), listOf(brokenUse))

        assertEquals(listOf("REMOVED_CENSUS_UNREAD:$file:1"), report.completeness.reasons)
        assertEquals(listOf("old"), report.removed.map { it.name })
        assertEquals(Triple(false, listOf("$use:1"), emptyList<String>()), report.removed.single().summary())
        assertFalse(report.completeness.proven())
    }

    private fun AffectedRemovedEntry.summary() = Triple(completeness.proven(), production, completeness.reasons)

    private fun resource(name: String) = checkNotNull(javaClass.getResource("/$name")).readText()

    @Test
    fun `a member that moves to another type of the same file stays a removal from the type that held it`() {
        val moved = "src/main/Moved.kt"
        val diff =
            "diff --git a/$moved b/$moved\n--- a/$moved\n+++ b/$moved\n@@ -1,2 +1,2 @@\n" +
                "-class A { fun gone() = 1 }\n-class B {}\n+class A {}\n+class B { fun gone() = 1 }\n"
        val parsed = (parseAffectedDiff(diff.toByteArray()) as Refinement.Refined).value
        val texts = mapOf(moved to "class A {}\nclass B { fun gone() = 1 }\n")

        val result = affectedRemovals(parsed, files(texts), mapOf(moved to setOf("A", "B", "gone")), emptySet())

        // B still declares gone, so the removal keeps a remaining count, and its uses stay unproven.
        val removal = result.removals.single()
        assertEquals(
            listOf<Any?>("gone", AffectedKind.FUNCTION, "A", 1),
            listOf(removal.declaration.name, removal.declaration.kind, removal.declaration.owner, removal.remaining),
        )
        assertEquals(emptyList<AffectedCensusReason>(), result.reasons)
    }
}
