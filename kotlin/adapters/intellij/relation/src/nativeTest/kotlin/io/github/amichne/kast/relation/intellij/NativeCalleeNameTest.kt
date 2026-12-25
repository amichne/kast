package io.github.amichne.kast.relation.intellij

import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration

/** A call selects one name. Another name inside the callee, such as a receiver label, is a use and not a call. */
class NativeCalleeNameTest : NativeConventionFixture() {
    override val fixtureSdkName = "callee-name-jdk"

    fun testCallersHoldOnlyTheNameThatTheCallSelects() {
        val fixture = conventionFixture(SOURCE)
        assertEquals(CALLERS, CALLERS.keys.associateWith { fixture.names(it, RelationMeaning.Callers) })
    }

    fun testCalleesHoldOnlyTheNameThatTheCallSelects() {
        val fixture = conventionFixture(SOURCE)
        assertEquals(CALLEES, CALLEES.keys.associateWith { fixture.names(it, RelationMeaning.Callees) })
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
}

private val CALLERS: Map<String, List<String>> =
    mapOf(
        "labeled" to listOf("callsLabeled"),
        "receiver" to emptyList(),
        "Handler.invoke" to listOf("callsPicked", "invoke", "invoke"),
        "Argument" to emptyList(),
        "Base" to listOf("Derived"),
        "Tag" to emptyList(),
        "plain" to listOf("callsInParentheses"),
        "picked" to listOf("callsPicked"),
    )

private val CALLEES: Map<String, List<String>> =
    mapOf(
        "callsLabeled" to listOf("labeled"),
        "Wrapper.invoke" to listOf("inner", "invoke"),
        "callsInParentheses" to listOf("plain"),
    )

private val SOURCE =
    """
    package consumer
    interface Handler { operator fun invoke(value: Int): Int }
    fun Handler.labeled(): Handler = Wrapper(this)
    class Wrapper(val inner: Handler) : Handler { override fun invoke(value: Int): Int = inner(value) }
    fun Handler.receiver(): Handler = object : Handler {
        override fun invoke(value: Int): Int = this@receiver(value)
    }
    fun callsLabeled(handler: Handler): Handler = handler.labeled()
    class Argument
    interface Tag
    open class Base<T>
    class Derived : Base<Argument>()
    fun plain(value: Int): Int = value
    fun callsInParentheses(): Int = (plain(1))
    fun picked(handler: Handler): Handler = handler
    fun callsPicked(handler: Handler): Int = (picked(handler))(1)
    """
        .trimIndent()
