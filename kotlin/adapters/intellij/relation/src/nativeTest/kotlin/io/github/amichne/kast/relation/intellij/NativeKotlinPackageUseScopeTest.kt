package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.vfs.findPsiFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.UseScopeEnlarger
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning

/**
 * The Kotlin file is in the source root and declares the package `consumer`, so it sees the package-private `Latch`.
 */
class NativeKotlinPackageUseScopeTest : NativeConventionFixture() {
    override val fixtureSdkName = "kotlin-package-use-scope-jdk"

    fun testAKotlinFileOutsideTheDirectoryOfItsPackageUsesPackagePrivateJava() {
        ExtensionTestUtil.addExtensions(
            UseScopeEnlarger.EP_NAME,
            listOf(KotlinPackageUseScope()),
            testRootDisposable,
        )
        val fixture = conventionFixture(KOTLIN)
        ApplicationManager.getApplication().invokeAndWait {
            WriteCommandAction.runWriteCommandAction(project) {
                val directory = fixture.callerFile.parent.createChildDirectory(this, "consumer")
                directory.createChildData(this, "Latch.java").setBinaryContent(JAVA.toByteArray())
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        val expected = mapOf("Latch" to 2, "width" to 1, "open" to 1, "guarded" to 1, "hidden" to 0, "gap" to 2)
        val received = expected.mapValues { (name, _) ->
            val read = fixture.relation(RelationMeaning.References) { fixture.java(name) }
            (read as? RelationCompilation.Complete)?.batch?.referenceOccurrences?.size
        }
        assertEquals(expected, received)
    }

    private fun NativeReferenceFixture.java(name: String): PsiNamedElement {
        val file = callerFile.parent.findFileByRelativePath("consumer/Latch.java")?.findPsiFile(project)
        return PsiTreeUtil.findChildrenOfType(file, PsiMember::class.java).filterIsInstance<PsiNamedElement>().single {
            it.name == name
        }
    }
}

private val KOTLIN =
    """
    package consumer
    fun latched(latch: Latch): Int = latch.width + latch.guarded() + Latch.open()
    fun widened(gap: Gap): Int = gap.gap() + gap.gap
    """
        .trimIndent()

private val JAVA =
    """
    package consumer;
    class Latch {
        int width;
        private int hidden;
        protected int guarded() { return 1; }
        public static int open() { return 2; }
    }
    record Gap(int gap) {}
    """
        .trimIndent()
