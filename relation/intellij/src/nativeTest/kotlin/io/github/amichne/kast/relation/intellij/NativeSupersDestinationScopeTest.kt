package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.EvidenceGeneration
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.relation.contract.RelationBudget
import io.github.amichne.kast.relation.contract.RelationByteLimit
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.relation.contract.RelationSearchBoundary
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile

/** A test-source super is outside a production-only destination domain, but that exclusion remains complete. */
class NativeSupersDestinationScopeTest : HeavyPlatformTestCase() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    override fun runInDispatchThread() = false

    fun testProductionOnlyDestinationsExcludeTestSourceSupers() {
        val fixture = fixture()
        val result = runBlocking { fixture.read() }
        assertTrue("Expected a complete supers read, received $result", result is RelationCompilation.Complete)
        assertTrue((result as RelationCompilation.Complete).batch.facts.isEmpty())
    }

    private inner class Fixture(
        private val root: CanonicalWorkspaceRoot,
        private val subject: PsiNamedElement,
        private val model: WorkspaceSearchScopeModelCompilation,
    ) {
        private val lease = SemanticReadLease(root, EvidenceGeneration.parse(1L).nativeRefined())
        private val subjectScope =
            SymbolSearchScope.Workspace(
                SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
                SymbolGeneratedSourcePolicy.EXCLUDE,
                SymbolLibraryPolicy.EXCLUDE,
            )
        private val destinationScope =
            SymbolSearchScope.Workspace(
                SymbolSourceKindPolicy.PRODUCTION_ONLY,
                SymbolGeneratedSourcePolicy.EXCLUDE,
                SymbolLibraryPolicy.EXCLUDE,
            )

        suspend fun read(): RelationCompilation {
            val request =
                readAction {
                    val evidence =
                        (IntellijK2RelationProjection(project, root).project(subject)
                                as IntellijRelationDeclarationProjection.Projected)
                            .evidence
                    val endpoint =
                        RelationEndpoint.resolve(lease, subjectScope, evidence).nativeRefined()
                    RelationRequest.start(
                        subject = endpoint,
                        meaning = RelationMeaning.Supers,
                        budget = BUDGET,
                        boundary =
                            RelationSearchBoundary.Explicit(destinationScope, sourceSets = mainSourceSet()),
                    )
                }
            return IntellijRelationCompilerQuery().read(
                project = project,
                currentLease = lease,
                request = request,
                modelCompilation = model,
            )
        }
    }

    private fun fixture(): Fixture {
        lateinit var fixture: Fixture
        ApplicationManager.getApplication().invokeAndWait {
            val base = getOrCreateProjectBaseDir()
            val created =
                WriteCommandAction.writeCommandAction(project).compute<Map<String, VirtualFile>, RuntimeException> {
                    val main = VfsUtil.createDirectoryIfMissing(base, "src/main/kotlin")
                    val test = VfsUtil.createDirectoryIfMissing(base, "src/test/kotlin")
                    val marker = main.createChildData(this, "Production.kt")
                    marker.setBinaryContent("package production\nfun marker() = 1\n".toByteArray())
                    val hierarchy = test.createChildData(this, "Hierarchy.kt")
                    hierarchy.setBinaryContent(TEST_HIERARCHY.toByteArray())
                    mapOf("main" to main, "test" to test, "hierarchy" to hierarchy)
                }
            val sdk = JavaSdk.getInstance().createJdk("supers-scope-jdk", System.getProperty("java.home"), false)
            registerTestProjectJdk(sdk)
            ModuleRootModificationUtil.updateModel(module) { model ->
                model.sdk = sdk
                val content = model.addContentEntry(base)
                content.addSourceFolder(created.getValue("main"), false)
                content.addSourceFolder(created.getValue("test"), true)
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
            val hierarchy = psiManager.findFile(created.getValue("hierarchy")) as KtFile
            val subject = PsiTreeUtil.collectElementsOfType(hierarchy, KtClassOrObject::class.java).single {
                it.name == "LegacyStore"
            }
            val root = CanonicalWorkspaceRoot.fromCanonicalPath(base.toNioPath()).nativeRefined()
            val model = importedModel(base, created)
            fixture = Fixture(root, subject, model)
        }
        return fixture
    }

    private fun importedModel(base: VirtualFile, roots: Map<String, VirtualFile>) =
        WorkspaceSearchScopeModel.compile(
            CanonicalWorkspaceRoot.fromCanonicalPath(base.toNioPath()).nativeRefined(),
            ImportedWorkspaceModelState.COMPLETE,
            listOf(
                boundary(
                    base = base,
                    root = roots.getValue("main"),
                    sourceSet = "main",
                    kind = WorkspaceSourceRootKind.PRODUCTION,
                ),
                boundary(
                    base = base,
                    root = roots.getValue("test"),
                    sourceSet = "test",
                    kind = WorkspaceSourceRootKind.TEST,
                ),
            ),
        )

    private fun boundary(
        base: VirtualFile,
        root: VirtualFile,
        sourceSet: String,
        kind: WorkspaceSourceRootKind,
    ) =
        WorkspaceSourceRootBoundary(
            ideaModuleName = module.name,
            linkedBuildRoot = base.toNioPath(),
            gradleProjectPath = ":app",
            sourceSetName = sourceSet,
            sourceRoot = root.toNioPath(),
            sourceKind = kind,
            provenance = WorkspaceSourceRootProvenance.AUTHORED,
        )

    private fun mainSourceSet() =
        io.github.amichne.kast.symbol.contract.SymbolDiscoverySourceSets.Exact.from(
            setOf(io.github.amichne.kast.workspace.contract.WorkspaceSourceSetName.parse("main").nativeRefined())
        )
            .nativeRefined()
}

private val TEST_HIERARCHY =
    """
    package consumer
    interface Store { fun save(key: String) }
    class LegacyStore : Store { override fun save(key: String) {} }
    """.trimIndent()

private val BUDGET =
    RelationBudget(
        ResourceBudget(
            ResultLimit.parse(64).nativeRefined(),
            WorkUnitLimit.parse(100_000L).nativeRefined(),
            ElapsedTimeLimitMillis.parse(60_000L).nativeRefined(),
        ),
        RelationByteLimit.parse(1_000_000L).nativeRefined(),
    )
