package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.module.JavaModuleType
import io.github.amichne.kast.protocol.contract.CallArgumentDocument
import io.github.amichne.kast.protocol.contract.CallArgumentValueDocument
import io.github.amichne.kast.protocol.contract.CallReplacementPlanResult
import io.github.amichne.kast.protocol.contract.CallReplacementRecipeDocument
import kotlinx.coroutines.runBlocking

/**
 * The compiler can learn a type from one function and not from the other. Then a new call that is correct by itself
 * changes the code around it, and most of these cases compile without an error.
 */
class NativeCallReplacementSurroundingsTest : NativeCallReplacementFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testAContractThatOnlyTheOldFunctionHasKeepsTheCallsThatNeedIt() = runBlocking {
        val sources = CONTRACT_USES + legacyCheck(body = PROVES_LIST) + check(body = RETURNS_ONLY)
        assertEquals(CONTRACT_PLAN, fixture(sources).plan(checkRecipe).lines())
    }

    fun testAContractThatOnlyTheNewFunctionHasKeepsTheCallsThatItChanges() = runBlocking {
        val sources = CONTRACT_USES + legacyCheck(body = RETURNS_ONLY) + check(body = PROVES_LIST)
        assertEquals(CONTRACT_PLAN, fixture(sources).plan(checkRecipe).lines())
    }

    fun testALambdaThatIsNoLongerInlineKeepsItsCall() = runBlocking {
        val recipe =
            recipe(
                old = "old.legacyRun:(kotlin.String?,kotlin.Function0<kotlin.String>)",
                new = "now.run:(kotlin.Function0<kotlin.String>)",
                parameter = "work",
            )
        assertEquals(listOf("6 BINDING_MOVED", "11 CHANGED"), fixture(INLINE_USES).plan(recipe).lines())
    }
}

private fun CallReplacementPlanResult.lines(): List<String> =
    (changes.values.map { it.site.line to "CHANGED" } + unchanged.values.map { it.site.line to "${it.detail}" })
        .sortedBy { it.first }
        .map { (line, result) -> "$line $result" }

private const val RETURNS_ONLY = "return value is List<*>"

private const val PROVES_LIST = "contract { returns(true) implies (value is List<*>) }\n    $RETURNS_ONLY"

private fun legacyCheck(body: String) = checkFunction("old/Old.kt", "legacyCheck(value: Any?, tag: String?)", body)

private fun check(body: String) = checkFunction("now/Now.kt", "check(value: Any?)", body)

private fun checkFunction(file: String, declaration: String, body: String) =
    file to
        """
        |@file:OptIn(kotlin.contracts.ExperimentalContracts::class)
        |package ${file.substringBefore('/')}
        |import kotlin.contracts.contract
        |fun $declaration: Boolean {
        |    $body
        |}
        """
            .trimMargin()

/** Each use has its own line. The number in [CONTRACT_PLAN] is that line. */
private val CONTRACT_USES =
    mapOf(
        "app/Use.kt" to
            """
            package app
            import kotlin.reflect.KProperty
            import old.legacyCheck
            operator fun Any?.iterator(): Iterator<String> = listOf("any").iterator()
            operator fun Any?.component1(): String = "any"
            operator fun Any?.getValue(thisRef: Any?, property: KProperty<*>): String = "any"
            operator fun List<*>.getValue(thisRef: Any?, property: KProperty<*>): String = "list"
            fun Any?.describe(): String = "any"
            fun List<*>.describe(): String = "list"
            inline fun <reified T> kind(value: T): String = "${'$'}value is ${'$'}{T::class}"
            fun loop(value: Any?): String { if (legacyCheck(value, null)) for (item in value) return "${'$'}item"; return "" }
            fun parts(value: Any?): String { if (legacyCheck(value, null)) { val (one) = value; return "${'$'}one" }; return "" }
            fun delegate(value: Any?): String { if (legacyCheck(value, null)) { val text: String by value; return text }; return "" }
            fun named(value: Any?): String = if (legacyCheck(value, null)) value.describe() else ""
            fun implicit(value: Any?): String = with(value) { if (legacyCheck(this, null)) describe() else "" }
            fun List<*>.nearest(value: Any?): Int = with(value) { if (legacyCheck(this, null)) size else 0 }
            fun reified(value: Any?): String = if (legacyCheck(value, null)) kind(value) else ""
            fun signature(value: Any?) = if (legacyCheck(value, null)) value else emptyList<String>()
            fun afterSignature(value: Any?): Boolean = signature(value) == null || legacyCheck(value, null)
            fun plain(value: Any?): Boolean = legacyCheck(value, null)
            """
                .trimIndent()
    )

private val CONTRACT_PLAN =
    listOf(
        "11 BINDING_MOVED",
        "12 NEARBY_TYPE_DIFFERS",
        "13 BINDING_MOVED",
        "14 BINDING_MOVED",
        "15 BINDING_MOVED",
        "16 BINDING_MOVED",
        "17 NEARBY_TYPE_DIFFERS",
        "18 NEARBY_TYPE_DIFFERS",
        "19 CHANGED",
        "20 CHANGED",
    )

private val INLINE_USES =
    mapOf(
        "old/Old.kt" to "package old\ninline fun legacyRun(tag: String?, work: () -> String): String = work()\n",
        "now/Now.kt" to "package now\nfun run(work: () -> String): String = work()\n",
        "app/Use.kt" to
            """
            package app
            import old.legacyRun
            operator fun Any?.iterator(): Iterator<String> = listOf("any").iterator()
            fun captured(): String {
                var value: Any? = listOf("one")
                val text = if (value is List<*>) legacyRun(null) { var all = ""; for (item in value) all += item; all } else ""
                value = null
                return text + value
            }
            val kept: List<String> = listOf("one")
            fun stable(): String = legacyRun(null) { var all = ""; for (item in kept) all += item; all }
            """
                .trimIndent(),
    )

private val checkRecipe =
    recipe(old = "old.legacyCheck:(kotlin.Any?,kotlin.String?)", new = "now.check:(kotlin.Any?)", parameter = "value")

private fun recipe(old: String, new: String, parameter: String) =
    CallReplacementRecipeDocument(
        old = declarationKey("v1:function:$old"),
        new = declarationKey("v1:function:$new"),
        conditions = nullLiteral("tag"),
        arguments =
            packetQueryList(
                listOf(
                    CallArgumentDocument(
                        packetQueryText(parameter),
                        CallArgumentValueDocument.Argument(packetQueryText(parameter)),
                    )
                )
            ),
    )
