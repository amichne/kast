package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration

/** `(val size) = box` reads `Box.size`, but `[size] = box` and the short form of older modules call `component1`. */
class NativeNamedDestructuringTest : NativeConventionFixture() {
    override val fixtureSdkName = "named-destructuring-jdk"

    fun testReferencesListEachEntryThatReadsTheProperty() {
        val fixture = namedFixture("complete")
        assertEquals(
            REFERENCES,
            REFERENCES.mapValues { (name, _) -> fixture.uses(RelationMeaning.References) { kotlinMember(name) } },
        )
    }

    /** A read of a stored final property runs no declared code, so it is a use and no call. */
    fun testCallersListTheEntriesThatRunAGetter() {
        val fixture = namedFixture("complete")
        assertEquals(
            CALLERS,
            CALLERS.mapValues { (name, _) -> fixture.uses(RelationMeaning.Callers) { kotlinMember(name) } },
        )
    }

    fun testCalleesListTheGetterThatAnEntryRuns() {
        val fixture = namedFixture("complete")
        val callees =
            listOf("full", "computed", "extended", "javaRead", "javaField").associateWith { name ->
                fixture.complete(name, RelationMeaning.Callees).facts.map { it.target.name.value }
            }
        assertEquals(
            mapOf(
                "full" to emptyList(),
                "computed" to listOf("area"),
                "extended" to listOf("half"),
                "javaRead" to listOf("getLabel"),
                "javaField" to emptyList(),
            ),
            callees,
        )
    }

    /** Without the short form, `val (first) = row` calls `component1`, and `row` then reads the first property. */
    fun testTheShortFormCallsAComponentInOnlySyntaxMode() {
        val fixture = namedFixture("only-syntax")
        assertEquals(
            listOf("byName", "short", "square", "swapped"),
            fixture.uses(RelationMeaning.References) { kotlinMember("Row.first") },
        )
        assertEquals(
            listOf("swapped"),
            fixture.uses(RelationMeaning.References) { kotlinMember("Row.second") },
        )
    }

    fun testJavaMembersListTheEntriesThatReadThem() {
        val fixture = namedFixture("complete")
        for (meaning in listOf(RelationMeaning.References, RelationMeaning.Callers)) {
            assertEquals(listOf("javaRead", "javaRenamed"), fixture.uses(meaning) { javaMember("getLabel") })
        }
        assertEquals(listOf("javaField"), fixture.uses(RelationMeaning.References) { javaMember("depth") })
    }

    /** An entry whose value has no known type can read the property, so the answer names it as unresolved. */
    fun testAnUnresolvedEntryKeepsTheAnswerIncomplete() {
        val fixture = namedFixture("complete", "\nfun unknown(value: Unknown) { (val size) = value }\n")
        val read = fixture.relation(RelationMeaning.References) { fixture.kotlinMember("Box.size") }
        assertTrue("Expected an incomplete read, received $read", read is RelationCompilation.Qualified)
    }

    private fun NativeReferenceFixture.uses(
        meaning: RelationMeaning,
        subject: NativeReferenceFixture.() -> PsiNamedElement,
    ): List<String> =
        when (val read = relation(meaning) { subject() }) {
            is RelationCompilation.Complete -> read.batch.facts.map { it.source.name.value }.sorted()
            is RelationCompilation.Qualified ->
                listOf("incomplete: ${read.coverage.limitations} ${read.batch.omissions}") +
                    read.batch.facts.map { it.source.name.value }.sorted()
            is RelationCompilation.Rejected -> listOf("rejected: ${read.reason}")
        }

    private fun NativeReferenceFixture.kotlinMember(name: String): PsiNamedElement =
        PsiTreeUtil.collectElementsOfType(psiManager.findFile(callerFile) as KtFile, KtNamedDeclaration::class.java)
            .single { it !is KtDestructuringDeclarationEntry && it.fqName?.asString() == "consumer.$name" }

    private fun javaMember(name: String): PsiNamedElement {
        val file = checkNotNull(getOrCreateProjectBaseDir().findFileByRelativePath("src/consumer/Bean.java"))
        val bean = (psiManager.findFile(file) as PsiJavaFile).classes.single()
        return bean.findMethodsByName(name, false).singleOrNull() ?: checkNotNull(bean.findFieldByName(name, false))
    }

    private fun namedFixture(mode: String, more: String = ""): NativeReferenceFixture {
        module.compileWith { nameBasedDestructuring = mode }
        val fixture = conventionFixture(SOURCE + more)
        ApplicationManager.getApplication().invokeAndWait {
            WriteCommandAction.runWriteCommandAction(project) {
                val directory = fixture.callerFile.parent.createChildDirectory(this, "consumer")
                directory.createChildData(this, "Bean.java").setBinaryContent(JAVA.toByteArray())
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        return fixture
    }
}

private val REFERENCES =
    mapOf(
        "Box.size" to listOf("direct", "full", "ignored", "lambda", "looped", "renamed"),
        "Box.area" to listOf("computed"),
        "half" to listOf("extended"),
        "Shape.edges" to listOf("base"),
        "Square.edges" to listOf("derived"),
        "Row.first" to listOf("byName", "short", "square", "swapped"),
        "Row.second" to listOf("swapped"),
        "Other.size" to listOf("other"),
    )

private val CALLERS =
    mapOf(
        "Box.size" to emptyList(),
        "Box.area" to listOf("computed"),
        "half" to listOf("extended"),
        "Row.second" to emptyList(),
    )

private val JAVA =
    """
    package consumer;
    public class Bean {
        public int depth;
        public String getLabel() { return ""; }
    }
    """
        .trimIndent()

private val SOURCE =
    """
    package consumer
    class Box(val size: Int) { val area: Int get() = 7 }
    val Box.half: Int get() = 1
    fun direct(box: Box) = box.size
    fun full(box: Box): Int { (val size) = box; return size }
    fun renamed(box: Box): Int { (val count = size) = box; return count }
    fun ignored(box: Box) { (val _ = size) = box }
    fun each(block: (Box) -> Int) = block
    fun lambda() = each { (val size) -> size }
    fun looped(boxes: Array<Box>): Int { for ((val size) in boxes) return size; return 0 }
    fun computed(box: Box): Int { (val area) = box; return area }
    fun extended(box: Box): Int { (val half) = box; return half }
    interface Shape { val edges: Int }
    class Square : Shape { override val edges = 4 }
    fun base(shape: Shape): Int { (val edges) = shape; return edges }
    fun derived(square: Square): Int { (val edges) = square; return edges }
    data class Row(val first: Int, val second: Int)
    fun byName(row: Row): Int { (val first) = row; return first }
    fun swapped(row: Row): Int { (val first = second, val second = first) = row; return first + second }
    fun square(row: Row): Int { val [second] = row; return second }
    fun short(row: Row): Int { val (first) = row; return first }
    class Other(val size: Int)
    fun other(other: Other): Int { (val size) = other; return size }
    fun javaRead(bean: Bean): String { (val label) = bean; return label }
    fun javaRenamed(bean: Bean): String { (val text = label) = bean; return text }
    fun javaField(bean: Bean): Int { (val depth) = bean; return depth }
    """
        .trimIndent()
