package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationReferenceContext
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction

/**
 * A single-member Java `import static` names every overload with that name, so Java resolution finds no single target.
 * The import references each overload, and each call still references only the overload that it resolves to.
 */
class NativeJavaStaticImportTest : NativeConventionFixture() {
    override val fixtureSdkName = "java-static-import-jdk"

    fun testAStaticImportReferencesEveryOverloadThatItNames() {
        val fixture = importFixture()
        val actual =
            OVERLOADS.associateWith { parameter ->
                occurrences(fixture.relation(RelationMeaning.References) { bind(fixture, parameter) })
            }
        assertEquals(
            mapOf(
                "String" to
                    Occurrences.Complete(
                        listOf(
                            RelationReferenceContext.IMPORT to JAVA.indexOf("bind;"),
                            RelationReferenceContext.CODE to JAVA.indexOf("bind(\"/a\")"),
                        )
                    ),
                "Int" to Occurrences.Complete(listOf(RelationReferenceContext.IMPORT to JAVA.indexOf("bind;"))),
            ),
            actual,
        )
    }

    /** A caller read admits only call callees, so the import adds no caller to either overload. */
    fun testAStaticImportAddsNoCaller() {
        val fixture = importFixture()
        val actual =
            OVERLOADS.associateWith { parameter ->
                callers(fixture.relation(RelationMeaning.Callers) { bind(fixture, parameter) })
            }
        assertEquals(mapOf("String" to listOf("route"), "Int" to emptyList()), actual)
    }

    private sealed interface Occurrences {
        data class Complete(val sites: List<Pair<RelationReferenceContext, Int>>) : Occurrences

        data class Incomplete(val read: RelationCompilation) : Occurrences
    }

    private fun occurrences(read: RelationCompilation): Occurrences =
        when (read) {
            is RelationCompilation.Complete -> {
                assertEmpty(read.batch.omissions)
                Occurrences.Complete(
                    read.batch.referenceOccurrences
                        .map { it.context to it.occurrence.range.startInclusive }
                        .sortedBy { it.second }
                )
            }
            else -> Occurrences.Incomplete(read)
        }

    private fun callers(read: RelationCompilation): List<String> {
        assertTrue("Expected a complete caller read, received $read", read is RelationCompilation.Complete)
        return (read as RelationCompilation.Complete).batch.facts.map { it.source.name.value }.sorted()
    }

    private fun bind(fixture: NativeReferenceFixture, parameter: String): KtNamedFunction =
        PsiTreeUtil.collectElementsOfType(
                psiManager.findFile(fixture.callerFile) as KtFile,
                KtNamedFunction::class.java,
            )
            .single { it.name == "bind" && it.valueParameters.single().typeReference?.text == parameter }

    private fun importFixture(): NativeReferenceFixture {
        val fixture = conventionFixture(KOTLIN)
        ApplicationManager.getApplication().invokeAndWait {
            WriteCommandAction.runWriteCommandAction(project) {
                val directory = fixture.callerFile.parent.createChildDirectory(this, "consumer")
                directory.createChildData(this, "Use.java").setBinaryContent(JAVA.toByteArray())
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        return fixture
    }
}

private val OVERLOADS = listOf("String", "Int")

private val KOTLIN =
    """
    package consumer
    fun bind(path: String) = path
    fun bind(code: Int) = code
    """
        .trimIndent()

private val JAVA =
    """
    package consumer;
    import static consumer.CallerKt.bind;
    public class Use {
        public String route() { return bind("/a"); }
    }
    """
        .trimIndent()
