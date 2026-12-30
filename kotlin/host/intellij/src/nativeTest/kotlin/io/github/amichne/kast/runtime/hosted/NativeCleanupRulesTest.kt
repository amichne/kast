package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.diagnostic.intellij.inspection.InspectionPurpose
import kotlinx.coroutines.runBlocking

/** One rule of the Kotlin plugin, a declaration that it reports, and the text that its cleanup leaves. */
private data class RuleCase(val rule: String, val before: String, val after: String)

private val CASES =
    listOf(
        RuleCase("RedundantSetter", "class C { var a = 1\n    set\n}", "class C { var a = 1\n}"),
        RuleCase("RedundantGetter", "class C { val a = 1\n    get\n}", "class C { val a = 1\n}"),
        RuleCase("RedundantSemicolon", "val a = 1;", "val a = 1"),
        RuleCase("RemoveEmptyParenthesesFromLambdaCall", "val a = run() { 1 }", "val a = run { 1 }"),
        RuleCase(
            "RemoveExplicitSuperQualifier",
            "open class B { open fun f() = 1 }\nclass C : B() { override fun f() = super<B>.f() + 1 }",
            "open class B { open fun f() = 1 }\nclass C : B() { override fun f() = super.f() + 1 }",
        ),
        RuleCase("ReplaceContains", "val a = listOf(1).contains(1)", "val a = 1 in listOf(1)"),
        RuleCase(
            "MoveVariableDeclarationIntoWhen",
            "fun f(): Int {\n    val a = 1.hashCode()\n    return " +
                "when (a) {\n        1 -> a\n        else -> 0\n    }\n}",
            "fun f(): Int {\n    return when (val a = 1.hashCode()) {\n        1 -> a\n        else -> 0\n    }\n}",
        ),
        RuleCase(
            "RemoveEmptySecondaryConstructorBody",
            "class C(val a: Int) { constructor() : this(1) {} }",
            "class C(val a: Int) { constructor() : this(1) }",
        ),
        RuleCase(
            "RedundantIf",
            "fun f(a: Int): Boolean {\n    if (a > 1) {\n        return true\n    } else {\n" +
                "        return false\n    }\n}",
            "fun f(a: Int): Boolean {\n    return a > 1\n}",
        ),
        RuleCase("RedundantVisibilityModifier", "public val a = 1", "val a = 1"),
        RuleCase("RedundantModalityModifier", "final class C", "class C"),
        RuleCase(
            "UsePropertyAccessSyntax",
            "val a = Thread.currentThread().getName()",
            "val a = Thread.currentThread().name",
        ),
        RuleCase(
            "SortModifiers",
            "abstract class C { abstract protected fun f() }",
            "abstract class C { protected abstract fun f() }",
        ),
        RuleCase("NullableHashCode", "fun f(a: String?) = a?.hashCode() ?: 0", "fun f(a: String?) = a.hashCode()"),
        RuleCase("RedundantConstructorKeyword", "class C constructor(val a: Int)", "class C(val a: Int)"),
        RuleCase("RedundantLambdaArrow", "val a: () -> Int = { -> 1 }", "val a: () -> Int = { 1 }"),
        RuleCase("RemoveToStringInStringTemplate", "fun f(a: Int) = \"\${a.toString()}\"", "fun f(a: Int) = \"\$a\""),
        RuleCase(
            "RedundantCompanionReference",
            "class C { companion object { val a = 1 } }\nval b = C.Companion.a",
            "class C { companion object { val a = 1 } }\nval b = C.a",
        ),
        RuleCase(
            "FilterIsInstanceCallWithClassLiteralArgument",
            "val a = listOf<Any>(1).filterIsInstance(Int::class.java)",
            "val a = listOf<Any>(1).filterIsInstance<Int>()",
        ),
        RuleCase("RemoveEmptyClassBody", "class C {}", "class C"),
        RuleCase(
            "RemoveRedundantQualifierName",
            "class D\nval a = removeredundantqualifiername.D()",
            "class D\nval a = D()",
        ),
        RuleCase("RedundantUnitExpression", "fun f() {\n    println()\n    Unit\n}", "fun f() {\n    println()\n}"),
        RuleCase("KotlinDoubleNegation", "fun f(a: Boolean) = !!a", "fun f(a: Boolean) = a"),
        RuleCase(
            "KotlinRedundantOverride",
            "open class B { open fun f() = 1 }\nclass C : B() {\n    override fun f() = super.f()\n}",
            "open class B { open fun f() = 1 }\nclass C : B() {\n}",
        ),
        RuleCase("RedundantNullableReturnType", "fun f(): String? = \"a\"", "fun f(): String = \"a\""),
        RuleCase("ObjectInheritsException", "object E : Exception()", "class E : Exception()"),
        RuleCase("ReplaceReadLineWithReadln", "fun f() = readLine()!!", "fun f() = readln()"),
        RuleCase(
            "SelfAssignment",
            "fun f() {\n    var a = 1\n    a = a\n    println(a)\n}",
            "fun f() {\n    var a = 1\n    println(a)\n}",
        ),
        RuleCase(
            "NullableBooleanElvis",
            "fun f(a: Boolean?) = if (a ?: false) 1 else 2",
            "fun f(a: Boolean?) = if (a == true) 1 else 2",
        ),
        RuleCase(
            "ReplaceMapKeysCallChainWithKeys",
            "fun f(a: Map<Int, Int>) = a.map { it.key }.toSet()",
            "fun f(a: Map<Int, Int>) = a.keys",
        ),
        RuleCase(
            "KotlinBigDecimalEquals",
            "fun f(a: java.math.BigDecimal, b: java.math.BigDecimal) = a == b",
            "fun f(a: java.math.BigDecimal, b: java.math.BigDecimal) = a.compareTo(b) == 0",
        ),
        RuleCase(
            "SetterBackingFieldAssignment",
            "class C {\n    var a = 1\n        set(value) {\n        }\n}",
            "class C {\n    var a = 1\n        set(value) {\n            field = value\n        }\n}",
        ),
        RuleCase(
            "MainFunctionReturnUnit",
            "fun main(args: Array<String>): Nothing = error(\"\")",
            "fun main(args: Array<String>): Unit = error(\"\")",
        ),
        RuleCase("DoubleBang", "fun f(a: String?) = a!!", "fun f(a: String?) = a ?: error(\"'a' must not be null\")"),
        RuleCase(
            "ReplaceWithStringBuilderAppendRange",
            "fun f(a: CharArray) = StringBuilder().append(a, 0, 1)",
            "fun f(a: CharArray) = StringBuilder().appendRange(a, 0, 1)",
        ),
        RuleCase("RedundantValueArgument", "fun f(a: Int = 1) = a\nval b = f(1)", "fun f(a: Int = 1) = a\nval b = f()"),
        RuleCase(
            "KotlinDeprecation",
            "@Deprecated(\"\", ReplaceWith(\"g()\")) fun f() = 1\nfun g() = 1\nval a = f()",
            "@Deprecated(\"\", ReplaceWith(\"g()\")) fun f() = 1\nfun g() = 1\nval a = g()",
        ),
    )

/** The fix of each rule here gives the platform no text before it changes the file, so Kast has no edit to check. */
private val WITHOUT_A_PREVIEW =
    mapOf(
        "RedundantInnerClassModifier" to "class C { inner class D }",
        "MigrateDiagnosticSuppression" to "@Suppress(\"HEADER_WITHOUT_IMPLEMENTATION\") val a = 1",
    )

class NativeCleanupRulesTest : NativeInspectionFixtureTest() {
    /** The rules differ in how they make their edits, so a change of the platform can break one and not another. */
    fun testEachCleanupRuleGivesItsText() = runBlocking {
        val texts = CASES.associate {
            "${it.rule.lowercase()}/A.kt" to "package ${it.rule.lowercase()}\n\n${it.before}\n"
        }
        val paths = CASES.map { it.rule }.zip(sources(texts)).toMap()
        val wrong = CASES.mapNotNull { case ->
            val inspected = inspect(listOf(paths.getValue(case.rule)), profileOf(case.rule), InspectionPurpose.CLEANUP)
            val text = inspected.edits().singleOrNull()?.cleaned?.decodeToString() ?: "no edit"
            val expected = "package ${case.rule.lowercase()}\n\n${case.after}\n"
            if (text == expected) null
            else
                with(inspected.report()) {
                    "${case.rule}\n<<$text>>\n${cleanups()} ${gaps.files.values.map { it.reason }}"
                }
        }
        assertEquals(wrong.joinToString("\n"), emptyList<String>(), wrong)
    }

    /** The old import can go only together with the call that needs it. */
    fun testADeprecatedCallTakesItsReplacementFromAnotherPackage() = runBlocking {
        val paths =
            sources(
                mapOf(
                    "app/A.kt" to "package app\n\nimport lib.old\n\nval a = old(1)\n",
                    "app/B.kt" to "package app\n\nval b = here() + here()\n",
                    "app/C.kt" to
                        "package app\n\n@Deprecated(\"\", ReplaceWith(\"there()\"))\n" +
                            "fun here() = 1\n\nfun there() = 1\n",
                    "lib/Lib.kt" to
                        "package lib\n\n@Deprecated(\"\", ReplaceWith(\"new(a, 2)\", \"lib.sub.new\"))\n" +
                            "fun old(a: Int) = a\n",
                    "lib/sub/New.kt" to "package lib.sub\n\nfun new(a: Int, b: Int) = a + b\n",
                )
            )
        val profile = profileOf("KotlinDeprecation")
        val _ = cleaned(paths[0], profile)
        assertEquals("package app\n\nimport lib.sub.new\n\nval a = new(1, 2)\n", paths[0].text())
        val _ = cleaned(paths[1], profile)
        assertEquals("package app\n\nval b = there() + there()\n", paths[1].text())
    }

    fun testARuleWithoutAPreviewStaysAFinding() = runBlocking {
        val texts = WITHOUT_A_PREVIEW.map { (rule, text) ->
            "${rule.lowercase()}/A.kt" to "package ${rule.lowercase()}\n\n$text\n"
        }
        val reports =
            WITHOUT_A_PREVIEW.keys.zip(sources(texts.toMap())).map { (rule, path) ->
                val inspected = inspect(listOf(path), profileOf(rule), InspectionPurpose.CLEANUP)
                assertTrue(inspected.edits().isEmpty())
                inspected.report().cleanups()
            }
        assertEquals(WITHOUT_A_PREVIEW.keys.map { listOf("$it:NOT_COMPUTABLE") }, reports)
    }
}
