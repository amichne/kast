package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import kotlinx.coroutines.runBlocking

/**
 * A KDoc link such as `[target]` names every overload it can see, so it resolves to no single declaration. It
 * references the subject when the subject is one of those overloads; a link that names only other declarations is not a
 * reference. Neither leaves the read incomplete.
 */
class NativeDocumentationLinkReferenceTest : NativeReferenceFixtureTest() {
    override val fixtureSdkName = "documentation-link-reference-jdk"

    override fun runInDispatchThread() = false

    fun testKdocLinkToAnOverloadSetReferencesEachOverload() {
        val fixture = fixture()
        val compilation = runBlocking { fixture.read(RelationMeaning.References) }
        assertTrue(
            "A KDoc link to an overload set must not leave the reference read incomplete, received $compilation",
            compilation is RelationCompilation.Complete,
        )
        assertEquals(
            listOf(
                    "import proof.target" to "target",
                    "Calls [target]" to "target",
                    "and [proof.target]" to "target",
                    "target(\"x\")" to "target",
                )
                .map { (anchor, name) -> CALLER_SOURCE.indexOf(anchor) + anchor.indexOf(name) },
            (compilation as RelationCompilation.Complete)
                .batch
                .referenceOccurrences
                .map { it.occurrence.range.startInclusive }
                .sorted(),
        )
    }

    private fun fixture(): NativeReferenceFixture {
        lateinit var fixture: NativeReferenceFixture
        ApplicationManager.getApplication().invokeAndWait {
            fixture = prepareReferenceFixture(SELECTED_OVERLOAD)
            WriteCommandAction.runWriteCommandAction(project) {
                fixture.callerFile.parent
                    .createChildData(this, "Overloads.kt")
                    .setBinaryContent(OTHER_OVERLOAD.toByteArray())
                fixture.callerFile.parent
                    .createChildData(this, "Other.kt")
                    .setBinaryContent(OTHER_PACKAGE.toByteArray())
                fixture.callerFile.setBinaryContent(CALLER_SOURCE.toByteArray())
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        return fixture
    }
}

private const val SELECTED_OVERLOAD = "package proof\nfun target(element: String): Int = element.length\n"

private const val OTHER_OVERLOAD = "package proof\nfun target(element: Int): Int = element\n"

private const val OTHER_PACKAGE = "package other\nfun target(): Int = 0\n"

// Both proof links name the String and Int overloads. The other-package link and the Int call name other symbols.
private val CALLER_SOURCE =
    """
    package consumer
    import proof.target
    /** Calls [target] and [proof.target], never [other.target]. */
    fun caller(): Int = target("x") + target(2)
    """
        .trimIndent()
