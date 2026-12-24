package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.change.contract.AddDeclarationKind
import io.github.amichne.kast.change.contract.AddedTextSpan
import io.github.amichne.kast.change.verify.BindingComparisonFailure
import io.github.amichne.kast.change.verify.BindingComparisonScope
import io.github.amichne.kast.kernel.Refinement

/** Captures that the reference reads of the added declaration list, and the controls that capture nothing. */
internal class NativeAddedDeclarationBindingComparisonTest : NativeBindingComparisonFixtureTest() {
    /** Issue #1864: `Holder.use` called the imported `proof.helper` before the member `helper` was added. */
    fun testAnAddedMemberThatShadowsAnImportedFunctionCapturesTheCall() =
        assertCaptured(
            Edited(
                "Holder.kt",
                "package consumer\nimport proof.helper\n" +
                    "class Holder {\n    fun use(): Int = helper()\n    fun helper(): Int = 99\n}\n",
                added("consumer", "helper"),
            ),
            "Helpers.kt" to "package proof\nfun helper(): Int = 1\n",
        )

    /** A member takes precedence over an extension function: `box.size()` in another file called the extension. */
    fun testAnAddedMemberCapturesACallOfAnExtensionFunctionInAnotherFile() =
        assertCaptured(
            Edited("Box.kt", "package consumer\nclass Box {\n    fun size(): Int = 2\n}\n", added("consumer", "size")),
            "Extensions.kt" to "package consumer\nfun Box.size(): Int = 1\nfun measure(box: Box): Int = box.size()\n",
        )

    /** A declaration of the same package takes precedence over a star import in each file of that package. */
    fun testAnAddedTopLevelFunctionCapturesACallThatAStarImportResolved() =
        assertCaptured(
            Edited(
                "Added.kt",
                "package app\nfun anchor(): Int = 0\nfun compute(): Int = 2\n",
                added("app", "compute"),
            ),
            "Library.kt" to "package library\nfun compute(): Int = 1\n",
            "User.kt" to "package app\nimport library.*\nfun run(): Int = compute()\n",
        )

    /** An added class takes a constructor call and a type reference from a star import. */
    fun testAnAddedClassCapturesAConstructorCallThatAStarImportResolved() =
        assertCaptured(
            Edited(
                "Added.kt",
                "package app\nfun anchor(): Int = 0\nclass Widget\n",
                added("app", "Widget", AddDeclarationKind.CLASS),
            ),
            "Library.kt" to "package library\nclass Widget\n",
            "User.kt" to "package app\nimport library.*\nfun build(): Any = Widget()\n",
        )

    /** A subclass in another file sees an added member of its superclass without a qualifier. */
    fun testAnAddedMemberCapturesACallInASubclassInAnotherFile() =
        assertCaptured(
            Edited(
                "Base.kt",
                "package consumer\nopen class Base {\n    fun helper(): Int = 99\n}\n",
                added("consumer", "helper"),
            ),
            "Helpers.kt" to "package proof\nfun helper(): Int = 1\n",
            "Sub.kt" to
                "package consumer\nimport proof.helper\nclass Sub : Base() {\n    fun use(): Int = helper()\n}\n",
        )

    /** The body of an extension function sees an added member of its receiver without a qualifier. */
    fun testAnAddedMemberCapturesACallInAnExtensionOfTheClass() =
        assertCaptured(
            Edited(
                "Base.kt",
                "package consumer\nclass Base {\n    fun helper(): Int = 99\n}\n",
                added("consumer", "helper"),
            ),
            "Helpers.kt" to "package proof\nfun helper(): Int = 1\n",
            "Extension.kt" to "package consumer\nimport proof.helper\nfun Base.use(): Int = helper()\n",
        )

    /** A more specific overload in another file of the package takes a call from the existing overload. */
    fun testAnAddedOverloadCapturesACallOfALessSpecificOverload() =
        assertCaptured(
            Edited(
                "Added.kt",
                "package app\nfun anchor(): Int = 0\nfun pick(value: Int): Int = 2\n",
                added("app", "pick"),
            ),
            "User.kt" to "package app\nfun pick(value: Any): Int = 1\nfun run(): Int = pick(1)\n",
        )

    /**
     * The added function makes the call ambiguous, and the call has no target. The read of the references is then not
     * complete, so the comparison gives no proof.
     */
    fun testAnAddedFunctionThatMakesACallAmbiguousLeavesTheScopeUncovered() =
        assertEquals(
            Refinement.Rejected(BindingComparisonFailure.SCOPE_NOT_COVERED),
            compare(
                Edited(
                    "Added.kt",
                    "package app\nfun anchor(): Int = 0\nfun pick(value: Int, extra: Int = 0): Int = 2\n",
                    added("app", "pick"),
                ),
                "User.kt" to
                    "package app\nfun pick(value: Int, other: String = \"\"): Int = 1\nfun run(): Int = pick(1)\n",
            ),
        )

    fun testAnAddedPropertyCapturesAReadThatAStarImportResolved() =
        assertCaptured(
            Edited(
                "Added.kt",
                "package app\nfun anchor(): Int = 0\nval limit: Int = 2\n",
                added("app", "limit", AddDeclarationKind.PROPERTY),
            ),
            "Library.kt" to "package library\nval limit: Int = 1\n",
            "User.kt" to "package app\nimport library.*\nfun run(): Int = limit\n",
        )

    fun testAnAddedTypeAliasCapturesATypeReferenceThatAStarImportResolved() =
        assertCaptured(
            Edited(
                "Added.kt",
                "package app\nfun anchor(): Int = 0\ntypealias Amount = (Int) -> Int\n",
                added("app", "Amount", AddDeclarationKind.TYPE_ALIAS),
            ),
            "Library.kt" to "package library\ntypealias Amount = Int\n",
            "User.kt" to "package app\nimport library.*\nfun run(value: Amount): Any = value\n",
        )

    /** A call by convention has no name at the call site. The reference read still lists it. */
    fun testAnAddedOperatorMemberCapturesEachConventionCall() {
        val conventions =
            listOf(
                "operator fun plus(other: Box): Box = this" to
                    "operator fun Box.plus(other: Box): Box = other\nfun use(a: Box, b: Box): Box = a + b\n",
                "operator fun invoke(): Int = 2" to "operator fun Box.invoke(): Int = 1\nfun use(a: Box): Int = a()\n",
                "operator fun get(index: Int): Int = 2" to
                    "operator fun Box.get(index: Int): Int = 1\nfun use(a: Box): Int = a[0]\n",
                "operator fun component1(): Int = 2" to
                    "operator fun Box.component1(): Int = 1\nfun use(a: Box): Int { val (first) = a; return first }\n",
                "operator fun contains(value: Int): Boolean = true" to
                    "operator fun Box.contains(value: Int): Boolean = false\nfun use(a: Box): Boolean = 1 in a\n",
            )
        val edits = conventions.mapIndexed { index, (member, _) ->
            Edited(
                "convention$index/Box.kt",
                "package convention$index\nclass Box {\n    $member\n}\n",
                added("convention$index", member.substringAfter("fun ").substringBefore("(")),
            )
        }
        val uses = conventions.mapIndexed { index, (_, existing) ->
            "convention$index/Uses.kt" to "package convention$index\n$existing"
        }
        val fixture = prepare(edits.map { it.name to it.text } + uses, "stdlib-run-catching.json")
        assertEquals(
            edits.map {
                it.added.declarationName to Refinement.Rejected(BindingComparisonFailure.EXISTING_REFERENCE_CAPTURED)
            },
            edits.map { it.added.declarationName to compare(fixture, it) },
        )
    }

    /** The control: no existing reference resolves to the added member, so the comparison gives its proof. */
    fun testAnAddedMemberThatCapturesNothingPreservesEachBinding() {
        val proof =
            compare(
                    Edited(
                        "Holder.kt",
                        "package consumer\nimport proof.helper\n" +
                            "class Holder {\n    fun use(): Int = helper()\n    fun other(): Int = 99\n}\n",
                        added("consumer", "other"),
                    ),
                    "Helpers.kt" to "package proof\nfun helper(): Int = 1\n",
                )
                .traceRefined()
        assertEquals(BindingComparisonScope.WORKSPACE_SOURCES, proof.scope)
        assertEquals(listOf("other"), proof.introduced.map { it.name.value })
        assertEquals(0, proof.referencesInsideAddedText)
    }

    /** The control: a reference inside the added text is new code. It did not resolve to another target before. */
    fun testARecursiveAddedFunctionReferencesOnlyItsOwnText() {
        val proof =
            compare(
                    Edited(
                        "Added.kt",
                        "package app\nfun anchor(): Int = 0\n" +
                            "fun countdown(n: Int): Int = if (n == 0) 0 else countdown(n - 1)\n",
                        added("app", "countdown"),
                    ),
                    "User.kt" to "package app\nfun run(): Int = anchor()\n",
                )
                .traceRefined()
        assertEquals(1, proof.referencesInsideAddedText)
    }

    /** The file already has two functions named `size`. The place of the added text identifies the third one. */
    fun testAnAddedOverloadInAFileThatHasTheNameIsTheComparedDeclaration() {
        val member = "fun size(scale: Int): Int = scale"
        val proof =
            compare(
                    overload(member),
                    "User.kt" to "package app\nfun measure(box: Box): Int = box.size() + size(\"a\")\n",
                )
                .traceRefined()
        assertEquals(listOf("size"), proof.introduced.map { it.name.value })
        assertEquals(0, proof.referencesInsideAddedText)
    }

    /** A member with the name of an extension in the same file takes the calls of that extension. */
    fun testAnAddedMemberCapturesACallOfAnExtensionFunctionInTheSameFile() =
        assertCaptured(
            overload("fun double(): Int = 4"),
            "User.kt" to "package app\nfun measure(box: Box): Int = box.double()\n",
        )

    private fun overload(member: String): Edited {
        val before = "package app\nclass Box {\n    fun size(): Int = 1\n    "
        return Edited(
            name = "Box.kt",
            text = "$before$member\n}\nfun size(name: String): Int = name.length\nfun Box.double(): Int = 2\n",
            added = added("app", member.substringAfter("fun ").substringBefore("(")),
            addedText = AddedTextSpan(before.length, before.length + member.length),
        )
    }
}
