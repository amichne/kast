package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.vfs.findPsiFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import org.jetbrains.kotlin.psi.KtClass

/**
 * The member that writes a Java lambda, method reference or anonymous class does not run it, so a callers read cannot
 * be complete.
 */
class NativeJavaFunctionValueTest : NativeConventionFixture() {
    override val fixtureSdkName = "java-function-value-jdk"

    fun testAFunctionValueNamesNoCallerAndLeavesTheReadIncomplete() {
        val fixture = fixture()
        for (target in listOf("inLambda", "inField", "referenced", "inAnonymousClass", "inSubclassArgument")) {
            val read = fixture.relation("Targets.$target", RelationMeaning.Callers)
            assertTrue("Expected a qualified read of $target, received $read", read is RelationCompilation.Qualified)
            read as RelationCompilation.Qualified
            assertEquals(target, setOf(RelationLimitation.UNSUPPORTED_ITEM), read.coverage.limitations)
            assertEquals(target, emptyList<Any>(), read.batch.facts)
        }
    }

    /** The lambda runs the construction, also when an anonymous class extends the class. */
    fun testAnAnonymousSubclassInALambdaNamesNoCaller() {
        val fixture = fixture()
        val read =
            fixture.relation(RelationMeaning.Callers) {
                PsiTreeUtil.findChildrenOfType(fixture.callerFile.findPsiFile(project), KtClass::class.java).single {
                    it.name == "Extended"
                }
            }
        assertTrue("Expected a qualified read, received $read", read is RelationCompilation.Qualified)
        read as RelationCompilation.Qualified
        assertEquals(emptyList<Any>(), read.batch.facts)
    }

    fun testAMemberCallKeepsItsCaller() {
        val fixture = fixture()
        val facts = fixture.complete("Targets.direct", RelationMeaning.Callers).facts
        assertEquals(listOf("calls"), facts.map { it.source.name.value })
    }

    fun testReferencesListEachUse() {
        val fixture = fixture()
        for (target in
            listOf(
                "inLambda",
                "inField",
                "referenced",
                "direct",
                "inAnonymousClass",
                "inSubclassArgument",
            )) assertEquals(
            target,
            1,
            fixture.complete("Targets.$target", RelationMeaning.References).facts.size,
        )
    }

    private fun fixture(): NativeReferenceFixture {
        val fixture = conventionFixture(KOTLIN)
        ApplicationManager.getApplication().invokeAndWait {
            WriteCommandAction.runWriteCommandAction(project) {
                val directory = fixture.callerFile.parent.createChildDirectory(this, "consumer")
                directory.createChildData(this, "Client.java").setBinaryContent(JAVA.toByteArray())
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        return fixture
    }
}

private val KOTLIN =
    """
    package consumer
    open class Extended
    object Targets {
        @JvmStatic fun inLambda(): Int = 1
        @JvmStatic fun inField(): Int = 1
        @JvmStatic fun referenced(): Int = 1
        @JvmStatic fun direct(): Int = 1
        @JvmStatic fun inAnonymousClass(): Int = 1
        @JvmStatic fun inSubclassArgument(): Int = 1
    }
    """
        .trimIndent()

private val JAVA =
    """
    package consumer;
    interface Supplier { int getAsInt(); }
    interface Maker { Object make(); }
    class Built { Built(int size) { } }
    class Client {
        private Supplier kept = () -> Targets.inField();
        void keep() { kept = () -> Targets.inLambda(); }
        void refer() { kept = Targets::referenced; }
        int calls() { return Targets.direct(); }
        void extended() { Maker made = () -> new Extended() { }; }
        void subclass() { Maker made = () -> new Built(Targets.inSubclassArgument()) { }; }
        void anonymous() {
            kept = new Supplier() { public int getAsInt() { return Targets.inAnonymousClass(); } };
        }
    }
    """
        .trimIndent()
