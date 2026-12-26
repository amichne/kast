package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationOccurrence
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction

/**
 * Java makes calls through an enum constant, a constant body and a record component that the source does not write as a
 * call of the declaration. Each complete answer holds every one of them. A tag at the end of a line names the line.
 */
class NativeJavaEnumAndRecordTest : NativeConventionFixture() {
    override val fixtureSdkName = "java-enum-and-record-jdk"

    private lateinit var fixture: NativeReferenceFixture
    private lateinit var javaFile: VirtualFile

    fun testReferencesOfEnumDeclarations() {
        prepare()
        assertAnswers(
            RelationMeaning.References,
            "type Signal" to setOf("this", "first", "values", "red-named", "switched", "k-number", "k-green"),
            "constant RED" to setOf("red-case", "red-named"),
            "constant GREEN" to setOf("k-green"),
            "written constructor" to setOf("red", "green", "this"),
            "added constructor" to setOf("amber"),
            "enum hold" to setOf("red-named", "k-green"),
            "body hold" to emptySet(),
            "sign hold" to setOf("sign-call"),
        )
    }

    fun testCallersNameTheConstantThatCalls() {
        prepare()
        assertCallers(
            "written constructor" to listOf("GREEN", "RED", "Signal"),
            "added constructor" to listOf("AMBER"),
            "enum hold" to listOf("named", "number"),
            "body hold" to emptyList(),
            "halved" to listOf("hold"),
        )
    }

    fun testDefinitionsHoldTheBodiesOfConstants() {
        prepare()
        assertEquals(setOf("red"), lines("type Signal", RelationMeaning.Implementations))
        assertEquals(setOf("signal", "red"), lines("type Sign", RelationMeaning.Implementations))
        assertEquals(setOf("red-hold"), lines("enum hold", RelationMeaning.Implementations))
        assertEquals(setOf("hold", "red-hold"), lines("sign hold", RelationMeaning.Implementations))
        assertEquals(setOf("sign-hold", "hold"), lines("body hold", RelationMeaning.Supers))
    }

    fun testReferencesOfRecordDeclarations() {
        prepare()
        assertAnswers(
            RelationMeaning.References,
            "component low" to setOf("compact", "width", "accessors", "reference", "pattern", "k-reads", "k-reference"),
            "component high" to setOf("compact", "high-field", "width", "accessors", "pattern", "k-reads"),
            "accessor high" to setOf("width", "accessors", "pattern", "k-reads"),
            "component left" to setOf("unnamed"),
            "component right" to setOf("unnamed"),
            "bounded low" to setOf("bounded-call"),
            "component iterator" to setOf("loop", "k-loop"),
            "compact constructor" to setOf("only", "made", "k-made"),
        )
    }

    fun testCallersOfRecordDeclarations() {
        prepare()
        assertCallers(
            "accessor high" to listOf("accessors", "matched", "reads", "width"),
            "component right" to listOf("ignored"),
            "bounded low" to listOf("bound"),
            "component iterator" to listOf("counted", "kotlinCounted"),
            "compact constructor" to listOf("Span", "kotlinMade", "made"),
            "type Pair" to listOf("paired"),
        )
        assertEquals(setOf("span"), lines("bounded low", RelationMeaning.Implementations))
    }

    fun testCalleesOfAKotlinReaderNameTheComponent() {
        prepare()
        val callees = complete("reads", RelationMeaning.Callees).facts.map { it.target.name.value }
        assertEquals(listOf("high", "low", "low"), callees.sorted())
    }

    private fun assertAnswers(meaning: RelationMeaning, vararg expected: Pair<String, Set<String>>) {
        assertEquals(expected.toMap(), expected.associate { (subject, _) -> subject to lines(subject, meaning) })
    }

    private fun assertCallers(vararg expected: Pair<String, List<String>>) {
        val received = expected.associate { (subject, _) ->
            subject to complete(subject, RelationMeaning.Callers).facts.map { it.source.name.value }.distinct().sorted()
        }
        assertEquals(expected.toMap(), received)
    }

    /** The tag of each line that the answer holds. */
    private fun lines(subject: String, meaning: RelationMeaning): Set<String> {
        val batch = complete(subject, meaning)
        val occurrences =
            if (meaning == RelationMeaning.References) batch.referenceOccurrences.map { it.occurrence }
            else batch.facts.map { it.occurrence }
        return occurrences.map { it.tag() }.toSet()
    }

    private fun RelationOccurrence.tag(): String {
        val source = if (file.stableValue.endsWith(".java")) JAVA else KOTLIN
        val line = source.lines()[source.take(range.startInclusive).count { it == '\n' }]
        return line.substringAfter("// ", missingDelimiterValue = line)
    }

    private fun complete(subject: String, meaning: RelationMeaning): RelationBatch {
        val read = fixture.relation(meaning) { select(subject) }
        assertTrue("Expected a complete $meaning of $subject, received $read", read is RelationCompilation.Complete)
        return (read as RelationCompilation.Complete).batch
    }

    private fun select(subject: String): PsiNamedElement {
        val java = checkNotNull(psiManager.findFile(javaFile))
        val kotlin = psiManager.findFile(fixture.callerFile) as KtFile
        val tag = SUBJECTS[subject]
        if (tag == null)
            return PsiTreeUtil.collectElementsOfType(kotlin, KtNamedFunction::class.java).single { it.name == subject }
        val lineStart = JAVA.lines().takeWhile { !it.endsWith("// ${tag.line}") }.sumOf { it.length + 1 }
        val leaf = java.findElementAt(JAVA.indexOf(tag.name, lineStart))
        val selected = checkNotNull(PsiTreeUtil.getParentOfType(leaf, PsiNamedElement::class.java))
        assertTrue(subject, selected is PsiMember)
        assertEquals(subject, subject.endsWith("constructor"), (selected as? PsiMethod)?.isConstructor == true)
        return selected
    }

    private fun prepare() {
        fixture = conventionFixture(KOTLIN)
        ApplicationManager.getApplication().invokeAndWait {
            WriteCommandAction.runWriteCommandAction(project) {
                val directory = fixture.callerFile.parent.createChildDirectory(this, "consumer")
                javaFile = directory.createChildData(this, "Signals.java")
                javaFile.setBinaryContent(JAVA.toByteArray())
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
            val errors = PsiTreeUtil.collectElementsOfType(psiManager.findFile(javaFile), PsiErrorElement::class.java)
            assertEmpty("The fixture must parse", errors.toList())
        }
    }
}

/** A declaration, by its name on the line that has a tag. */
private data class Tagged(val name: String, val line: String)

private val SUBJECTS =
    mapOf(
        "type Sign" to Tagged("Sign", "sign"),
        "sign hold" to Tagged("hold", "sign-hold"),
        "type Signal" to Tagged("Signal", "signal"),
        "constant RED" to Tagged("RED", "red"),
        "constant GREEN" to Tagged("GREEN", "green"),
        "written constructor" to Tagged("Signal", "written"),
        "added constructor" to Tagged("Signal", "this"),
        "enum hold" to Tagged("hold", "hold"),
        "body hold" to Tagged("hold", "red-hold"),
        "halved" to Tagged("halved", "halved"),
        "bounded low" to Tagged("low", "bounded-low"),
        "component low" to Tagged("low", "span"),
        "component high" to Tagged("high", "span"),
        "accessor high" to Tagged("high", "high-field"),
        "compact constructor" to Tagged("Span", "compact"),
        "component iterator" to Tagged("iterator", "rounds"),
        "component left" to Tagged("left", "pair"),
        "component right" to Tagged("right", "pair"),
        "type Pair" to Tagged("Pair", "pair"),
    )

private val JAVA =
    """
    package consumer;
    public class Signals {
        public interface Sign { // sign
            int hold(int cars); // sign-hold
        }
        public enum Signal implements Sign { // signal
            RED(30) { // red
                public int hold(int cars) { return halved(cars); } // red-hold
            },
            GREEN(60), // green
            AMBER; // amber
            private int duration;
            Signal(int duration) { this.duration = duration; } // written
            Signal() { this(5); } // this
            public int hold(int cars) { return duration * cars; } // hold
            static int halved(int cars) { return cars / 2; } // halved
            static Signal first() { // first
                return Signal.values()[0]; // values
            }
        }
        public interface Bounded {
            int low(); // bounded-low
        }
        public record Span(int low, int high) implements Bounded { // span
            public Span { if (low > high) throw new IllegalArgumentException(); } // compact
            Span(int only) { this(only, only); } // only
            public int high() { return high; } // high-field
            int width() { return high() - this.low; } // width
        }
        public record Rounds(java.util.Iterator<String> iterator) implements Iterable<String> { } // rounds
        public record Pair(int left, int right) { } // pair
        public static class Client {
            int named() { return Signal.RED.hold(1); } // red-named
            int declared(Sign sign) { return sign.hold(3); } // sign-call
            int switched(Signal signal) { // switched
                switch (signal) {
                    case RED: return 1; // red-case
                    default: return 2;
                }
            }
            int accessors(Span span) { return span.low() + span.high(); } // accessors
            int bound(Bounded bounded) { return bounded.low(); } // bounded-call
            java.util.function.Function<Span, Integer> referenced() { return Span::low; } // reference
            int matched(Object value) { return value instanceof Span(int first, var second) ? first + second : 0; } // pattern
            boolean ignored(Object value) { return value instanceof Pair(var _, _); } // unnamed
            Object made() { return new Span(1, 2); } // made
            Object paired() { return new Pair(1, 2); } // paired
            int counted(Rounds rounds) { int count = 0; for (String round : rounds) count++; return count; } // loop
        }
    }
    """
        .trimIndent()

private val KOTLIN =
    """
    package consumer
    import consumer.Signals.*
    fun number(signal: Signal): Int = // k-number
        if (signal == Signal.GREEN) signal.hold(1) else 2 // k-green
    fun reads(span: Span): Int = span.high - span.low() + span.low // k-reads
    val lowReference = Span::low // k-reference
    fun kotlinMade(): Any = Span(1, 2) // k-made
    fun kotlinCounted(rounds: Rounds): Int { var count = 0; for (round in rounds) count++; return count } // k-loop
    """
        .trimIndent()
