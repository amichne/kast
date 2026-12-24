package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.psi.PsiManager
import io.github.amichne.kast.change.contract.AddDeclarationKind
import io.github.amichne.kast.change.contract.AddedTextSpan
import io.github.amichne.kast.change.contract.ExpectedAddDeclarationDelta
import io.github.amichne.kast.change.intellij.observeIntroducedDeclarations
import io.github.amichne.kast.change.verify.BindingComparisonFailure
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
@Suppress("AbstractClassCanBeConcreteClass")
internal abstract class NativeBindingComparisonFixtureTest : NativeDeclaredEffectSetFixtureTest() {
    protected fun assertCaptured(edited: Edited, vararg others: Pair<String, String>) {
        val compared = compare(edited, *others)
        assertEquals(Refinement.Rejected(BindingComparisonFailure.EXISTING_REFERENCE_CAPTURED), compared)
    }

    protected fun compare(
        edited: Edited,
        vararg others: Pair<String, String>,
    ): Refinement<PreservedBindings, BindingComparisonFailure> =
        compare(prepare(listOf(edited.name to edited.text) + others, "stdlib-run-catching.json"), edited)

    protected fun compare(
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
                        text = edited.addedText,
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

    protected fun added(
        packageName: String,
        name: String,
        kind: AddDeclarationKind = AddDeclarationKind.FUNCTION,
    ): ExpectedAddDeclarationDelta = ExpectedAddDeclarationDelta.admit(packageName, name, kind).traceRefined()

    /** The target file after the write, and the declaration that the write added to it. */
    protected class Edited(
        val name: String,
        val text: String,
        val added: ExpectedAddDeclarationDelta,
        val addedText: AddedTextSpan = AddedTextSpan(startInclusive = 0, endExclusive = text.length),
    )
}
