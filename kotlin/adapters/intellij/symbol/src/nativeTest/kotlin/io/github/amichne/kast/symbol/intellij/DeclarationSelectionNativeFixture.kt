package io.github.amichne.kast.symbol.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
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

/** Discovers declarations by name or as a whole in one source root of authored files. */
@Suppress("AbstractClassCanBeConcreteClass")
abstract class DeclarationSelectionNativeFixture : HeavyPlatformTestCase() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    override fun runInDispatchThread() = false

    protected fun SymbolDiscoveryOutcome.completeNames(): List<String> {
        assertTrue(toString(), this is SymbolDiscoveryOutcome.Complete)
        return (this as SymbolDiscoveryOutcome.Complete).batch.candidates.map { it.name.value }.sorted()
    }

    protected fun named(
        name: String,
        match: SymbolDiscoveryMatch = SymbolDiscoveryMatch.EXACT_NAME,
    ): SymbolDiscoveryTarget.Name =
        SymbolDiscoveryTarget.Name(
            kind = SymbolNameDiscoveryKind.SYMBOL,
            pattern = SymbolDiscoveryPattern.parse(name).refined(),
            match = match,
            locals = SymbolLocalDeclarationPolicy.INCLUDE,
        )

    protected fun discover(
        kinds: Set<CompilerSymbolKind> = ALL_KINDS,
        match: SymbolDiscoveryMatch = SymbolDiscoveryMatch.EXACT_NAME,
        directory: String? = null,
        target: ConstrainedSymbolDiscoveryTarget = named(TARGET, match),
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

    protected fun prepareSources(files: Map<String, String>) {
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

    protected fun request(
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

    protected fun model(request: SymbolDiscoveryRequest) =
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

    protected fun <V, F> Refinement<V, F>.refined(): V =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Fixture rejected: $failure")
        }

    protected companion object {
        const val TARGET = "MIGRATION_REJECTED"

        /** Every declaration kind, so the request is the same before and after the kind set changes. */
        val ALL_KINDS = CompilerSymbolKind.entries.toSet()

        private const val RESULT_GRANT = 20
        private const val WORK_GRANT = 100_000L
        private const val ELAPSED_GRANT = 60_000L
        private const val BYTE_GRANT = 100_000L
    }
}
