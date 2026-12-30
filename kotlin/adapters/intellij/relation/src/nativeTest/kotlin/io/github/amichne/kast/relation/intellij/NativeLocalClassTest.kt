package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.symbol.contract.CompilerDeclarationAddress
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration

/**
 * A class declared in a function, and each of its members, has no qualified name. The same holds for the members in the
 * body of an enum entry. Each expected use is an offset in the fixture text, so an answer that misses a use or adds one
 * fails.
 */
class NativeLocalClassTest : NativeReferenceFixtureTest() {
    override val fixtureSdkName = "local-class-jdk"

    override fun runInDispatchThread() = false

    fun testMemberFunction() = assertUses(SHAPES, "fun inside()", "inside() // own call", "inside() // outer call")

    fun testMemberProperty() = assertUses(SHAPES, "val held", "held // own read", "held // outer read")

    fun testPrimaryConstructorProperty() = assertUses(SHAPES, "val size: Int", "size // own read", "size // outer read")

    fun testLocalClass() = assertUses(SHAPES, "open class Shape", "Shape(1)", "Shape(2)", "Shape = first")

    fun testPrimaryConstructor() = assertUses(SHAPES, "(val size: Int)", "Shape(1)", "Shape(2)")

    fun testSecondaryConstructor() = assertUses(SECONDARY, "constructor(text: String)", "Pair(\"a\")")

    fun testMemberWithoutUses() = assertUses(SHAPES, "fun unused()")

    fun testOverrideInALocalClassIsApartFromItsBase() {
        assertUses(OVERRIDE, "override fun remove()", "remove() // local")
    }

    fun testBaseOfAnOverrideInALocalClass() = assertUses(OVERRIDE, "fun remove(): Int\n", "remove() // base")

    fun testClassesOfTheSameNameInDifferentFunctions() {
        assertUses(SAME_NAME, "fun act() = 1", "act() // first")
    }

    fun testSecondClassOfTheSameName() = assertUses(SAME_NAME, "fun act() = 2", "act() // second")

    fun testInnerClassOfALocalClass() = assertUses(INNER, "fun deep()", "deep() // use")

    /** The declaring function ends before these uses, and native search stops at the end of that function. */
    fun testMemberOfALocalClassThatItsFunctionReturns() =
        assertUses(ESCAPED_CLASS, "fun escaped()", "escaped() // outside")

    fun testPropertyOfALocalClassThatItsFunctionReturns() =
        assertUses(ESCAPED_CLASS, "val size: Int", "size // outside")

    fun testMemberOfAnObjectThatItsFunctionReturns() =
        assertUses(ESCAPED_OBJECT, "fun escaped()", "escaped() // outside")

    fun testPropertyOfAnObjectThatItsFunctionReturns() = assertUses(ESCAPED_OBJECT, "val held", "held // outside")

    fun testMemberOfAnObjectThatALambdaReturns() =
        assertUses(ESCAPED_FROM_LAMBDA, "fun escaped()", "escaped() // outside")

    fun testPropertyOfAnObjectThatALambdaReturns() = assertUses(ESCAPED_FROM_LAMBDA, "val held", "held // outside")

    /** The compiler selects one overload, but the argument without a type does not prove that it is the right one. */
    fun testAnArgumentWithoutATypeKeepsTheFirstOverloadOpen() = assertOpen("fun pick(value: Int)")

    fun testAnArgumentWithoutATypeKeepsTheSecondOverloadOpen() = assertOpen("fun pick(value: String)")

    private fun assertOpen(declaration: String) {
        val compilation = read(OVERLOADS, declaration, RelationMeaning.References)
        assertTrue("Expected an incomplete answer: $compilation", compilation is RelationCompilation.Qualified)
    }

    /** Kotlin uses these members through a syntax that does not name them. */
    fun testOperatorOfALocalClass() = assertUses(CONVENTIONS, "operator fun plus(", "+ second // operator")

    fun testComponentPropertyOfALocalClass() =
        assertUses(CONVENTIONS, "val left: Int", "left, right) = second // parts", "left = 1")

    fun testInvocationOfALocalClassInstance() =
        assertUses(CONVENTIONS, "operator fun invoke()", "first() // invocation")

    fun testAMemberOfALocalClassIsACaller() = assertCallers(CALLERS, "fun called()", "act", "outer")

    fun testALocalClassIsACallerOfItsSuperclassConstructor() = assertCallers(CALLERS, "open class Base", "Sub")

    fun testMemberOfAnEnumEntry() = assertUses(ENUM_ENTRY, "fun held()", "held() // own call")

    fun testAMemberOfAnEnumEntryIsACaller() = assertCallers(ENUM_ENTRY, "fun called()", "act")

    private fun assertUses(source: String, declaration: String, vararg uses: String) {
        val batch = complete(source, declaration, RelationMeaning.References)
        assertEquals(
            uses.map { source.offsetOf(it) }.sorted(),
            batch.referenceOccurrences.map { it.occurrence.range.startInclusive }.sorted(),
        )
    }

    private fun assertCallers(source: String, declaration: String, vararg callers: String) {
        val batch = complete(source, declaration, RelationMeaning.Callers)
        assertEquals(callers.sorted(), batch.facts.map { it.source.name.value }.sorted())
        val local = batch.facts.single { it.source.name.value == callers.first() }
        assertTrue(local.source.signature.declarationAddress is CompilerDeclarationAddress.Local)
    }

    private fun complete(source: String, declaration: String, meaning: RelationMeaning): RelationBatch {
        val compilation = read(source, declaration, meaning)
        assertTrue("Expected a complete answer: $compilation", compilation is RelationCompilation.Complete)
        return (compilation as RelationCompilation.Complete).batch
    }

    private fun read(source: String, declaration: String, meaning: RelationMeaning): RelationCompilation {
        lateinit var fixture: NativeReferenceFixture
        ApplicationManager.getApplication().invokeAndWait {
            fixture =
                prepareReferenceFixture(source, "package consumer\n") { file ->
                    declarationAt(file, source.offsetOf(declaration))
                }
        }
        return runBlocking { fixture.read(meaning) }
    }

    private fun declarationAt(file: KtFile, offset: Int): KtNamedDeclaration =
        PsiTreeUtil.findChildrenOfType(file, KtNamedDeclaration::class.java).first {
            it.textRange.startOffset == offset
        }

    private fun String.offsetOf(text: String): Int {
        val offset = indexOf(text)
        check(offset >= 0 && indexOf(text, offset + 1) < 0) { "The fixture must hold one: $text" }
        return offset
    }
}

private const val SHAPES =
    """package proof
fun outer(): Int {
    open class Shape(val size: Int) {
        val held = 1
        fun inside() = 1
        fun unused() = 1
        fun own() {
            inside() // own call
            held // own read
            size // own read
        }
    }
    val first = Shape(1)
    val same: Shape = first
    same.inside() // outer call
    same.held // outer read
    same.size // outer read
    return Shape(2).hashCode()
}
"""

private const val SECONDARY =
    """package proof
fun outer() {
    class Pair(val size: Int) {
        constructor(text: String) : this(text.hashCode())
    }
    Pair("a")
    Pair(1)
}
"""

private const val OVERRIDE =
    """package proof
interface Store {
    fun remove(): Int
}
fun outer(store: Store) {
    class Own : Store {
        override fun remove() = 1
    }
    Own().remove() // local
    store.remove() // base
}
"""

private const val SAME_NAME =
    """package proof
fun one() {
    class Same {
        fun act() = 1
    }
    Same().act() // first
}
fun two() {
    class Same {
        fun act() = 2
    }
    Same().act() // second
}
"""

private const val INNER =
    """package proof
fun outer() {
    class Host {
        inner class Part {
            fun deep() = 1
        }
    }
    Host().Part().deep() // use
}
"""

private const val ESCAPED_CLASS =
    """package proof
private fun make() = run {
    class Shape(val size: Int) {
        fun escaped() = 1
    }
    Shape(3)
}
fun useEscaped() = make().escaped() // outside
fun useSize() = make().size // outside
inline fun <R> run(block: () -> R): R = block()
"""

private const val ESCAPED_OBJECT =
    """package proof
private fun make() = object {
    val held = 1
    fun escaped() = 1
}
fun useEscaped() = make().escaped() // outside
fun useHeld() = make().held // outside
"""

private const val ESCAPED_FROM_LAMBDA =
    """package proof
private fun make() = run {
    object {
        val held = 1
        fun escaped() = 1
    }
}
fun useEscaped() = make().escaped() // outside
fun useHeld() = make().held // outside
inline fun <R> run(block: () -> R): R = block()
"""

private const val OVERLOADS =
    """package proof
fun outer() {
    class Chooser {
        fun pick(value: Int) = value
        fun pick(value: String) = value
    }
    Chooser().pick(missing())
}
"""

private const val CONVENTIONS =
    """package proof
fun outer() {
    data class Pair(val left: Int, val right: Int) {
        operator fun plus(other: Pair) = other
        operator fun invoke() = 1
    }
    val first = Pair(left = 1, right = 2)
    val second = Pair(3, 4)
    first + second // operator
    first() // invocation
    val (left, right) = second // parts
}
"""

private const val CALLERS =
    """package proof
fun called() = 1
open class Base
fun outer() {
    class Sub : Base() {
        fun act() = called()
    }
    Sub().act()
    called()
}
"""

private const val ENUM_ENTRY =
    """package proof
fun called() = 1
enum class Mode {
    First {
        override fun act() = called() + held() // own call
        fun held() = 1
    };
    abstract fun act(): Int
}
"""
