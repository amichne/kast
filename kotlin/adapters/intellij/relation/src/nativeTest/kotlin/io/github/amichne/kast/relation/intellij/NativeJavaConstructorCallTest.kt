package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.vfs.findPsiFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiMethod
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning

/** A Kotlin superclass call and an import alias name the class, and each calls a constructor of it. */
class NativeJavaConstructorCallTest : NativeConventionFixture() {
    override val fixtureSdkName = "java-constructor-call-jdk"

    fun testEachKotlinCallIsAUseOfTheJavaConstructorThatItSelects() {
        val fixture = conventionFixture(KOTLIN)
        ApplicationManager.getApplication().invokeAndWait {
            WriteCommandAction.runWriteCommandAction(project) {
                val directory = fixture.callerFile.parent.createChildDirectory(this, "consumer")
                directory.createChildData(this, "Keel.java").setBinaryContent(JAVA.toByteArray())
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        val members =
            mapOf(
                "String depth" to listOf("Keel(\"8\")"),
                "int span" to listOf("Fin(9)"),
                "int count" to listOf("Bone(10)", "Bone(11)"),
            )
        val all =
            listOf(
                "Keel(1)",
                "super(2)",
                "AliasedKeel(3)",
                "Keel(4)",
                "Keel(5)",
                "super(6)",
                "Keel(7)",
            )
        for ((parameter, calls) in members + ("int depth" to all)) assertEquals(
            parameter,
            calls,
            fixture.calls(parameter, RelationMeaning.References),
        )
        // A local class is no proven caller, so only the other constructors have complete callers.
        for ((parameter, calls) in members) assertEquals(
            parameter,
            calls,
            fixture.calls(parameter, RelationMeaning.Callers),
        )
    }

    private fun NativeReferenceFixture.calls(parameter: String, meaning: RelationMeaning): List<String> {
        val read = relation(meaning) { constructor(parameter) }
        assertTrue("Expected complete $meaning of $parameter, received $read", read is RelationCompilation.Complete)
        val batch = (read as RelationCompilation.Complete).batch
        val occurrences =
            if (meaning == RelationMeaning.References) batch.referenceOccurrences.map { it.occurrence }
            else batch.facts.map { it.occurrence }
        return occurrences
            .map { it.range.startInclusive }
            .sorted()
            .map { start -> KOTLIN.substring(start, KOTLIN.indexOf(')', start) + 1) }
    }

    private fun NativeReferenceFixture.constructor(parameter: String): PsiMethod {
        val file = callerFile.parent.findFileByRelativePath("consumer/Keel.java")?.findPsiFile(project)
        return PsiTreeUtil.findChildrenOfType(file, PsiMethod::class.java).single {
            it.parameterList.text == "($parameter)"
        }
    }
}

private val KOTLIN =
    """
    package consumer
    import consumer.Keel.Rib as Bone
    class Named : Keel(1)
    class Secondary : Keel { constructor() : super(2) }
    typealias AliasedKeel = Keel
    class Aliased : AliasedKeel(3)
    fun anonymous(): Any = object : Keel(4) {}
    fun local(): Any {
        class Local : Keel(5)
        class LocalSecondary : Keel { constructor() : super(6) }
        return listOf(Local(), LocalSecondary(), Keel(7))
    }
    class Text : Keel("8")
    class Nested : Keel.Fin(9)
    class Imported : Bone(10)
    fun imported(): Any = Bone(11)
    """
        .trimIndent()

private val JAVA =
    """
    package consumer;
    public class Keel {
        public Keel(int depth) { }
        protected Keel(String depth) { }
        static class Fin { protected Fin(int span) { } }
        static class Rib { Rib(int count) { } }
    }
    """
        .trimIndent()
