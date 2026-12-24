package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration

/**
 * A compiler makes some calls that the source does not name: a loop, a resource, a `when` comparison and an added
 * `super()`. A complete answer holds each one.
 */
class NativeImplicitCallTest : NativeConventionFixture() {
    override val fixtureSdkName = "implicit-call-jdk"

    fun testCallersHoldEachCallThatTheSourceDoesNotName() {
        val fixture = fixture()
        assertEquals(CALLERS, CALLERS.keys.associateWith { fixture.names(it, RelationMeaning.Callers) })
    }

    fun testCalleesHoldAWhenComparisonAndAnInstanceInitializer() {
        val fixture = fixture()
        assertEquals(CALLEES, CALLEES.keys.associateWith { fixture.names(it, RelationMeaning.Callees) })
    }

    fun testReferencesHoldEachCallThatTheSourceDoesNotName() {
        val fixture = fixture()
        val counts =
            REFERENCES.keys.associateWith {
                fixture.complete(it, RelationMeaning.References).referenceOccurrences.size
            }
        assertEquals(REFERENCES, counts)
    }

    private fun NativeReferenceFixture.names(subject: String, meaning: RelationMeaning): List<String> {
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
            .map { if (meaning == RelationMeaning.Callers) it.source.name.value else it.target.name.value }
            .sorted()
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

private val CALLERS: Map<String, List<String>> =
    mapOf(
        "Basket.iterator" to listOf("javaLoop"),
        "Resource.close" to listOf("javaExpression", "javaResource"),
        "Cell.equals" to listOf("comparesByOperator", "comparesInWhen", "comparesVariable"),
        "Ground" to listOf("KotlinPrimary", "KotlinUnwritten", "KotlinWritten", "kotlinNew", "kotlinObject"),
        "Base" to listOf("JavaAbsent", "JavaUnwritten", "JavaWritten", "javaAnonymous", "javaNew"),
        "Chained" to listOf("Chained", "Holder", "kotlinChained"),
        "inInitializer" to listOf("Started"),
        "inInit" to listOf("Started"),
        "inDelegate" to listOf("Started"),
        "inLiteral" to listOf("literal"),
        "inNamedObject" to listOf("held"),
        "inTopLevel" to listOf("topLevel"),
        "Typed" to listOf("javaTyped"),
        "Argument" to emptyList(),
        "Tool" to emptyList(),
        "Java.inJavaField" to listOf("Client"),
        "Java.inJavaStaticField" to listOf("shared"),
        "Java.inAnonymousArgument" to listOf("javaArgument"),
    )

private val CALLEES: Map<String, List<String>> =
    mapOf(
        "comparesInWhen" to listOf("equals"),
        "comparesVariable" to listOf("equals"),
        "comparesWithNull" to emptyList(),
        "comparesLiterals" to emptyList(),
        "Started" to listOf("Slot", "inDelegate", "inInit", "inInitializer"),
        "Started.value" to emptyList(),
        "Named.held" to listOf("inNamedObject"),
        "literal" to listOf("inLiteral"),
    )

private val REFERENCES: Map<String, Int> = mapOf("Basket.iterator" to 1, "Resource.close" to 2, "Cell.equals" to 3)

private val KOTLIN =
    """
    package consumer
    class Basket : Iterable<Int> { override fun iterator(): Iterator<Int> = Steps() }
    class Steps : Iterator<Int> { override fun next(): Int = 1; override fun hasNext(): Boolean = false }
    open class Resource : AutoCloseable { override fun close() {} }
    class Cell { override fun equals(other: Any?): Boolean = other is Cell; override fun hashCode(): Int = 1 }
    fun comparesByOperator(first: Cell, second: Cell): Boolean = first == second
    fun comparesInWhen(first: Cell, second: Cell): Int = when (first) { second -> 1; else -> 2 }
    fun comparesVariable(first: Cell, second: Cell): Int = when (val kept = first) { second -> 1; else -> 2 }
    fun comparesWithNull(first: Cell?): Int = when (first) { null -> 1; else -> 2 }
    fun comparesLiterals(value: Any): Int = when (value) { "one" -> 1; 2 -> 2; else -> 3 }
    open class Ground
    open class Base
    class KotlinPrimary : Ground()
    class KotlinWritten : Ground { constructor() : super() }
    class KotlinUnwritten : Ground { constructor() }
    fun kotlinObject(): Any = object : Ground() {}
    fun kotlinNew(): Any = Ground()
    class Chained(val size: Int) { constructor() : this(1) }
    fun kotlinChained(): Any = Chained(1)
    class Started {
        val value: Int = inInitializer()
        init { inInit() }
        val later: Int by Slot(inDelegate())
    }
    class Slot(val kept: Int) { operator fun getValue(owner: Any?, property: Any?): Int = kept }
    fun inInitializer(): Int = 1
    fun inInit(): Int = 1
    fun inDelegate(): Int = 1
    fun literal(): Any = object { val value: Int = inLiteral() }
    fun inLiteral(): Int = 1
    object Named { val held: Int = inNamedObject() }
    class Holder { val held: Any = Chained(2) }
    fun inNamedObject(): Int = 1
    val topLevel: Int = inTopLevel()
    fun inTopLevel(): Int = 1
    object Java {
        @JvmStatic fun inJavaField(): Int = 1
        @JvmStatic fun inJavaStaticField(): Int = 1
        @JvmStatic fun inAnonymousArgument(): Int = 1
    }
    open class Sized(val size: Int)
    class Typed<T>
    class Argument
    class Tool { companion object { @JvmStatic fun use(): Int = 1 } }
    """
        .trimIndent()

private val JAVA =
    """
    package consumer;
    class JavaAbsent extends Base { }
    class JavaWritten extends Base { JavaWritten() { super(); } }
    class JavaUnwritten extends Base { JavaUnwritten() { } }
    class Client {
        private int field = Java.inJavaField();
        private static int shared = Java.inJavaStaticField();
        int javaLoop(Basket basket) { int total = 0; for (int item : basket) total += item; return total; }
        int javaArray(int[] items) { int total = 0; for (int item : items) total += item; return total; }
        void javaResource() { try (Resource resource = new Resource()) { } }
        void javaExpression(Resource resource) { try (resource) { } }
        Object javaNew() { return new Base(); }
        Object javaAnonymous() { return new Base() { }; }
        Object javaTyped() { return new Typed<Argument>(); }
        int javaQualifier() { return Tool.use(); }
        Object javaArgument() { return new Sized(Java.inAnonymousArgument()) { }; }
    }
    """
        .trimIndent()
