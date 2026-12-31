package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationCompilerRejection
import io.github.amichne.kast.relation.contract.RelationMeaning

/**
 * Kotlin reads `size()` as a property and calls `charAt` with brackets. A relation of another declaration can name such
 * a Java method. The search does not know each Kotlin form of the method, so a search for the method itself refuses it.
 */
class NativeJavaRenamedMemberTest : NativeConventionFixture() {
    override val fixtureSdkName = "java-renamed-member-jdk"

    private lateinit var fixture: NativeReferenceFixture
    private lateinit var javaFile: VirtualFile

    fun testARenamedMethodIsNamedAsTheCaller() {
        prepare()
        val read = fixture.relation(RelationMeaning.Callers) { method("counted") }
        assertTrue("Expected complete callers, received $read", read is RelationCompilation.Complete)
        val callers = (read as? RelationCompilation.Complete)?.batch?.facts.orEmpty().map { it.source.name.value }
        assertEquals(listOf("charAt", "length", "size"), callers.sorted())
    }

    fun testAKotlinReaderNamesTheRenamedMethods() {
        prepare()
        val callees = fixture.complete("reads", RelationMeaning.Callees).facts.map { it.target.name.value }
        assertEquals(RENAMED.sorted(), callees.sorted())
    }

    fun testNoSearchForARenamedMethodAnswers() {
        prepare()
        val searches = RENAMED.flatMap { name -> SEARCHES.map { meaning -> name to meaning } }
        val refused = searches.associateWith { (name, meaning) -> fixture.relation(meaning) { method(name) } }
        val expected = RelationCompilation.Rejected(RelationCompilerRejection.UNSUPPORTED_SUBJECT)
        assertEquals(searches.associateWith { expected }, refused)
    }

    private fun method(name: String): PsiMethod =
        PsiTreeUtil.collectElementsOfType(psiManager.findFile(javaFile), PsiMethod::class.java).single {
            it.name == name
        }

    private fun prepare() {
        fixture = conventionFixture(KOTLIN)
        ApplicationManager.getApplication().invokeAndWait {
            WriteCommandAction.runWriteCommandAction(project) {
                val directory = fixture.callerFile.parent.createChildDirectory(this, "consumer")
                javaFile = directory.createChildData(this, "Shapes.java")
                javaFile.setBinaryContent(JAVA.toByteArray())
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
            val errors = PsiTreeUtil.collectElementsOfType(psiManager.findFile(javaFile), PsiErrorElement::class.java)
            assertEmpty("The fixture must parse", errors.toList())
        }
    }

    private companion object {
        val RENAMED = listOf("size", "length", "charAt")

        val SEARCHES =
            listOf(
                RelationMeaning.References,
                RelationMeaning.Callers,
                RelationMeaning.Implementations,
                RelationMeaning.Overrides,
                RelationMeaning.Supers,
            )

        val JAVA =
            """
            package consumer;
            public class Shapes {
                static int counted() { return 0; }
                public static abstract class Bag extends java.util.AbstractCollection<String> {
                    @Override public int size() { return counted(); }
                }
                public static abstract class Text implements CharSequence {
                    @Override public int length() { return counted(); }
                    @Override public char charAt(int index) { return (char) counted(); }
                }
            }
            """
                .trimIndent()

        val KOTLIN =
            """
            package consumer
            fun reads(bag: Shapes.Bag, text: Shapes.Text) { bag.size; text.length; text[0] }
            """
                .trimIndent()
    }
}
