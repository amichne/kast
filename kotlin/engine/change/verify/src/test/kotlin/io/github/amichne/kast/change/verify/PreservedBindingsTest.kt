package io.github.amichne.kast.change.verify

import io.github.amichne.kast.change.contract.LiveAddDeclarationPlanCodec
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationByteCount
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationConfirmedReferenceTarget
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationFact
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationOccurrence
import io.github.amichne.kast.relation.contract.RelationProvenance
import io.github.amichne.kast.relation.contract.RelationReadRejection
import io.github.amichne.kast.relation.contract.RelationReadResult
import io.github.amichne.kast.relation.contract.RelationReferenceContext
import io.github.amichne.kast.relation.contract.RelationReferenceOccurrence
import io.github.amichne.kast.relation.contract.RelationReferenceOwnership
import io.github.amichne.kast.relation.contract.RelationReferenceUsage
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.relation.contract.RelationResultCount
import io.github.amichne.kast.relation.contract.RelationSearchBoundary
import io.github.amichne.kast.relation.contract.RelationWorkCount
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CanonicalWorkspaceFilePath
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.symbol.contract.SymbolSelector
import io.github.amichne.kast.workspace.contract.MovingLiveReadAuthorityFixture
import io.github.amichne.kast.workspace.contract.assumedImported
import java.nio.file.Path
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

/**
 * The comparison is the only producer of [PreservedBindings]. Each case gives it reads of the references to the
 * declaration that the fixture plan adds: `fun added() = 1` after `fun service() = 1` in `Service.kt`.
 */
class PreservedBindingsTest {
    private val plan =
        LiveAddDeclarationPlanCodec.decode(
                checkNotNull(javaClass.getResource("/live-add-declaration-plan-v2.json")).readText()
            )
            .refined()
    private val root = plan.basis.observation.reference.workspaceRoot
    private val lease = MovingLiveReadAuthorityFixture(root, UUID(0, 1)).admit()
    private val scope = BindingComparisonScope.WORKSPACE_SOURCES
    private val budget = plan.verificationScope.relations.single().budget
    private val file = plan.target.file
    private val added = selector(function(file, ADDED_START, ADDED_END, "added"))
    private val introduced = IntroducedDeclarations(added, AddedImplicitReceiver.NONE, AddedAliasUses.LISTED)

    @Test
    fun `an added declaration that no reference resolves to preserves each binding in the stated scope`() {
        val proof = PreservedBindings.compare(plan, introduced, listOf(read(added))).refined()
        assertEquals(BindingComparisonScope.WORKSPACE_SOURCES, proof.scope)
        assertEquals(listOf(CompilerGroundedSymbolEvidence.fromSelector(added)), proof.introduced)
        assertEquals(0, proof.referencesInsideAddedText)
    }

    @Test
    fun `a reference inside the added text is new code and captures nothing`() {
        val recursive = occurrence(file, ADDED_START + 4, ADDED_START + 9)
        val proof = PreservedBindings.compare(plan, introduced, listOf(read(added, recursive))).refined()
        assertEquals(1, proof.referencesInsideAddedText)
    }

    @Test
    fun `a reference in the edited file outside the added text is a captured binding`() {
        val existing = occurrence(file, plan.target.evidence.range.startInclusive + 4, ADDED_START - 2)
        assertEquals(
            BindingComparisonFailure.EXISTING_REFERENCE_CAPTURED,
            PreservedBindings.compare(plan, introduced, listOf(read(added, existing))).rejected(),
        )
    }

    @Test
    fun `a reference in another file is a captured binding even at offsets of the added text`() {
        val elsewhere = occurrence(otherFile(), ADDED_START + 4, ADDED_START + 9)
        assertEquals(
            BindingComparisonFailure.EXISTING_REFERENCE_CAPTURED,
            PreservedBindings.compare(plan, introduced, listOf(read(added, elsewhere))).rejected(),
        )
    }

    @Test
    fun `an absent rejected or incomplete read never counts as no change`() {
        val request = request(added)
        val qualified =
            RelationCompilation.qualifiedTerminal(batch(request), setOf(RelationLimitation.PROVIDER_INCOMPLETE))
                .refined()
        val reads =
            listOf(
                emptyList(),
                listOf(RelationReadResult.Rejected(RelationReadRejection.WORKSPACE_NOT_READY)),
                listOf(RelationReadResult.Qualified(qualified.batch, qualified.coverage, assumedImported)),
                listOf(read(added), read(added)),
            )
        for (incomplete in reads) {
            assertEquals(
                BindingComparisonFailure.SCOPE_NOT_COVERED,
                PreservedBindings.compare(plan, introduced, incomplete).rejected(),
            )
        }
    }

    @Test
    fun `a read of a narrower boundary another meaning or another subject is not the comparison`() {
        val anchor = selector(plan.target.evidence)
        val mismatched =
            listOf(
                complete(batch(RelationRequest.start(added, RelationMeaning.References, budget))),
                complete(batch(RelationRequest.start(added, RelationMeaning.Callers, budget, scope.boundary))),
                read(anchor),
            )
        assertEquals(
            RelationSearchBoundary.RETAINED_SUBJECT,
            RelationRequest.start(added, RelationMeaning.References, budget).boundary,
        )
        for (read in mismatched) {
            assertEquals(
                BindingComparisonFailure.READ_MISMATCH,
                PreservedBindings.compare(plan, introduced, listOf(read)).rejected(),
            )
        }
    }

    @Test
    fun `a declaration that the plan does not add cannot stand for the added one`() {
        val unplanned =
            listOf(
                selector(function(file, ADDED_START, ADDED_END, "other")),
                selector(function(otherFile(), ADDED_START, ADDED_END, "added")),
                selector(
                    CompilerGroundedSymbolEvidence.fromBoundary(
                            file,
                            ADDED_START,
                            ADDED_END,
                            "added",
                            "sample.added",
                            CompilerSymbolKind.PROPERTY,
                            CanonicalCompilerSignature.property("sample.added", null, emptyList(), "kotlin.Int")
                                .refined(),
                        )
                        .refined()
                ),
                SymbolSelector.issue(lease, plan.target.scope, function(file, ADDED_START, ADDED_END, "added")),
            )
        for (declaration in unplanned) {
            assertEquals(
                BindingComparisonFailure.READ_MISMATCH,
                PreservedBindings.compare(
                        plan,
                        IntroducedDeclarations(declaration, AddedImplicitReceiver.NONE, AddedAliasUses.LISTED),
                        listOf(read(declaration)),
                    )
                    .rejected(),
            )
        }
    }

    @Test
    fun `an added companion object is a new implicit receiver and gets no proof`() {
        assertEquals(
            BindingComparisonFailure.EDIT_NOT_COMPARABLE,
            PreservedBindings.compare(
                    plan,
                    IntroducedDeclarations(added, AddedImplicitReceiver.COMPANION_OBJECT, AddedAliasUses.LISTED),
                    listOf(read(added)),
                )
                .rejected(),
        )
    }

    @Test
    fun `an added alias of a class has constructor calls that no read lists and gets no proof`() {
        assertEquals(
            BindingComparisonFailure.EDIT_NOT_COMPARABLE,
            PreservedBindings.compare(
                    plan,
                    IntroducedDeclarations(added, AddedImplicitReceiver.NONE, AddedAliasUses.CONSTRUCTION_UNLISTED),
                    listOf(read(added)),
                )
                .rejected(),
        )
    }

    @Test
    fun `an import directive that names the added declaration is no use of it`() {
        val directive = occurrence(otherFile(), 20, 28)
        val request = request(added)
        val imported =
            RelationReferenceOccurrence.confirmed(
                    request = request,
                    target =
                        RelationConfirmedReferenceTarget.fromCompiler(
                                request.subject,
                                CompilerGroundedSymbolEvidence.fromSelector(added),
                            )
                            .refined(),
                    occurrence = directive,
                    context = RelationReferenceContext.IMPORT,
                    usage = RelationReferenceUsage.MENTION,
                    ownership = RelationReferenceOwnership.FileScoped(RelationReferenceContext.IMPORT),
                    provenance = RelationProvenance.K2_AUTHORED_SOURCE,
                )
                .refined()
        val batch =
            RelationBatch.create(
                    request = request,
                    facts = emptyList(),
                    encodedBytes = RelationByteCount.parse(imported.canonicalProjection().utf8Size()).refined(),
                    examinedWorkUnits = RelationWorkCount.parse(1).refined(),
                    resultCount = RelationResultCount.parse(1).refined(),
                    referenceOccurrences = listOf(imported),
                )
                .refined()
        assertEquals(
            0,
            PreservedBindings.compare(plan, introduced, listOf(complete(batch))).refined().referencesInsideAddedText,
        )
    }

    private fun selector(evidence: CompilerGroundedSymbolEvidence): SymbolSelector =
        SymbolSelector.issue(lease, scope.search, evidence)

    private fun function(
        file: SymbolDiscoveryFileIdentity,
        start: Int,
        end: Int,
        name: String,
    ): CompilerGroundedSymbolEvidence =
        CompilerGroundedSymbolEvidence.fromBoundary(
                file,
                start,
                end,
                name,
                "sample.$name",
                CompilerSymbolKind.FUNCTION,
                CanonicalCompilerSignature.function("sample.$name", null, emptyList(), emptyList(), 0).refined(),
            )
            .refined()

    private fun otherFile(): SymbolDiscoveryFileIdentity =
        SymbolDiscoveryFileIdentity.Workspace(
            CanonicalWorkspaceFilePath.fromCanonicalPath(
                    root,
                    Path.of("/workspace/app/src/main/kotlin/sample/Other.kt"),
                )
                .refined()
        )

    private fun occurrence(file: SymbolDiscoveryFileIdentity, start: Int, end: Int): RelationOccurrence =
        RelationOccurrence.fromBoundary(file, start, end).refined()

    private fun request(subject: SymbolSelector): RelationRequest =
        RelationRequest.start(subject, RelationMeaning.References, budget, scope.boundary)

    /** One complete read of the references to [subject], each from the planned target as the referencing code. */
    private fun read(subject: SymbolSelector, vararg references: RelationOccurrence): RelationReadResult =
        complete(batch(request(subject), *references))

    private fun complete(batch: RelationBatch): RelationReadResult {
        val complete = RelationCompilation.complete(batch)
        return RelationReadResult.Complete(complete.batch, complete.coverage, assumedImported)
    }

    private fun batch(request: RelationRequest, vararg references: RelationOccurrence): RelationBatch {
        val source = RelationEndpoint.resolve(lease, request.subject.scope, plan.target.evidence).refined()
        val facts = references.map { occurrence ->
            RelationFact.create(request, source, request.subject, occurrence, RelationProvenance.K2_AUTHORED_SOURCE)
                .refined()
        }
        return RelationBatch.create(
                request = request,
                facts = facts,
                encodedBytes = RelationByteCount.parse(facts.sumOf { it.canonicalProjection().utf8Size() }).refined(),
                examinedWorkUnits = RelationWorkCount.parse(facts.size.toLong()).refined(),
                resultCount = RelationResultCount.parse(facts.size).refined(),
            )
            .refined()
    }

    private fun <T, F> Refinement<T, F>.refined(): T = assertInstanceOf<Refinement.Refined<T>>(this).value

    private fun <T, F> Refinement<T, F>.rejected(): F = assertInstanceOf<Refinement.Rejected<F>>(this).failure

    private companion object {
        /** `fun added() = 1` starts after the planned target `fun service() = 1`, which ends at offset 32. */
        const val ADDED_START = 34
        const val ADDED_END = 49
    }
}
