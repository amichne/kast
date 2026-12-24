package io.github.amichne.kast.relation.intellij

import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration

/**
 * Reading or writing a Kotlin property can run an accessor body, a delegate or an override. Such an access is a call in
 * both directions, so a walk that enters an accessor body also reaches the code that reads the property.
 */
class NativePropertyCallTest : NativeConventionFixture() {
    override val fixtureSdkName = "property-call-jdk"

    fun testAnAccessThatRunsCodeIsACallerOfTheProperty() {
        val fixture = conventionFixture(SOURCE)
        assertEquals(CALLERS, CALLERS.keys.associateWith { fixture.names(it, RelationMeaning.Callers) })
    }

    fun testTheSameAccessNamesThePropertyAsACallee() {
        val fixture = conventionFixture(SOURCE)
        assertEquals(CALLEES, CALLEES.keys.associateWith { fixture.names(it, RelationMeaning.Callees) })
    }

    /** The lambda is stored, so no proof names the code that reads the property. */
    fun testAReadInAStoredLambdaNamesNoCaller() {
        val read = conventionFixture(SOURCE).read("kept", RelationMeaning.Callers)
        assertTrue("Expected a qualified read, received $read", read is RelationCompilation.Qualified)
        assertEquals(emptyList<Any>(), (read as RelationCompilation.Qualified).batch.facts)
    }

    private fun NativeReferenceFixture.names(subject: String, meaning: RelationMeaning): List<String> {
        val read = read(subject, meaning)
        assertTrue("Expected a complete $meaning of $subject, received $read", read is RelationCompilation.Complete)
        return (read as RelationCompilation.Complete)
            .batch
            .facts
            .map { if (meaning == RelationMeaning.Callers) it.source.name.value else it.target.name.value }
            .sorted()
    }

    private fun NativeReferenceFixture.read(subject: String, meaning: RelationMeaning): RelationCompilation =
        relation(meaning) {
            val file = psiManager.findFile(callerFile) as KtFile
            PsiTreeUtil.collectElementsOfType(file, KtNamedDeclaration::class.java).single {
                it.fqName?.asString() == "consumer.$subject"
            }
        }
}

private val CALLERS: Map<String, List<String>> =
    mapOf(
        "computed" to listOf("incrementsLogged", "readsComputed"),
        "logged" to listOf("incrementsLogged", "writesLogged"),
        "stored" to emptyList(),
        "delegated" to listOf("readsDelegated"),
        "Base.title" to listOf("readsBase"),
        "Derived.title" to listOf("readsDerived"),
        "Final.plain" to emptyList(),
        "Level.weight" to listOf("readsWeight"),
    )

private val CALLEES: Map<String, List<String>> =
    mapOf(
        "readsComputed" to listOf("computed"),
        "readsLogged" to emptyList(),
        "writesLogged" to listOf("logged"),
        "incrementsLogged" to listOf("computed", "logged"),
        "readsStored" to emptyList(),
        "readsDelegated" to listOf("delegated"),
        "readsBase" to listOf("title"),
        "readsDerived" to listOf("title"),
        "readsFinal" to emptyList(),
        "readsWeight" to listOf("weight"),
        "readsLocal" to emptyList(),
    )

private val SOURCE =
    """
    package consumer
    class Slot { operator fun getValue(owner: Any?, property: Any?): Int = 1 }
    val computed: Int get() = 1
    var logged: Int = 0
        set(value) { field = value + 1 }
    val stored: Int = 1
    val kept: Int get() = 1
    val delegated: Int by Slot()
    abstract class Base { abstract val title: String }
    class Derived : Base() { override val title: String get() = "derived" }
    class Final : Base() {
        override val title: String = "final"
        val plain: Int = 1
    }
    enum class Level { LOW { override val weight: Int get() = 2 }; open val weight: Int = 1 }
    fun readsComputed(): Int = computed
    fun readsLogged(): Int = logged
    fun writesLogged() { logged = 2 }
    fun incrementsLogged() { logged += computed }
    fun readsStored(): Int = stored
    fun readsDelegated(): Int = delegated
    fun readsBase(base: Base): String = base.title
    fun readsDerived(derived: Derived): String = derived.title
    fun readsFinal(final: Final): String = final.title + final.plain
    fun readsWeight(level: Level): Int = level.weight
    fun readsLocal(): Int { val local = 1; return local }
    val saved = mutableListOf<() -> Int>()
    fun keeps() { saved.add({ kept }) }
    """
        .trimIndent()
