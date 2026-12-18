package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.relation.contract.ConventionSearchGap
import io.github.amichne.kast.relation.contract.ConventionTypeLinkRole
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationOmissionCause
import io.github.amichne.kast.relation.contract.RelationOmissionSample
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance

/**
 * A generic source delegate can produce any type, so native search can miss an operator call on its value. That matters
 * only where a value from the delegate can reach a call of the subject: in a searched module that sees the subject,
 * through that module's dependencies.
 */
class NativeConventionLinkScopeTest : NativeConventionFixture() {
    override val fixtureSdkName = "convention-link-scope-jdk"

    fun testADelegateThatNoCallerCanReachLeavesTheReadComplete() {
        val fixture = linkFixture(Edge.NONE)
        assertEquals(listOf("add"), fixture.complete("Money.plus", RelationMeaning.Callers).sources())
        fixture.complete("Money.plus", RelationMeaning.References)
    }

    fun testADelegateInADependencyOfTheCallerKeepsTheReadQualified() {
        assertQualified(linkFixture(Edge.MAIN_SEES_SIDE))
    }

    /** The searched module that sees the subject also owns the delegate. */
    fun testADelegateInADependentModuleKeepsTheReadQualified() {
        assertQualified(linkFixture(Edge.SIDE_SEES_MAIN))
    }

    private fun assertQualified(fixture: NativeReferenceFixture) {
        for (meaning in listOf(RelationMeaning.Callers, RelationMeaning.References)) {
            val read = fixture.relation("Money.plus", meaning)
            assertTrue("Money.plus $meaning must fail closed: $read", read is RelationCompilation.Qualified)
            assertTrue(
                "Only the convention rule may qualify $meaning: $read",
                RelationLimitation.PROVIDER_INCOMPLETE in (read as RelationCompilation.Qualified).coverage.limitations,
            )
            assertDelegateLinkNamed(read as RelationCompilation.Qualified, meaning)
        }
    }

    /** The omission names the generic delegate and locates its `getValue`, in place of a bare incomplete mark. */
    private fun assertDelegateLinkNamed(read: RelationCompilation.Qualified, meaning: RelationMeaning) {
        val omission = read.batch.omissions.single { it.reason == RelationLimitation.PROVIDER_INCOMPLETE }
        val cause = omission.cause
        assertTrue("$meaning must name the convention rule: $cause", cause is RelationOmissionCause.ConventionSearch)
        val gap = (cause as RelationOmissionCause.ConventionSearch).gap
        assertTrue("$meaning must name the type link: $gap", gap is ConventionSearchGap.TypeLink)
        val link = gap as ConventionSearchGap.TypeLink
        assertEquals(ConventionTypeLinkRole.GET_VALUE, link.role)
        val location = link.location
        assertTrue("$meaning must locate the link: $location", location is RelationOmissionSample.Located)
        val occurrence = (location as RelationOmissionSample.Located).occurrence
        assertTrue(occurrence.file.stableValue, occurrence.file.stableValue.endsWith("side/Held.kt"))
        val start = SIDE.indexOf("getValue")
        assertEquals(
            start to start + "getValue".length,
            occurrence.range.startInclusive to occurrence.range.endExclusive,
        )
    }

    private fun RelationBatch.sources(): List<String> = facts.map { it.source.name.value }

    private enum class Edge {
        NONE,
        MAIN_SEES_SIDE,
        SIDE_SEES_MAIN,
    }

    private fun linkFixture(edge: Edge): NativeReferenceFixture {
        val single = conventionFixture(MAIN)
        lateinit var sideRoot: VirtualFile
        ApplicationManager.getApplication().invokeAndWait {
            val side = createModule("side")
            sideRoot =
                WriteCommandAction.writeCommandAction(project).compute<VirtualFile, RuntimeException> {
                    val source = getOrCreateProjectBaseDir().createChildDirectory(this, "side")
                    source.createChildData(this, "Held.kt").setBinaryContent(SIDE.toByteArray())
                    source
                }
            ModuleRootModificationUtil.updateModel(side) { model ->
                model.sdk = ModuleRootManager.getInstance(module).sdk
                model.addContentEntry(sideRoot).addSourceFolder(sideRoot, false)
            }
            when (edge) {
                Edge.NONE -> Unit
                Edge.MAIN_SEES_SIDE -> ModuleRootModificationUtil.addDependency(module, side)
                Edge.SIDE_SEES_MAIN -> ModuleRootModificationUtil.addDependency(side, module)
            }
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
        // Both modules are searched, so only the dependency edges decide which delegate can matter.
        val model =
            WorkspaceSearchScopeModel.compile(
                single.request.subject.lease.workspaceRoot,
                ImportedWorkspaceModelState.COMPLETE,
                listOf(boundary(module.name, ":main", single.callerFile.parent), boundary("side", ":side", sideRoot)),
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

private val MAIN =
    """
    package consumer
    class Money { operator fun plus(other: Money) = this }
    fun add(a: Money, b: Money) = a + b
    """
        .trimIndent()

/** The delegate's type variable leaves every receiver possible. */
private val SIDE =
    """
    package side
    class Held<T>(private val value: T) { operator fun getValue(owner: Any?, property: Any?): T = value }
    """
        .trimIndent()
