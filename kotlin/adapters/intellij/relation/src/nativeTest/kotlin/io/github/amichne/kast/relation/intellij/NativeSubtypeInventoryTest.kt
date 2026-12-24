package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.symbol.contract.ExactDeclarationQualifiedIdentity
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration

/**
 * A change to a type or a member can require a change to every declaration below it. The list therefore holds abstract
 * classes, sub-interfaces and abstract redeclarations, not only the declarations that can run.
 */
class NativeSubtypeInventoryTest : NativeConventionFixture() {
    override val fixtureSdkName = "subtype-inventory-jdk"

    fun testImplementationsOfATypeHoldEverySubtype() {
        val fixture = fixture()
        assertEquals(TYPES, TYPES.keys.associateWith { fixture.owners(it, RelationMeaning.Implementations) })
    }

    fun testInheritorsOfATypeHoldEachDirectSubtype() {
        val fixture = fixture()
        assertEquals(
            DIRECT_TYPES,
            DIRECT_TYPES.keys.associateWith { fixture.owners(it, RelationMeaning.Inheritors) },
        )
    }

    fun testImplementationsOfAMemberHoldEachRedeclaration() {
        val fixture = fixture()
        assertEquals(MEMBERS, MEMBERS.keys.associateWith { fixture.owners(it, RelationMeaning.Implementations) })
    }

    fun testOverridesOfAMemberHoldEachDirectRedeclaration() {
        val fixture = fixture()
        assertEquals(
            DIRECT_MEMBERS,
            DIRECT_MEMBERS.keys.associateWith { fixture.owners(it, RelationMeaning.Overrides) },
        )
    }

    private fun NativeReferenceFixture.owners(subject: String, meaning: RelationMeaning): List<String> {
        val read =
            relation(meaning) {
                val file = psiManager.findFile(callerFile) as KtFile
                PsiTreeUtil.collectElementsOfType(file, KtNamedDeclaration::class.java).single {
                    it.fqName?.asString() == "consumer.$subject"
                }
            }
        assertTrue("Expected a complete $meaning of $subject, received $read", read is RelationCompilation.Complete)
        return (read as RelationCompilation.Complete)
            .batch
            .facts
            .map { (it.source.qualifiedIdentity as ExactDeclarationQualifiedIdentity.Available).value }
            .sorted()
    }

    private fun fixture(): NativeReferenceFixture {
        val fixture = conventionFixture(KOTLIN)
        ApplicationManager.getApplication().invokeAndWait {
            WriteCommandAction.runWriteCommandAction(project) {
                val directory = fixture.callerFile.parent.createChildDirectory(this, "consumer")
                for ((name, text) in JAVA) directory
                    .createChildData(this, "$name.java")
                    .setBinaryContent(text.toByteArray())
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        return fixture
    }
}

private val TYPES: Map<String, List<String>> =
    mapOf(
        "Matcher" to
            listOf(
                "consumer.Child",
                "consumer.Handler",
                "consumer.JavaBase",
                "consumer.JavaLeaf",
                "consumer.JavaMatcher",
                "consumer.Leaf",
                "consumer.Named",
                "consumer.Sealed",
            ),
        "Handler" to listOf("consumer.JavaBase", "consumer.JavaLeaf", "consumer.Leaf"),
        "Child" to listOf("consumer.Named"),
    )

private val DIRECT_TYPES: Map<String, List<String>> =
    mapOf(
        "Matcher" to listOf("consumer.Child", "consumer.Handler", "consumer.JavaMatcher", "consumer.Sealed"),
        "Handler" to listOf("consumer.JavaBase", "consumer.Leaf"),
    )

private val MEMBERS: Map<String, List<String>> =
    mapOf(
        "Matcher.match" to
            listOf(
                "consumer.Child.match",
                "consumer.Handler.match",
                "consumer.JavaLeaf.match",
                "consumer.JavaMatcher.match",
                "consumer.Leaf.match",
                "consumer.Named.match",
            )
    )

private val DIRECT_MEMBERS: Map<String, List<String>> =
    mapOf(
        "Matcher.match" to
            listOf(
                "consumer.Child.match",
                "consumer.Handler.match",
                "consumer.JavaMatcher.match",
            ),
        "Handler.match" to listOf("consumer.JavaLeaf.match", "consumer.Leaf.match"),
    )

private val KOTLIN =
    """
    package consumer
    interface Matcher { fun match(): Int }
    interface Child : Matcher { override fun match(): Int }
    class Named : Child { override fun match(): Int = 1 }
    abstract class Handler : Matcher { abstract override fun match(): Int }
    class Leaf : Handler() { override fun match(): Int = 1 }
    sealed class Sealed : Matcher
    """
        .trimIndent()

private val JAVA: Map<String, String> =
    mapOf(
        "JavaMatcher" to "package consumer; public interface JavaMatcher extends Matcher { int match(); }",
        "JavaBase" to "package consumer; public abstract class JavaBase extends Handler { }",
        "JavaLeaf" to "package consumer; public class JavaLeaf extends JavaBase { public int match() { return 1; } }",
    )
