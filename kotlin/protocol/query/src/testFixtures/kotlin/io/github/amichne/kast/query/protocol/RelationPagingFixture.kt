package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.*
import io.github.amichne.kast.relation.contract.*
import io.github.amichne.kast.symbol.contract.*
import io.github.amichne.kast.workspace.contract.*
import io.github.amichne.kast.workspace.contract.assumedImported
import java.nio.file.Path

/** Four deterministic ordered domain facts with a resumable provider cursor. */
class RelationPagingFixture(
    val authority: SemanticReadAuthority,
    subjectName: String = "subject",
    overload: DeclarationOverload = DeclarationOverload.Unstated,
) {
    val references = CanonicalQueryReferences()
    val selector =
        SymbolSelector.issue(
            authority,
            SymbolSearchScope.Workspace(
                SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
                SymbolGeneratedSourcePolicy.EXCLUDE,
                SymbolLibraryPolicy.EXCLUDE,
            ),
            CompilerGroundedSymbolEvidence.fromBoundary(
                    file =
                        SymbolDiscoveryFileIdentity.Workspace(
                            CanonicalWorkspaceFilePath.fromCanonicalPath(
                                    authority.workspaceRoot,
                                    Path.of(authority.workspaceRoot.value).resolve("Subject.kt"),
                                )
                                .refined()
                        ),
                    rawStartInclusive = 0,
                    rawEndExclusive = 6,
                    rawName = subjectName,
                    rawQualifiedIdentity = "sample.$subjectName",
                    kind = CompilerSymbolKind.FUNCTION,
                    signature =
                        CanonicalCompilerSignature.function(
                                rawQualifiedIdentity = "sample.$subjectName",
                                rawReceiverType = null,
                                rawContextReceiverTypes = emptyList(),
                                rawValueParameterTypes = emptyList(),
                                rawTypeParameterCount = 0,
                            )
                            .refined(),
                    overload = overload,
                )
                .refined(),
        )
    val exact = (references.issueExact(selector) as ExactSelectorIssuance.Issued).selector
    val budget =
        RelationBudget(
            ResourceBudget(
                ResultLimit.parse(3).refined(),
                WorkUnitLimit.parse(100).refined(),
                ElapsedTimeLimitMillis.parse(1_000).refined(),
            ),
            RelationByteLimit.parse(100_000).refined(),
        )
    val consumed = mutableListOf<Long>()
    val observedBoundaries = mutableListOf<RelationSearchBoundary>()
    val operations = RelationOperations(::read)
    private val startRequest =
        RelationRequest.start(selector, RelationMeaning.References, budget, RelationSearchBoundary.WORKSPACE_EXPANSION)
    private val inventory =
        RelationProviderState.references(
            (0L..3L).map { index ->
                val fact = fact(startRequest, index)
                RelationProviderLocator.Reference(
                    fact.occurrence.file,
                    fact.occurrence.range,
                    RelationProviderItemDescriptor.parse(fact.canonicalProjection().sha256Hex()).refined(),
                )
            }
        )

    suspend fun firstPage(): RelationReadResult = operations.read(startRequest)

    private suspend fun read(request: RelationRequest): RelationReadResult {
        observedBoundaries += request.boundary
        var state = (request.position as? RelationReadPosition.Resume)?.continuation?.providerState ?: inventory
        val start = state.consumedLocatorCount.value
        val end = minOf(4, start + request.budget.outputResults.value)
        val facts =
            (start until end).map { index ->
                consumed += index
                val fact = fact(request, index)
                state = state.consume(RelationProviderConsumption.GraphConfirmed(fact))
                fact
            }
        val batch =
            RelationBatch.create(
                    request,
                    facts,
                    RelationByteCount.parse(facts.sumOf { it.canonicalProjection().utf8Size() }).refined(),
                    RelationWorkCount.parse(end - start).refined(),
                    RelationResultCount.parse(facts.size).refined(),
                )
                .refined()
        return if (end == 4L)
            RelationReadResult.Complete(batch, RelationCompilation.complete(batch).coverage, assumedImported)
        else {
            val compilation =
                RelationCompilation.qualifiedResumable(
                        batch,
                        setOf(RelationLimitation.RESULT_LIMIT_REACHED),
                        state.providerCursor,
                        state,
                    )
                    .refined()
            RelationReadResult.Qualified(batch, compilation.coverage, assumedImported)
        }
    }

    private fun fact(request: RelationRequest, index: Long): RelationFact =
        RelationFact.create(
                request,
                request.subject,
                request.subject,
                RelationOccurrence.fromBoundary(request.subject.file, 10 + index.toInt() * 2, 11 + index.toInt() * 2)
                    .refined(),
                RelationProvenance.K2_AUTHORED_SOURCE,
            )
            .refined()

    companion object {
        fun published(overload: DeclarationOverload = DeclarationOverload.Unstated): RelationPagingFixture =
            RelationPagingFixture(SemanticReadLease(root(), readTestGeneration(7).refined()), overload = overload)

        fun live(): RelationPagingFixture = RelationPagingFixture(LiveReadAuthorityFixture.create(root()))

        private fun root() = CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")).refined()

        private fun <T, F> Refinement<T, F>.refined(): T =
            when (this) {
                is Refinement.Refined -> value
                is Refinement.Rejected -> error("Fixture rejection: $failure")
            }
    }
}
