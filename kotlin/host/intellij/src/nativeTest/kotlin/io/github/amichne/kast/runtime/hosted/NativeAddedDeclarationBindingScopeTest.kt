package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.change.contract.AddDeclarationKind
import io.github.amichne.kast.change.verify.BindingComparisonFailure
import io.github.amichne.kast.kernel.Refinement

/**
 * Edits whose effect on existing references the reads of the added declaration cannot list completely, and one that
 * they must not report as a capture.
 */
internal class NativeAddedDeclarationBindingScopeTest : NativeBindingComparisonFixtureTest() {
    /**
     * A constructor call through an added type alias has the class of the alias as its target, not the alias. The
     * reference read of the alias does not list it, so an alias of a class gets no proof.
     */
    fun testAnAddedAliasOfAClassIsNotComparable() =
        assertEquals(
            Refinement.Rejected(BindingComparisonFailure.EDIT_NOT_COMPARABLE),
            compare(
                Edited(
                    "Added.kt",
                    "package app\nfun anchor(): Int = 0\ntypealias Widget = other.Gadget\n",
                    added("app", "Widget", AddDeclarationKind.TYPE_ALIAS),
                ),
                "Library.kt" to "package library\nclass Widget\n",
                "Other.kt" to "package other\nclass Gadget\n",
                "User.kt" to "package app\nimport library.*\nfun build(): Any = Widget()\n",
            ),
        )

    /** Kotlin permits a constructor call through an alias of a nullable class type, so such an alias gets no proof. */
    fun testAnAddedAliasOfANullableClassIsNotComparable() =
        assertEquals(
            Refinement.Rejected(BindingComparisonFailure.EDIT_NOT_COMPARABLE),
            compare(
                Edited(
                    "Added.kt",
                    "package app\nfun anchor(): Int = 0\ntypealias Widget = other.Gadget?\n",
                    added("app", "Widget", AddDeclarationKind.TYPE_ALIAS),
                ),
                "Library.kt" to "package library\nclass Widget\n",
                "Other.kt" to "package other\nclass Gadget\n",
                "User.kt" to "package app\nimport library.*\nfun build(): Any = Widget()\n",
            ),
        )

    /**
     * An added companion object is a new implicit receiver in the class. A call there can move to an extension that
     * applies to the companion. That extension is not the added declaration, so no read of it lists the call.
     */
    fun testAnAddedCompanionObjectIsNotComparable() =
        assertEquals(
            Refinement.Rejected(BindingComparisonFailure.EDIT_NOT_COMPARABLE),
            compare(
                Edited(
                    "Holder.kt",
                    "package app\nclass Holder(val s: String = label()) {\n    companion object Factory\n}\n",
                    added("app", "Factory", AddDeclarationKind.OBJECT),
                ),
                "Labels.kt" to "package app\nfun label(): String = \"top\"\nfun Any.label(): String = \"ext\"\n",
            ),
        )

    /** The class body sees each declared and inherited member of an added companion object without a qualifier. */
    fun testAnAddedCompanionObjectWithMembersOrASupertypeIsNotComparable() {
        val bodies =
            listOf(
                "companion object Factory {\n        fun helper(): Int = 99\n    }",
                "companion object Factory : Helpers()",
            )
        val edits = bodies.mapIndexed { index, companion ->
            Edited(
                "companion$index/Holder.kt",
                "package companion$index\nimport proof.helper\n" +
                    "open class Helpers {\n    fun helper(): Int = 98\n}\n" +
                    "class Holder {\n    fun use(): Int = helper()\n    $companion\n}\n",
                added("companion$index", "Factory", AddDeclarationKind.OBJECT),
            )
        }
        val fixture =
            prepare(
                edits.map { it.name to it.text } + ("Helpers.kt" to "package proof\nfun helper(): Int = 1\n"),
                "stdlib-run-catching.json",
            )
        assertEquals(
            edits.map { Refinement.Rejected(BindingComparisonFailure.EDIT_NOT_COMPARABLE) },
            edits.map { compare(fixture, it) },
        )
    }

    /** A call by one of these conventions has no name at the call site. None may count as preserved. */
    fun testAnAddedOperatorMemberNeverPreservesAFurtherConventionCall() {
        val conventions =
            listOf(
                "operator fun iterator(): Iterator<Int> = listOf(2).iterator()" to
                    "operator fun Box.iterator(): Iterator<Int> = listOf(1).iterator()\n" +
                        "fun use(a: Box): Int { var sum = 0; for (item in a) sum += item; return sum }\n",
                "operator fun compareTo(other: Box): Int = 1" to
                    "operator fun Box.compareTo(other: Box): Int = -1\nfun use(a: Box, b: Box): Boolean = a < b\n",
                "operator fun unaryMinus(): Box = this" to
                    "operator fun Box.unaryMinus(): Box = Box()\nfun use(a: Box): Box = -a\n",
                "operator fun getValue(owner: Any?, property: kotlin.reflect.KProperty<*>): Int = 2" to
                    "operator fun Box.getValue(owner: Any?, property: kotlin.reflect.KProperty<*>): Int = 1\n" +
                        "val shared: Int by Box()\n",
                "operator fun set(index: Int, value: Int) {}" to
                    "operator fun Box.set(index: Int, value: Int) {}\nfun use(a: Box) { a[0] = 1 }\n",
                "operator fun plusAssign(other: Int) {}" to
                    "operator fun Box.plusAssign(other: Int) {}\nfun use(a: Box) { a += 1 }\n",
            )
        val edits = conventions.mapIndexed { index, (member, _) ->
            Edited(
                "further$index/Box.kt",
                "package further$index\nclass Box {\n    $member\n}\n",
                added("further$index", member.substringAfter("fun ").substringBefore("(")),
            )
        }
        val uses = conventions.mapIndexed { index, (_, existing) ->
            "further$index/Uses.kt" to "package further$index\n$existing"
        }
        val fixture = prepare(edits.map { it.name to it.text } + uses, "stdlib-run-catching.json")
        val preserved = edits.filter { compare(fixture, it) is Refinement.Refined }.map { it.added.declarationName }
        assertEquals(emptyList<String>(), preserved)
    }

    /** An import by name names each overload. The import of an added overload changes no call. */
    fun testAnImportThatNamesAnAddedOverloadIsNoCapture() {
        val proof =
            compare(
                    Edited(
                        "Added.kt",
                        "package app\nfun anchor(): Int = 0\nfun pick(a: String, b: Int): Int = 2\n",
                        added("app", "pick"),
                    ),
                    "A.kt" to "package app\nfun pick(value: Any): Int = 1\n",
                    "C.kt" to "package c\nimport app.pick\nfun run(): Int = pick(1)\n",
                )
                .traceRefined()
        assertEquals(0, proof.referencesInsideAddedText)
    }

    /** A call of an added property with an `invoke` operator has the property as one of its references. */
    fun testAnAddedPropertyWithInvokeCapturesACallOfItsName() =
        assertCaptured(
            Edited(
                "Holder.kt",
                "package app\nclass Runner {\n    operator fun invoke(): Int = 2\n}\n" +
                    "class Holder {\n    fun use(): Int = label()\n    val label: Runner = Runner()\n}\n",
                added("app", "label", AddDeclarationKind.PROPERTY),
            ),
            "Labels.kt" to "package app\nfun label(): Int = 1\n",
        )
}
