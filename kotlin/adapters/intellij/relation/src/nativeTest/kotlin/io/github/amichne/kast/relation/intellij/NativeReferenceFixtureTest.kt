package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.symbol.contract.CanonicalWorkspaceFilePath
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration

/** Two effect-boundary cases share only their case-owned native project and fixed reference oracle. */
abstract class NativeReferenceFixtureTest : HeavyPlatformTestCase() {
    protected abstract val fixtureSdkName: String

    override fun getModuleType() = JavaModuleType.getModuleType()

    protected fun prepareReferenceFixture(
        targetSource: String = "package proof\nfun target() = 1\n",
        callerSource: String = "package consumer\nfun caller() = proof.target()\n",
        selectTarget: (KtFile) -> KtNamedDeclaration = { it.declarations.single() as KtNamedDeclaration },
    ): NativeReferenceFixture =
        prepareNamedCallerFixture(
            targetSource = targetSource,
            callerName = "Caller.kt",
            callerSource = callerSource,
            selectTarget = selectTarget,
        )

    /** The fixture of [prepareReferenceFixture] with a caller file of another name, such as a Java source. */
    protected fun prepareNamedCallerFixture(
        targetSource: String,
        callerName: String,
        callerSource: String,
        selectTarget: (KtFile) -> KtNamedDeclaration,
    ): NativeReferenceFixture {
        val base = getOrCreateProjectBaseDir()
        val source =
            WriteCommandAction.writeCommandAction(project).compute<VirtualFile, RuntimeException> {
                base.createChildDirectory(this, "src")
            }
        val sdk = JavaSdk.getInstance().createJdk(fixtureSdkName, System.getProperty("java.home"), false)
        registerTestProjectJdk(sdk)
        ModuleRootModificationUtil.updateModel(module) { model ->
            model.sdk = sdk
            model.addContentEntry(source).addSourceFolder(source, false)
        }
        fun file(name: String, text: String): VirtualFile =
            WriteCommandAction.writeCommandAction(project).compute<VirtualFile, RuntimeException> {
                source.createChildData(this, name).also { it.setBinaryContent(text.toByteArray()) }
            }
        val targetFile = file("Target.kt", targetSource)
        val callerFile = file(callerName, callerSource)
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        val target = selectTarget(psiManager.findFile(targetFile) as KtFile)
        // A primary constructor has no name, so its own range places it.
        val targetOffset = (target.nameIdentifier ?: target).textRange.startOffset
        val request = nativeRelationRequest(base.toNioPath(), targetFile.toNioPath(), targetOffset)
        val model =
            WorkspaceSearchScopeModel.compile(
                request.subject.lease.workspaceRoot,
                ImportedWorkspaceModelState.COMPLETE,
                listOf(
                    WorkspaceSourceRootBoundary(
                        ideaModuleName = module.name,
                        linkedBuildRoot = base.toNioPath(),
                        gradleProjectPath = ":main",
                        sourceSetName = "main",
                        sourceRoot = source.toNioPath(),
                        sourceKind = WorkspaceSourceRootKind.PRODUCTION,
                        provenance = WorkspaceSourceRootProvenance.AUTHORED,
                    )
                ),
            )
        return NativeReferenceFixture(
            project = project,
            target = target,
            callerFile = callerFile,
            request = request,
            model = model,
        )
    }

    protected fun assertPositiveControl(fixture: NativeReferenceFixture) {
        val rows = mutableListOf<Pair<String, Int>>()
        assertTrue(
            IntellijReadObservation.None.forEachReference(
                fixture.target,
                fixture.scope(IntellijReadObservation.None).nativeScope,
                nativeScopeTestAdmission(fixture.request, IntellijReadObservation.None),
            ) { reference ->
                rows += reference.element.containingFile.virtualFile.path to reference.element.textRange.startOffset
                assertSame(fixture.target, reference.resolve())
                true
            }
        )
        assertEquals(listOf(fixture.callerFile.path to CALLER_OFFSET), rows)
    }

    private companion object {
        const val CALLER_OFFSET = 38
    }
}

class NativeReferenceFixture
internal constructor(
    private val project: Project,
    val target: KtNamedDeclaration,
    val callerFile: VirtualFile,
    val request: RelationRequest,
    internal val model: WorkspaceSearchScopeModelCompilation,
) {
    internal suspend fun read(
        meaning: io.github.amichne.kast.relation.contract.RelationMeaning,
        observation: IntellijReadObservation = IntellijReadObservation.None,
        budget: io.github.amichne.kast.relation.contract.RelationBudget = request.budget,
    ): io.github.amichne.kast.relation.contract.RelationCompilation {
        val selected =
            com.intellij.openapi.application.readAction {
                val projection = IntellijK2RelationProjection(project, request.subject.lease.workspaceRoot)
                val evidence = (projection.project(target) as IntellijRelationDeclarationProjection.Projected).evidence
                reissuedNativeRelationRequest(request, evidence, meaning, budget)
            }
        return IntellijRelationCompilerQuery(observation = observation)
            .read(
                project = project,
                currentLease = selected.subject.lease,
                request = selected,
                modelCompilation = model,
            )
    }

    internal fun targetFileOnly(): NativeReferenceFixture {
        val file = target.containingFile.virtualFile.toNioPath()
        val scope =
            SymbolSearchScope.ExactFile(
                CanonicalWorkspaceFilePath.fromCanonicalPath(request.subject.lease.workspaceRoot, file).nativeRefined(),
                SymbolSourceKindPolicy.PRODUCTION_ONLY,
                SymbolGeneratedSourcePolicy.EXCLUDE,
            )
        return NativeReferenceFixture(
            project = project,
            target = target,
            callerFile = callerFile,
            request =
                nativeRelationRequest(
                    root = java.nio.file.Path.of(request.subject.lease.workspaceRoot.value),
                    file = file,
                    offset = checkNotNull(target.nameIdentifier).textRange.startOffset,
                    scope = scope,
                ),
            model = model,
        )
    }

    internal fun scope(
        observation: IntellijReadObservation,
        selected: RelationRequest = request,
    ): CompiledRelationScope =
        (IntellijRelationScopeCompiler()
                .compile(
                    project = project,
                    request = selected,
                    modelCompilation = model,
                    observation = observation,
                ) as IntellijRelationScopeCompilation.Compiled)
            .scope
}
