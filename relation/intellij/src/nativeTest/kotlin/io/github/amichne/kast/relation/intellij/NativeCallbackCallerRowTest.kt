package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.relation.contract.CallbackCallerRow
import io.github.amichne.kast.relation.contract.CallbackCallerRowAbsence
import io.github.amichne.kast.relation.contract.CallbackInPlaceProof
import io.github.amichne.kast.relation.contract.CallbackNamedCallPolicy
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationCallerAttribution
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.callerRow
import java.nio.file.Path
import kotlinx.coroutines.runBlocking

/**
 * A proven non-inline callback edge is a named CALLERS row with its attribution; an unproven edge stays callback
 * evidence and names no caller.
 */
class NativeCallbackCallerRowTest : NativeReferenceFixtureTest() {
    override val fixtureSdkName = "callback-caller-row-jdk"

    override fun runInDispatchThread() = false

    fun testFormalThatRunsTheLambdaNamesTheLexicalOwner() {
        val batch = callers("fun invoke(block: () -> Int) = block()\nfun caller() { invoke { proof.target() } }")
        assertEquals(
            listOf("caller" to RelationCallerAttribution.CallbackInPlace(CallbackInPlaceProof.CompilerScan)),
            batch.namedRows(),
        )
        assertTrue(batch.callbackObservations.single().policy is CallbackNamedCallPolicy.Excluded)
    }

    fun testLazyDelegateNamesTheProperty() {
        val batch = callers("val client by kotlin.lazy { proof.target() }")
        assertEquals(listOf("client" to RelationCallerAttribution.CallbackDeferred), batch.namedRows())
    }

    fun testUnqualifiedLazyDelegateNamesTheProperty() {
        val batch = callers("val client by lazy { proof.target() }")
        assertEquals(listOf("client" to RelationCallerAttribution.CallbackDeferred), batch.namedRows())
    }

    fun testLazyValueOutsideADelegateNamesNoCaller() {
        val batch = callers("val client = kotlin.lazy { proof.target() }")
        assertEquals(emptyList<Pair<String, RelationCallerAttribution>>(), batch.namedRows())
        assertEquals(
            CallbackCallerRow.None(CallbackCallerRowAbsence.DeferredOutsideDelegate),
            batch.callbackObservations.single().callerRow(),
        )
    }

    fun testStoredLambdaNamesNoCaller() {
        val batch = callers("fun interface Gateway { fun open(): Int }\nfun build() = Gateway { proof.target() }")
        assertEquals(emptyList<Pair<String, RelationCallerAttribution>>(), batch.namedRows())
        assertTrue(batch.callbackObservations.single().callerRow() is CallbackCallerRow.None)
    }

    private fun RelationBatch.namedRows(): List<Pair<String, RelationCallerAttribution>> = facts.map { fact ->
        fact.source.name.value to fact.attribution
    }

    private fun callers(source: String): RelationBatch {
        val fixture = fixture(source)
        val compilation = runBlocking { fixture.read(RelationMeaning.Callers) }
        assertTrue(
            "Expected exhausted relation read, received $compilation",
            compilation is RelationCompilation.Complete,
        )
        return (compilation as RelationCompilation.Complete).batch
    }

    private fun fixture(source: String): NativeReferenceFixture {
        lateinit var fixture: NativeReferenceFixture
        ApplicationManager.getApplication().invokeAndWait {
            fixture = prepareReferenceFixture()
            ModuleRootModificationUtil.updateModel(module) { model ->
                val library = model.moduleLibraryTable.createLibrary("caller-row-stdlib")
                val roots = library.modifiableModel
                val stdlib = Path.of(PathManager.getHomePath(), "plugins/Kotlin/kotlinc/lib/kotlin-stdlib.jar")
                roots.addRoot("jar://$stdlib!/", OrderRootType.CLASSES)
                roots.commit()
            }
            WriteCommandAction.runWriteCommandAction(project) {
                fixture.callerFile.setBinaryContent("package consumer\n$source\n".toByteArray())
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        return fixture
    }
}
