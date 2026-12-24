package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.psi.PsiManager
import io.github.amichne.kast.change.contract.AddDeclarationKind
import io.github.amichne.kast.change.contract.ExpectedAddDeclarationDelta
import io.github.amichne.kast.change.intellij.observeIntroducedDeclarations
import io.github.amichne.kast.change.verify.BindingComparisonFailure
import io.github.amichne.kast.change.verify.BindingComparisonScope
import io.github.amichne.kast.change.verify.HostedAddDeclarationSemanticObservationFailure
import io.github.amichne.kast.change.verify.IntroducedDeclarations
import io.github.amichne.kast.change.verify.PreservedBindings
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationBudget
import io.github.amichne.kast.relation.contract.RelationByteLimit
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.psi.KtFile

/**
 * Each case holds the source as it is after an add-declaration write. The compiler observes the added declaration,
 * reads each reference to it in the workspace sources, and the comparison decides whether an existing reference now
 * resolves to it. The observation, the read request and the comparison are the ones that the verification of an applied
 * edit uses.
 */
internal class NativeAddedDeclarationBindingComparisonTest : NativeDeclaredEffectSetFixtureTest() {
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

    /** The class body sees each member of an added companion object without a qualifier. */
    fun testAMemberOfAnAddedCompanionObjectCapturesACallInTheClassBody() =
        assertCaptured(
            Edited(
                "Holder.kt",
                "package consumer\nimport proof.helper\n" +
                    "class Holder {\n    fun use(): Int = helper()\n" +
                    "    companion object Factory {\n        fun helper(): Int = 99\n    }\n}\n",
                added("consumer", "Factory", AddDeclarationKind.OBJECT),
            ),
            "Helpers.kt" to "package proof\nfun helper(): Int = 1\n",
        )

    /**
     * The class body also sees each member that an added companion object inherits. Such a member is declared outside
     * the added text, and no read of the comparison lists the calls that it captures. The comparison gives no proof.
     */
    fun testAnAddedCompanionObjectWithASupertypeLeavesTheScopeUncovered() =
        assertEquals(
            Refinement.Rejected(BindingComparisonFailure.SCOPE_NOT_COVERED),
            compare(
                Edited(
                    "Holder.kt",
                    "package consumer\nimport proof.helper\n" +
                        "open class Helpers {\n    fun helper(): Int = 99\n}\n" +
                        "class Holder {\n    fun use(): Int = helper()\n" +
                        "    companion object Factory : Helpers()\n}\n",
                    added("consumer", "Factory", AddDeclarationKind.OBJECT),
                ),
                "Helpers.kt" to "package proof\nfun helper(): Int = 1\n",
            ),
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
                "package app\nfun anchor(): Int = 0\ntypealias Amount = Long\n",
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

    private fun assertCaptured(edited: Edited, vararg others: Pair<String, String>) {
        val compared = compare(edited, *others)
        assertEquals(Refinement.Rejected(BindingComparisonFailure.EXISTING_REFERENCE_CAPTURED), compared)
    }

    private fun compare(
        edited: Edited,
        vararg others: Pair<String, String>,
    ): Refinement<PreservedBindings, BindingComparisonFailure> =
        compare(prepare(listOf(edited.name to edited.text) + others, "stdlib-run-catching.json"), edited)

    private fun compare(
        fixture: NativeScopedTraceFixture,
        edited: Edited,
    ): Refinement<PreservedBindings, BindingComparisonFailure> = runBlocking {
        val path =
            Path.of(checkNotNull(project.basePath))
                .resolve(NativeScopedTraceFixture.SOURCE_DIRECTORY)
                .resolve(edited.name)
        val source =
            SymbolDiscoveryFileIdentity.fromBoundary(
                    fixture.lease.workspaceRoot,
                    path,
                    VfsUtilCore.pathToUrl(path.toString()),
                )
                .traceRefined() as SymbolDiscoveryFileIdentity.Workspace
        val introduced =
            ReadAction.compute<
                    Refinement<IntroducedDeclarations, HostedAddDeclarationSemanticObservationFailure>,
                    RuntimeException,
                > {
                    observeIntroducedDeclarations(
                        authority = fixture.lease,
                        file =
                            PsiManager.getInstance(project)
                                .findFile(checkNotNull(LocalFileSystem.getInstance().findFileByNioFile(path)))
                                as KtFile,
                        source = source,
                        expected = edited.added,
                    )
                }
                .traceRefined()
        val budget =
            RelationBudget(
                NativeScopedTraceFixture.resources,
                RelationByteLimit.parse(NativeScopedTraceFixture.RETURNED_BYTES).traceRefined(),
            )
        val relations = fixture.relations()
        val reads = introduced.all.map { relations.read(PreservedBindings.request(it, budget)) }
        PreservedBindings.compare(file = source, expected = edited.added, introduced = introduced, reads = reads)
    }

    private fun added(
        packageName: String,
        name: String,
        kind: AddDeclarationKind = AddDeclarationKind.FUNCTION,
    ): ExpectedAddDeclarationDelta = ExpectedAddDeclarationDelta.admit(packageName, name, kind).traceRefined()

    /** The target file after the write, and the declaration that the write added to it. */
    private class Edited(val name: String, val text: String, val added: ExpectedAddDeclarationDelta)
}
