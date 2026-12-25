package io.github.amichne.kast.relation.intellij

import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.relation.contract.CallbackExclusionReason
import io.github.amichne.kast.relation.contract.CallbackNamedCallPolicy
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtProperty

/**
 * A property accessor body executes when its property is read or written, so a call inside it has the property as its
 * named caller, as a call in a function body does. The class runs the initializer of its property, so the class is the
 * caller there.
 */
class NativeAccessorCallerTest : NativeConventionFixture() {
    override val fixtureSdkName = "accessor-caller-jdk"

    fun testEveryAccessorBodyNamesItsPropertyAsTheCaller() {
        val fixture = conventionFixture(SOURCE)
        val expected =
            mapOf(
                "viaGetter" to "expressionRead",
                "viaBlockGetter" to "blockRead",
                "viaSetter" to "written",
                "viaTopLevelGetter" to "topLevelRead",
                "viaExtensionGetter" to "extensionRead",
                "viaInitializer" to "Holder",
                "viaFunction" to "plain",
            )
        for ((target, caller) in expected) {
            val batch = fixture.complete(target, RelationMeaning.Callers)
            val fact = batch.facts.singleOrNull() ?: error("$target needs exactly one caller: ${batch.facts}")
            assertEquals(target, caller, fact.source.name.value)
            assertEquals(target, KINDS[caller] ?: CompilerSymbolKind.PROPERTY, fact.source.kind)
            assertEquals(target, SOURCE.lastIndexOf("$target("), fact.occurrence.range.startInclusive)
            assertEquals(target, emptyList<Any>(), batch.callbackObservations)
        }
    }

    /** Like `lazy`, a non-inline delegate factory stores its initializer, so the call stays an excluded callback. */
    fun testADelegateInitializerLambdaRemainsAnExcludedCallback() {
        val fixture = conventionFixture(SOURCE)
        val batch = fixture.complete("viaLazy", RelationMeaning.Callers)
        assertEquals("The property never executes the stored initializer", emptyList<Any>(), batch.facts)
        val callback = batch.callbackObservations.single()
        assertEquals(SOURCE.lastIndexOf("viaLazy("), callback.occurrence.range.startInclusive)
        val policy = callback.policy
        assertTrue("Expected an excluded named call, received $policy", policy is CallbackNamedCallPolicy.Excluded)
        assertEquals(CallbackExclusionReason.NON_INLINE_ARGUMENT, (policy as CallbackNamedCallPolicy.Excluded).reason)
    }

    fun testAPropertyNamesTheCallsOfItsAccessorsAsCallees() {
        val fixture = conventionFixture(SOURCE)
        for ((property, callee) in listOf("expressionRead" to "viaGetter", "written" to "viaSetter")) {
            val batch = fixture.property(property, RelationMeaning.Callees)
            assertEquals(property, listOf(callee), batch.facts.map { it.target.name.value })
        }
    }

    private fun NativeReferenceFixture.property(name: String, meaning: RelationMeaning): RelationBatch {
        val read =
            relation(meaning) {
                val file = psiManager.findFile(callerFile) as KtFile
                PsiTreeUtil.collectElementsOfType(file, KtProperty::class.java).single { it.name == name }
            }
        assertTrue("Expected a complete $meaning read of $name, received $read", read is RelationCompilation.Complete)
        return (read as RelationCompilation.Complete).batch
    }
}

private val KINDS = mapOf("plain" to CompilerSymbolKind.FUNCTION, "Holder" to CompilerSymbolKind.CLASSLIKE)

private val SOURCE =
    """
    package consumer
    fun viaGetter(value: String): String = value
    fun viaBlockGetter(value: String): String = value
    fun viaSetter(value: String): String = value
    fun viaTopLevelGetter(value: String): String = value
    fun viaExtensionGetter(value: String): String = value
    fun viaInitializer(value: String): String = value
    fun viaLazy(value: String): String = value
    fun viaFunction(value: String): String = value
    class Deferred<T>(val initializer: () -> T) {
        operator fun getValue(owner: Any?, property: Any?): T = initializer()
    }
    fun <T> deferred(initializer: () -> T): Deferred<T> = Deferred(initializer)
    class Holder(private val seed: String) {
        val expressionRead: String
            get() = viaGetter(seed)
        val blockRead: String
            get() {
                return viaBlockGetter(seed)
            }
        var written: String = ""
            set(value) {
                field = viaSetter(value)
            }
        val initialized: String = viaInitializer("init")
        val lazyRead: String by deferred { viaLazy("lazy") }
        fun plain(): String = viaFunction("plain")
    }
    val topLevelRead: String
        get() = viaTopLevelGetter("top")
    val String.extensionRead: String
        get() = viaExtensionGetter(this)
    """
        .trimIndent()
