package io.github.amichne.kast.symbol.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.limits.FileSizeLimit
import com.intellij.psi.SingleRootFileViewProvider
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryBudget
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryByteLimit
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryCandidateLocation
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryContainment
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDeclarationKinds
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectory
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectoryConstraint
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryMatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryOutcome
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryPattern
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryQualification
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
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter

/**
 * A name search without locals reads the name indexes only; one with locals also reads source. Both are compared with
 * offsets taken from the fixture text.
 */
class LocalDeclarationPolicyNativeTest : HeavyPlatformTestCase() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    override fun runInDispatchThread() = false

    fun testExcludedLocalsAnswerFromTheIndexesWithoutReadingSource() {
        val _ = prepareSource("Shapes.kt", SHAPES)
        val result = discover("target", SymbolLocalDeclarationPolicy.EXCLUDE, FUNCTIONS_AND_PROPERTIES)
        assertEquals(IntellijDirectoryDiscoveryRoute.Existing, result.route)
        assertEquals(
            setOf(
                SHAPES.indexOf("fun target() = Unit"),
                SHAPES.indexOf("val target = 1"),
                SHAPES.indexOf("fun target(): Int"),
            ),
            complete(result.outcome),
        )
        assertEquals(0, result.observation.counters[IntellijReadCounter.DECLARATION_PSI_NODES_VISITED] ?: 0)
        assertEquals(
            INDEXED_LOCAL_FUNCTIONS,
            result.observation.counters[IntellijReadCounter.DISCOVERY_LOCAL_DECLARATIONS_EXCLUDED],
        )
    }

    fun testIncludedLocalsAlsoReadSource() {
        val _ = prepareSource("Shapes.kt", SHAPES)
        val result = discover("target", SymbolLocalDeclarationPolicy.INCLUDE, FUNCTIONS_AND_PROPERTIES)
        val offsets = complete(result.outcome)
        val localFunction = SHAPES.indexOf("fun target() = Unit", SHAPES.indexOf("fun target(): Int"))
        assertTrue(
            offsets.toString(),
            offsets.containsAll(
                setOf(
                    SHAPES.indexOf("fun target() = Unit"),
                    SHAPES.indexOf("val target = 1"),
                    SHAPES.indexOf("fun target(): Int"),
                    localFunction,
                    SHAPES.indexOf("val target = 2"),
                )
            ),
        )
        assertTrue((result.observation.counters[IntellijReadCounter.DECLARATION_PSI_NODES_VISITED] ?: 0) > 0)
    }

    fun testIncludedLocalsHoldEachMemberWhenLibrariesAreInScope() {
        val _ = prepareSource("Shapes.kt", SHAPES)
        val result =
            discover(
                name = "target",
                locals = SymbolLocalDeclarationPolicy.INCLUDE,
                kinds = FUNCTIONS_AND_PROPERTIES,
                libraries = SymbolLibraryPolicy.INCLUDE,
            )
        val declarations = Regex("(fun|val) target\\b").findAll(SHAPES).map { it.range.first }.toSet()
        assertEquals(declarations, complete(result.outcome))
    }

    fun testIncludedLocalsHoldALocalClassWhenLibrariesAreInScope() {
        val _ = prepareSource("Shapes.kt", SHAPES)
        val result =
            discover(
                name = "Local",
                locals = SymbolLocalDeclarationPolicy.INCLUDE,
                kinds = setOf(CompilerSymbolKind.CLASSLIKE),
                libraries = SymbolLibraryPolicy.INCLUDE,
            )
        assertEquals(setOf(SHAPES.indexOf("class Local")), complete(result.outcome))
    }

    fun testAnImplicitCompanionIsFoundWithoutLocals() {
        val source = "package demo\n\nclass Holder {\n    companion object\n}\n"
        val _ = prepareSource("Holder.kt", source)
        val result = discover("Companion", SymbolLocalDeclarationPolicy.EXCLUDE, setOf(CompilerSymbolKind.CLASSLIKE))
        assertEquals(setOf(source.indexOf("companion object")), complete(result.outcome))
    }

    fun testAFileTooLargeToIndexKeepsTheSearchIncomplete() {
        val source = "//" + "x".repeat(FileSizeLimit.getIntellisenseLimit("kt") + 1) + "\nclass OversizedTarget\n"
        val file = prepareSource("Oversized.kt", source)
        ApplicationManager.getApplication().runReadAction {
            assertTrue(SingleRootFileViewProvider.isTooLargeForIntelligence(file))
        }
        val result =
            discover("OversizedTarget", SymbolLocalDeclarationPolicy.EXCLUDE, setOf(CompilerSymbolKind.CLASSLIKE))
        val outcome = result.outcome
        assertTrue(outcome.toString(), outcome is SymbolDiscoveryOutcome.Qualified)
        assertTrue(
            outcome.toString(),
            SymbolDiscoveryQualification.PROVIDER_FAILURE in
                (outcome as SymbolDiscoveryOutcome.Qualified).qualifications.values,
        )
        assertTrue(outcome.batch.candidates.isEmpty())
    }

    private class Result(
        val route: IntellijDirectoryDiscoveryRoute,
        val outcome: SymbolDiscoveryOutcome,
        val observation: DiscoveryGrantObservation,
    )

    private fun discover(
        name: String,
        locals: SymbolLocalDeclarationPolicy,
        kinds: Set<CompilerSymbolKind>,
        libraries: SymbolLibraryPolicy = SymbolLibraryPolicy.EXCLUDE,
    ): Result {
        val request = request(name, locals, kinds, libraries)
        val observation = DiscoveryGrantObservation()
        return ApplicationManager.getApplication().runReadAction<Result> {
            val compiled =
                IntellijSearchScopeCompiler(request.constraints).compile(project, request.scope, model(request))
            assertTrue(compiled.toString(), compiled is IntellijSearchScopeCompilation.Compiled)
            val scope = (compiled as IntellijSearchScopeCompilation.Compiled).capability
            val query =
                IntellijNativeDiscoveryQuery(
                    environmentState = { project.discoveryEnvironmentState() },
                    cancellationCheck = {},
                    observation = observation,
                )
            Result(
                IntellijDirectoryDiscoveryPlan.select(scope, request),
                query.discoverNative(project, scope, request).produced(),
                observation,
            )
        }
    }

    /** The declaration offsets of a complete outcome. */
    private fun complete(outcome: SymbolDiscoveryOutcome): Set<Int> {
        assertTrue(outcome.toString(), outcome is SymbolDiscoveryOutcome.Complete)
        return (outcome as SymbolDiscoveryOutcome.Complete)
            .batch
            .candidates
            .map { (it.location as SymbolDiscoveryCandidateLocation.Declaration).offset.value }
            .toSet()
    }

    private fun prepareSource(name: String, source: String): VirtualFile {
        lateinit var file: VirtualFile
        ApplicationManager.getApplication().invokeAndWait {
            WriteCommandAction.runWriteCommandAction(project) {
                val base = getOrCreateProjectBaseDir()
                val root =
                    base.findChild("src")
                        ?: base.createChildDirectory(this, "src").also { created ->
                            ModuleRootModificationUtil.updateModel(module) { model ->
                                model.addContentEntry(created).addSourceFolder(created, false)
                            }
                        }
                file = root.createChildData(this, name)
                file.setBinaryContent(source.toByteArray())
            }
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        return file
    }

    private fun request(
        name: String,
        locals: SymbolLocalDeclarationPolicy,
        kinds: Set<CompilerSymbolKind>,
        libraries: SymbolLibraryPolicy,
    ): SymbolDiscoveryRequest {
        val root = CanonicalWorkspaceRoot.fromCanonicalPath(getOrCreateProjectBaseDir().toNioPath()).refined()
        return SymbolDiscoveryRequest(
            scope =
                SymbolSearchScopeRequest(
                    SemanticReadLease(root, readTestGeneration(1).refined()),
                    SymbolSearchScope.Workspace(
                        SymbolSourceKindPolicy.PRODUCTION_ONLY,
                        SymbolGeneratedSourcePolicy.EXCLUDE,
                        libraries,
                    ),
                ),
            target =
                SymbolDiscoveryTarget.Name(
                    kind =
                        if (kinds == setOf(CompilerSymbolKind.CLASSLIKE)) SymbolNameDiscoveryKind.CLASS
                        else SymbolNameDiscoveryKind.SYMBOL,
                    pattern = SymbolDiscoveryPattern.parse(name).refined(),
                    match = SymbolDiscoveryMatch.EXACT_NAME,
                    locals = locals,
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
            constraints =
                SymbolDiscoveryConstraints(
                    SymbolDiscoveryDirectoryConstraint(
                        SymbolDiscoveryDirectory.parse(".").refined(),
                        SymbolDiscoveryContainment.DESCENDANTS,
                    ),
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

    private fun IntellijNativeDiscoveryExecution.produced(): SymbolDiscoveryOutcome {
        assertTrue(toString(), this is IntellijNativeDiscoveryExecution.Produced)
        return (this as IntellijNativeDiscoveryExecution.Produced).outcome
    }

    private fun <V, F> Refinement<V, F>.refined(): V =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Fixture rejected: $failure")
        }

    private companion object {
        const val RESULT_GRANT = 20
        const val WORK_GRANT = 100_000L
        const val ELAPSED_GRANT = 60_000L
        const val BYTE_GRANT = 100_000L
        /** The function index also holds the local function and the members of the local class and anonymous object. */
        const val INDEXED_LOCAL_FUNCTIONS = 3
        val FUNCTIONS_AND_PROPERTIES = setOf(CompilerSymbolKind.FUNCTION, CompilerSymbolKind.PROPERTY)

        val SHAPES =
            """
            package demo

            class Owner {
                fun target() = Unit
                val target = 1
            }

            fun target(): Int {
                fun target() = Unit
                val target = 2
                class Local {
                    fun target() = Unit
                }
                return target
            }

            val holder = object {
                fun target() = Unit
            }
            """
                .trimIndent()
    }
}
