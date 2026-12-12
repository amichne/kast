package io.github.amichne.kast.symbol.intellij

import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.ConstrainedSymbolDiscoveryTarget
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryBudget
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryByteLimit
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryContainment
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDeclarationKinds
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectory
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectoryConstraint
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryMatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryOutcome
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryPattern
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryRequest
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryTarget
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
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance

/**
 * An enum entry is a declaration of its own kind. A name selection that includes [ALL_KINDS] selects a Kotlin entry or
 * a Java enum constant as a candidate. Kinds without the entry family prove the entry outside the selection, so the
 * classlike family that native indexes share with entries never qualifies the result.
 */
class EnumEntrySelectionNativeTest : HeavyPlatformTestCase() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    override fun runInDispatchThread() = false

    fun testEnumEntryNameSelectsTheEntry() {
        prepareSources(mapOf("Outcome.kt" to "package sample\n\nenum class Outcome { $TARGET, ACCEPTED }\n"))
        ApplicationManager.getApplication().runReadAction {
            assertEquals(listOf("Outcome.kt"), discover().completeFiles())
        }
    }

    fun testSameNamePropertyIsSelectedBesideTheEnumEntry() {
        prepareSources(
            mapOf(
                "Outcome.kt" to "package sample\n\nenum class Outcome { $TARGET, ACCEPTED }\n",
                "Codes.kt" to "package sample\n\nval $TARGET: Int = 1\n",
            )
        )
        ApplicationManager.getApplication().runReadAction {
            assertEquals(listOf("Codes.kt", "Outcome.kt"), discover().completeFiles())
        }
    }

    fun testJavaEnumConstantIsSelected() {
        prepareSources(mapOf("Mode.java" to "package sample;\n\npublic enum Mode { $TARGET, ACCEPTED }\n"))
        ApplicationManager.getApplication().runReadAction {
            assertEquals(listOf("Mode.java"), discover().completeFiles())
        }
    }

    fun testKindsWithoutTheEntryFamilyProveTheEntryOutsideTheSelection() {
        prepareSources(mapOf("Outcome.kt" to "package sample\n\nenum class Outcome { $TARGET, ACCEPTED }\n"))
        val kindSets =
            listOf(
                setOf(CompilerSymbolKind.CLASSLIKE),
                ALL_KINDS - CompilerSymbolKind.ENUM_ENTRY,
            )
        ApplicationManager.getApplication().runReadAction {
            for (kinds in kindSets) {
                assertEquals("$kinds", emptyList<String>(), discover(kinds).completeFiles())
            }
        }
    }

    fun testScopedAndDirectoryRoutesSelectTheEntryToo() {
        prepareSources(mapOf("Outcome.kt" to "package sample\n\nenum class Outcome { $TARGET, ACCEPTED }\n"))
        val routes =
            listOf(
                Route(ALL_KINDS, SymbolDiscoveryMatch.FUZZY, directory = null),
                Route(ALL_KINDS, SymbolDiscoveryMatch.EXACT_NAME, directory = "src"),
            )
        ApplicationManager.getApplication().runReadAction {
            for (route in routes) {
                val outcome = discover(route.kinds, route.match, route.directory)
                assertEquals("$route", listOf("Outcome.kt"), outcome.completeFiles())
            }
        }
    }

    fun testAllSelectionIncludesEntriesOnlyWithTheirKind() {
        prepareSources(mapOf("Outcome.kt" to "package sample\n\nenum class Outcome { $TARGET, ACCEPTED }\n"))
        val all = SymbolDiscoveryTarget.All(SymbolNameDiscoveryKind.SYMBOL)
        ApplicationManager.getApplication().runReadAction {
            assertEquals(
                listOf("ACCEPTED", TARGET, "Outcome"),
                discover(ALL_KINDS, target = all).completeNames(),
            )
            assertEquals(
                listOf("Outcome"),
                discover(ALL_KINDS - CompilerSymbolKind.ENUM_ENTRY, target = all).completeNames(),
            )
        }
    }

    private fun SymbolDiscoveryOutcome.completeNames(): List<String> {
        assertTrue(toString(), this is SymbolDiscoveryOutcome.Complete)
        return (this as SymbolDiscoveryOutcome.Complete).batch.candidates.map { it.name.value }.sorted()
    }

    /** A complete selection, as the sorted file names of its candidates, all named [TARGET]. */
    private fun SymbolDiscoveryOutcome.completeFiles(): List<String> {
        assertTrue(toString(), this is SymbolDiscoveryOutcome.Complete)
        val candidates = (this as SymbolDiscoveryOutcome.Complete).batch.candidates
        assertEquals(candidates.map { TARGET }, candidates.map { it.name.value })
        return candidates.map { it.location.file.stableValue.substringAfterLast('/') }.sorted()
    }

    private data class Route(
        val kinds: Set<CompilerSymbolKind>,
        val match: SymbolDiscoveryMatch,
        val directory: String?,
    )

    private fun discover(
        kinds: Set<CompilerSymbolKind> = ALL_KINDS,
        match: SymbolDiscoveryMatch = SymbolDiscoveryMatch.EXACT_NAME,
        directory: String? = null,
        target: ConstrainedSymbolDiscoveryTarget =
            SymbolDiscoveryTarget.Name(
                kind = SymbolNameDiscoveryKind.SYMBOL,
                pattern = SymbolDiscoveryPattern.parse(TARGET).refined(),
                match = match,
                locals = SymbolLocalDeclarationPolicy.INCLUDE,
            ),
    ): SymbolDiscoveryOutcome {
        val request = request(kinds, target, directory)
        val compiled = IntellijSearchScopeCompiler(request.constraints).compile(project, request.scope, model(request))
        assertTrue(compiled.toString(), compiled is IntellijSearchScopeCompilation.Compiled)
        val scope = (compiled as IntellijSearchScopeCompilation.Compiled).capability
        val execution =
            IntellijNativeDiscoveryQuery(
                    environmentState = { project.discoveryEnvironmentState() },
                    cancellationCheck = {},
                )
                .discoverNative(project, scope, request)
        assertTrue(execution.toString(), execution is IntellijNativeDiscoveryExecution.Produced)
        return (execution as IntellijNativeDiscoveryExecution.Produced).outcome
    }

    private fun prepareSources(files: Map<String, String>) {
        ApplicationManager.getApplication().invokeAndWait {
            WriteCommandAction.runWriteCommandAction(project) {
                val root = getOrCreateProjectBaseDir().createChildDirectory(this, "src")
                ModuleRootModificationUtil.updateModel(module) { model ->
                    model.addContentEntry(root).addSourceFolder(root, false)
                }
                for ((name, text) in files) {
                    root.createChildData(this, name).setBinaryContent(text.toByteArray())
                }
            }
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
    }

    private fun request(
        kinds: Set<CompilerSymbolKind>,
        target: ConstrainedSymbolDiscoveryTarget,
        directory: String?,
    ): SymbolDiscoveryRequest {
        val root = CanonicalWorkspaceRoot.fromCanonicalPath(getOrCreateProjectBaseDir().toNioPath()).refined()
        return SymbolDiscoveryRequest(
            scope =
                SymbolSearchScopeRequest(
                    SemanticReadLease(root, readTestGeneration(1).refined()),
                    SymbolSearchScope.Workspace(
                        SymbolSourceKindPolicy.PRODUCTION_ONLY,
                        SymbolGeneratedSourcePolicy.EXCLUDE,
                        SymbolLibraryPolicy.EXCLUDE,
                    ),
                ),
            target = target,
            budget =
                SymbolDiscoveryBudget(
                    ResourceBudget(
                        ResultLimit.parse(RESULT_GRANT).refined(),
                        WorkUnitLimit.parse(WORK_GRANT).refined(),
                        ElapsedTimeLimitMillis.parse(ELAPSED_GRANT).refined(),
                    ),
                    SymbolDiscoveryByteLimit.parse(BYTE_GRANT).refined(),
                ),
            constraints =
                SymbolDiscoveryConstraints(
                    directory?.let { path ->
                        SymbolDiscoveryDirectoryConstraint(
                            SymbolDiscoveryDirectory.parse(path).refined(),
                            SymbolDiscoveryContainment.DESCENDANTS,
                        )
                    },
                    null,
                    SymbolDiscoveryDeclarationKinds.from(kinds).refined(),
                ),
        )
    }

    private fun model(request: SymbolDiscoveryRequest) =
        WorkspaceSearchScopeModel.compile(
            request.scope.lease.workspaceRoot,
            ImportedWorkspaceModelState.COMPLETE,
            listOf(
                WorkspaceSourceRootBoundary(
                    ideaModuleName = module.name,
                    linkedBuildRoot = getOrCreateProjectBaseDir().toNioPath(),
                    gradleProjectPath = ":app",
                    sourceSetName = "main",
                    sourceRoot = getOrCreateProjectBaseDir().toNioPath().resolve("src"),
                    sourceKind = WorkspaceSourceRootKind.PRODUCTION,
                    provenance = WorkspaceSourceRootProvenance.AUTHORED,
                )
            ),
        )

    private fun <V, F> Refinement<V, F>.refined(): V =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Fixture rejected: $failure")
        }

    private companion object {
        const val TARGET = "MIGRATION_REJECTED"
        const val RESULT_GRANT = 20
        const val WORK_GRANT = 100_000L
        const val ELAPSED_GRANT = 60_000L
        const val BYTE_GRANT = 100_000L

        /** Every declaration kind, so the request is the same before and after the kind set changes. */
        val ALL_KINDS = CompilerSymbolKind.entries.toSet()
    }
}
