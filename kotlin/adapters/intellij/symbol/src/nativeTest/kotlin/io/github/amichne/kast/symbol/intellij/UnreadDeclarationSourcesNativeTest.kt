package io.github.amichne.kast.symbol.intellij

import com.intellij.testFramework.HeavyPlatformTestCase
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.SymbolCompilation
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryBatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryBudget
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryByteCount
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryByteLimit
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDeclarationKinds
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryElapsedNanoseconds
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryMatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryOutcome
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryPattern
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryRequest
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryTarget
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryTimings
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryWorkCount
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolLocalDeclarationPolicy
import io.github.amichne.kast.symbol.contract.SymbolNameDiscoveryKind
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSearchScopeRequest
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import io.github.amichne.kast.workspace.contract.assumedImported
import io.github.amichne.kast.workspace.intellij.read.UnreadSources
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking

/** A name in unread source leaves an exact search open only if a declaration of a requested kind has that name. */
class UnreadDeclarationSourcesNativeTest : HeavyPlatformTestCase() {
    fun testOnlyADeclarationOfARequestedKindLeavesTheSearchOpen() {
        write(
            "Unread.kt",
            "class Port\nfun Sale() = 1\nval cost = 2\nfun take(plain: Int) = plain\nclass Box(val size: Int)",
        )
        write("Till.java", "class Till<Cash> { int coins; void Sale() {} } enum Coin { PENNY }")

        assertEquals(setOf("Unread.kt"), open("Port", CompilerSymbolKind.CLASSLIKE))
        assertEquals(emptySet<String>(), open("Port", CompilerSymbolKind.FUNCTION))
        assertEquals(emptySet<String>(), open("Sale", CompilerSymbolKind.CLASSLIKE))
        assertEquals(setOf("Unread.kt", "Till.java"), open("Sale", CompilerSymbolKind.FUNCTION))
        assertEquals(setOf("Unread.kt"), open("cost", CompilerSymbolKind.PROPERTY, CompilerSymbolKind.FUNCTION))
        assertEquals(setOf("Unread.kt"), open("size", CompilerSymbolKind.PROPERTY))
        assertEquals(emptySet<String>(), open("plain", CompilerSymbolKind.PROPERTY))
        assertEquals(setOf("Till.java"), open("coins", CompilerSymbolKind.PROPERTY))
        assertEquals(emptySet<String>(), open("Cash", CompilerSymbolKind.CLASSLIKE))
        assertEquals(setOf("Till.java"), open("PENNY", CompilerSymbolKind.ENUM_ENTRY))
        assertEquals(emptySet<String>(), open("PENNY", CompilerSymbolKind.PROPERTY))
    }

    fun testARecordComponentIsAPropertyAndAnAccessor() {
        write("Lot.java", "record Lot(int amount) {}")

        assertEquals(setOf("Lot.java"), open("Lot", CompilerSymbolKind.CLASSLIKE))
        assertEquals(emptySet<String>(), open("Lot", CompilerSymbolKind.FUNCTION))
        assertEquals(setOf("Lot.java"), open("amount", CompilerSymbolKind.PROPERTY))
        assertEquals(setOf("Lot.java"), open("amount", CompilerSymbolKind.FUNCTION))
        assertEquals(emptySet<String>(), open("amount", CompilerSymbolKind.CLASSLIKE))
    }

    override fun runInDispatchThread() = false

    private val workspace: Path
        get() = getOrCreateProjectBaseDir().toNioPath()

    private fun write(name: String, text: String) {
        Files.writeString(Files.createDirectories(workspace.resolve("unread")).resolve(name), text)
    }

    /** The files that keep an exact search without a row open. */
    private fun open(name: String, vararg kinds: CompilerSymbolKind): Set<String> {
        val request = request(name, kinds.toSet())
        val batch =
            SymbolDiscoveryBatch.create(
                    request = request,
                    candidates = emptyList(),
                    encodedBytes = SymbolDiscoveryByteCount.parse(0).refined(),
                    examinedWorkUnits = SymbolDiscoveryWorkCount.parse(0).refined(),
                    timings =
                        SymbolDiscoveryTimings(
                            SymbolDiscoveryElapsedNanoseconds.Zero,
                            SymbolDiscoveryElapsedNanoseconds.Zero,
                        ),
                )
                .refined()
        val found = SymbolCompilation.Compiled(SymbolDiscoveryOutcome.Complete(batch), assumedImported)
        val qualified = runBlocking {
            UnreadDeclarationSources(project, UnreadSources(unreadRoots())).qualify(request, found)
        }
        return when (val outcome = (qualified as SymbolCompilation.Compiled).outcome) {
            is SymbolDiscoveryOutcome.Complete -> emptySet()
            is SymbolDiscoveryOutcome.Qualified ->
                outcome.unreadSources.map { it.toString().substringAfterLast('/').trimEnd(')') }.toSet()
        }
    }

    private fun unreadRoots() =
        when (
            val compiled =
                WorkspaceSearchScopeModel.compile(
                    CanonicalWorkspaceRoot.fromCanonicalPath(workspace).refined(),
                    ImportedWorkspaceModelState.COMPLETE,
                    listOf(
                        WorkspaceSourceRootBoundary(
                            ideaModuleName = module.name,
                            linkedBuildRoot = workspace,
                            gradleProjectPath = ":app",
                            sourceSetName = "main",
                            sourceRoot = workspace.resolve("unread"),
                            sourceKind = WorkspaceSourceRootKind.PRODUCTION,
                            provenance = WorkspaceSourceRootProvenance.AUTHORED,
                        )
                    ),
                )
        ) {
            is WorkspaceSearchScopeModelCompilation.Compiled -> compiled.model.sourceRoots
            is WorkspaceSearchScopeModelCompilation.Rejected -> error(compiled.failures)
        }

    private fun request(name: String, kinds: Set<CompilerSymbolKind>): SymbolDiscoveryRequest =
        SymbolDiscoveryRequest(
            scope =
                SymbolSearchScopeRequest(
                    SemanticReadLease(
                        CanonicalWorkspaceRoot.fromCanonicalPath(workspace).refined(),
                        readTestGeneration(1).refined(),
                    ),
                    SymbolSearchScope.Workspace(
                        SymbolSourceKindPolicy.PRODUCTION_ONLY,
                        SymbolGeneratedSourcePolicy.EXCLUDE,
                        SymbolLibraryPolicy.EXCLUDE,
                    ),
                ),
            target =
                SymbolDiscoveryTarget.Name(
                    kind = SymbolNameDiscoveryKind.SYMBOL,
                    pattern = SymbolDiscoveryPattern.parse(name).refined(),
                    match = SymbolDiscoveryMatch.EXACT_NAME,
                    locals = SymbolLocalDeclarationPolicy.EXCLUDE,
                ),
            budget =
                SymbolDiscoveryBudget(
                    ResourceBudget(
                        ResultLimit.parse(RESULT_GRANT).refined(),
                        WorkUnitLimit.parse(WORK_GRANT).refined(),
                        ElapsedTimeLimitMillis.parse(ELAPSED_GRANT).refined(),
                    ),
                    SymbolDiscoveryByteLimit.parse(BYTE_GRANT).refined(),
                ),
            constraints = SymbolDiscoveryConstraints(null, null, SymbolDiscoveryDeclarationKinds.from(kinds).refined()),
        )

    private fun <V, F> Refinement<V, F>.refined(): V =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Fixture rejected: $failure")
        }

    private companion object {
        const val RESULT_GRANT = 20
        const val WORK_GRANT = 1_000L
        const val ELAPSED_GRANT = 60_000L
        const val BYTE_GRANT = 100_000L
    }
}
