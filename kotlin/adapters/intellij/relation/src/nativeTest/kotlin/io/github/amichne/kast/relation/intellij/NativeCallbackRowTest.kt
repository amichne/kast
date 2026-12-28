package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.relation.contract.CallbackEvidenceClass
import io.github.amichne.kast.relation.contract.CallbackInPlaceProof
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.CallbackNamedCallPolicy
import io.github.amichne.kast.relation.contract.CallbackRow
import io.github.amichne.kast.relation.contract.CallbackRowAbsence
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationCallerAttribution
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.callbackRow
import java.nio.file.Path
import kotlinx.coroutines.runBlocking

/**
 * A proven non-inline callback edge is a named CALLERS row with its attribution; an unproven edge stays callback
 * evidence and names no caller.
 */
class NativeCallbackRowTest : NativeReferenceFixtureTest() {
    override val fixtureSdkName = "callback-row-jdk"

    override fun runInDispatchThread() = false

    fun testFormalThatRunsTheLambdaNamesTheLexicalOwner() {
        val batch = callers("fun invoke(block: () -> Int) = block()\nfun caller() { invoke { proof.target() } }")
        assertEquals(
            listOf(
                "caller" to
                    RelationCallerAttribution.CallbackInPlace(
                        CallbackInPlaceProof.CompilerScan,
                        CallbackEvidenceClass.SCANNED_BODY,
                    )
            ),
            batch.namedRows(),
        )
        assertTrue(batch.callbackObservations.single().policy is CallbackNamedCallPolicy.Excluded)
    }

    fun testLazyDelegateNamesTheProperty() {
        val batch = callers("val client by kotlin.lazy { proof.target() }")
        assertEquals(
            listOf(
                "client" to
                    RelationCallerAttribution.CallbackDeferred(CallbackEvidenceClass.REVIEWED_STANDARD_LIBRARY_CONTRACT)
            ),
            batch.namedRows(),
        )
    }

    fun testUnqualifiedLazyDelegateNamesTheProperty() {
        val batch = callers("val client by lazy { proof.target() }")
        assertEquals(
            listOf(
                "client" to
                    RelationCallerAttribution.CallbackDeferred(CallbackEvidenceClass.REVIEWED_STANDARD_LIBRARY_CONTRACT)
            ),
            batch.namedRows(),
        )
    }

    fun testRenamedLazyDelegateOfAMemberNamesTheProperty() {
        val batch =
            callers("import kotlin.lazy as deferred\nclass Holder { val client by deferred { proof.target() } }")
        assertEquals(
            listOf(
                "client" to
                    RelationCallerAttribution.CallbackDeferred(CallbackEvidenceClass.REVIEWED_STANDARD_LIBRARY_CONTRACT)
            ),
            batch.namedRows(),
        )
    }

    fun testLabeledLazyInitializerOfAMemberNamesTheProperty() {
        val batch = callers("class Holder { val client by lazy(initializer = saved@ { proof.target() }) }")
        assertEquals(
            listOf(
                "client" to
                    RelationCallerAttribution.CallbackDeferred(CallbackEvidenceClass.REVIEWED_STANDARD_LIBRARY_CONTRACT)
            ),
            batch.namedRows(),
        )
    }

    fun testLabeledLazyDelegateOfAMemberNamesTheProperty() {
        val batch = callers("class Holder { val client by saved@ lazy { proof.target() } }")
        assertEquals(
            listOf(
                "client" to
                    RelationCallerAttribution.CallbackDeferred(CallbackEvidenceClass.REVIEWED_STANDARD_LIBRARY_CONTRACT)
            ),
            batch.namedRows(),
        )
    }

    fun testLazyValueOutsideADelegateNamesNoCaller() {
        val batch = callers("val client = kotlin.lazy { proof.target() }")
        assertEquals(emptyList<Pair<String, RelationCallerAttribution>>(), batch.namedRows())
        assertEquals(
            CallbackRow.None(CallbackRowAbsence.DeferredOutsideDelegate),
            batch.callbackObservations.single().callbackRow(),
        )
    }

    fun testStoredLambdaNamesNoCaller() {
        val batch = callers("fun interface Gateway { fun open(): Int }\nfun build() = Gateway { proof.target() }")
        assertEquals(emptyList<Pair<String, RelationCallerAttribution>>(), batch.namedRows())
        assertTrue(batch.callbackObservations.single().callbackRow() is CallbackRow.None)
    }

    fun testLambdaPassedToAMemberWithoutABodyNamesNoCaller() {
        val batch =
            callers(
                "interface Recorder { fun record(block: () -> Int) }\n" +
                    "fun caller(r: Recorder) { r.record { proof.target() } }"
            )
        assertEquals(emptyList<Pair<String, RelationCallerAttribution>>(), batch.namedRows())
        assertEquals(
            CallbackRow.None(CallbackRowAbsence.Flow(CallbackInvocationFlowCause.UNIMPLEMENTED_CALLEE)),
            batch.callbackObservations.single().callbackRow(),
        )
    }

    fun testLambdaForwardedToAMemberWithoutABodyNamesNoCaller() {
        val batch =
            callers(
                "interface Recorder { fun record(block: () -> Int) }\n" +
                    "fun every(r: Recorder, block: () -> Int) = r.record(block)\n" +
                    "fun caller(r: Recorder) { every(r) { proof.target() } }"
            )
        assertEquals(emptyList<Pair<String, RelationCallerAttribution>>(), batch.namedRows())
        assertTrue(batch.callbackObservations.single().callbackRow() is CallbackRow.None)
    }

    fun testLambdaPassedThroughAnInterfaceThatAnImplementationRunsNamesNoCaller() {
        val batch =
            callers(
                "interface Runner { fun run(block: () -> Int): Int }\n" +
                    "class Immediate : Runner { override fun run(block: () -> Int) = block() }\n" +
                    "fun caller(r: Runner) { r.run { proof.target() } }"
            )
        // The call resolves to the interface member, which has no body, although an implementation runs the lambda.
        assertEquals(emptyList<Pair<String, RelationCallerAttribution>>(), batch.namedRows())
        assertEquals(
            CallbackRow.None(CallbackRowAbsence.Flow(CallbackInvocationFlowCause.UNIMPLEMENTED_CALLEE)),
            batch.callbackObservations.single().callbackRow(),
        )
    }

    fun testOpenMemberBodyIsNotTheCodeThatRuns() {
        val batch =
            callers(
                "open class Base { open fun run(block: () -> Int): Int = block() }\n" +
                    "fun caller(b: Base) { b.run { proof.target() } }"
            )
        assertEquals(emptyList<Pair<String, RelationCallerAttribution>>(), batch.namedRows())
        assertEquals(
            CallbackRow.None(CallbackRowAbsence.Flow(CallbackInvocationFlowCause.OVERRIDABLE_CALLEE)),
            batch.callbackObservations.single().callbackRow(),
        )
    }

    fun testSuperCallRunsTheNamedBody() {
        val batch =
            callers(
                "open class Base { open fun run(block: () -> Int): Int = block() }\n" +
                    "class Child : Base() { override fun run(block: () -> Int): Int = super.run { proof.target() } }"
            )
        assertEquals(
            listOf(
                "run" to
                    RelationCallerAttribution.CallbackInPlace(
                        CallbackInPlaceProof.CompilerScan,
                        CallbackEvidenceClass.SCANNED_BODY,
                    )
            ),
            batch.namedRows(),
        )
    }

    fun testLambdaForwardedToASuperCallNamesTheLexicalOwner() {
        val batch =
            callers(
                "open class Base { open fun run(block: () -> Int): Int = block() }\n" +
                    "class Child : Base() {\n" +
                    "    fun each(block: () -> Int): Int = super.run(block)\n" +
                    "    fun caller(): Int = each { proof.target() }\n" +
                    "}"
            )
        assertEquals(
            listOf(
                "caller" to
                    RelationCallerAttribution.CallbackInPlace(
                        CallbackInPlaceProof.CompilerScan,
                        CallbackEvidenceClass.SCANNED_BODY,
                    )
            ),
            batch.namedRows(),
        )
    }

    fun testOverrideInAFinalClassStillNamesTheLexicalOwner() {
        val batch =
            callers(
                "interface Runner { fun run(block: () -> Int): Int }\n" +
                    "class Immediate : Runner { override fun run(block: () -> Int) = block() }\n" +
                    "fun caller() { Immediate().run { proof.target() } }"
            )
        assertEquals(
            listOf(
                "caller" to
                    RelationCallerAttribution.CallbackInPlace(
                        CallbackInPlaceProof.CompilerScan,
                        CallbackEvidenceClass.SCANNED_BODY,
                    )
            ),
            batch.namedRows(),
        )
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
