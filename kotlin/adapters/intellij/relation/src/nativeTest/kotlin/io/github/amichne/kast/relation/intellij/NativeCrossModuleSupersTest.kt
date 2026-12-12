package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction

/**
 * A supertype can live in a module that the subject's module depends on. That module cannot see the subject, so the
 * upward read must ask the compiler from the subject's side.
 */
class NativeCrossModuleSupersTest : NativeConventionFixture() {
    override val fixtureSdkName = "cross-module-supers-jdk"

    fun testSupersInAnUpstreamModuleAreTransitiveAndComplete() {
        val fixture = crossModuleFixture()
        assertEquals(listOf("Marker", "Root"), supers(fixture) { declaration<KtClassOrObject>(fixture, "Derived") })
        assertEquals(listOf("run", "run"), supers(fixture) { declaration<KtNamedFunction>(fixture, "run") })
        assertEquals(
            listOf("Derived", "Local", "Marker", "Root"),
            supers(fixture) { declaration<KtClassOrObject>(fixture, "Leaf") },
        )
    }

    private fun supers(fixture: NativeReferenceFixture, subject: () -> PsiNamedElement): List<String> {
        val result = fixture.relation(RelationMeaning.Supers, subject)
        assertTrue("Expected a complete supers read, received $result", result is RelationCompilation.Complete)
        return (result as RelationCompilation.Complete).batch.facts.map { it.source.name.value }.sorted()
    }

    private inline fun <reified Declaration : PsiNamedElement> declaration(
        fixture: NativeReferenceFixture,
        name: String,
    ): PsiNamedElement =
        PsiTreeUtil.collectElementsOfType(psiManager.findFile(fixture.callerFile) as KtFile, Declaration::class.java)
            .first { it.name == name }

    private fun crossModuleFixture(): NativeReferenceFixture {
        val single = conventionFixture(DOWNSTREAM)
        lateinit var upstream: VirtualFile
        ApplicationManager.getApplication().invokeAndWait {
            val base = createModule("base")
            upstream =
                WriteCommandAction.writeCommandAction(project).compute<VirtualFile, RuntimeException> {
                    val source = getOrCreateProjectBaseDir().createChildDirectory(this, "base")
                    source.createChildData(this, "Base.kt").setBinaryContent(UPSTREAM.toByteArray())
                    source
                }
            ModuleRootModificationUtil.updateModel(base) { model ->
                model.sdk = ModuleRootManager.getInstance(module).sdk
                model.addContentEntry(upstream).addSourceFolder(upstream, false)
            }
            ModuleRootModificationUtil.addDependency(module, base)
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        val root = getOrCreateProjectBaseDir().toNioPath()
        fun boundary(moduleName: String, path: String, source: VirtualFile) =
            WorkspaceSourceRootBoundary(
                ideaModuleName = moduleName,
                linkedBuildRoot = root,
                gradleProjectPath = path,
                sourceSetName = "main",
                sourceRoot = source.toNioPath(),
                sourceKind = WorkspaceSourceRootKind.PRODUCTION,
                provenance = WorkspaceSourceRootProvenance.AUTHORED,
            )
        val model =
            WorkspaceSearchScopeModel.compile(
                single.request.subject.lease.workspaceRoot,
                ImportedWorkspaceModelState.COMPLETE,
                listOf(boundary(module.name, ":main", single.callerFile.parent), boundary("base", ":base", upstream)),
            )
        return NativeReferenceFixture(
            project = project,
            target = single.target,
            callerFile = single.callerFile,
            request = single.request,
            model = model,
        )
    }
}

private val UPSTREAM =
    """
    package base
    interface Marker { fun run(): Int }
    open class Root : Marker { override fun run(): Int = 1 }
    """
        .trimIndent()

private val DOWNSTREAM =
    """
    package consumer
    import base.Root
    open class Derived : Root() { override fun run(): Int = 2 }
    interface Local
    class Leaf : Derived(), Local
    """
        .trimIndent()
