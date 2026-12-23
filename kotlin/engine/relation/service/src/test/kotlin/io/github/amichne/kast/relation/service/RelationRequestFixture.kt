package io.github.amichne.kast.relation.service

import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.relation.contract.RelationBudget
import io.github.amichne.kast.relation.contract.RelationByteLimit
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryBatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryBudget
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryByteCount
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryByteLimit
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryCandidate
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryCandidateLocation
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryElapsedNanoseconds
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryMatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryPattern
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryRequest
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySelection
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryTarget
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryTimings
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryWorkCount
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolLocalDeclarationPolicy
import io.github.amichne.kast.symbol.contract.SymbolNameDiscoveryKind
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSearchScopeRequest
import io.github.amichne.kast.symbol.contract.SymbolSelector
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import java.nio.file.Path

/** One exact subject and its REFERENCES request, for service tests that script the compiler. */
internal fun relationRequest(lease: SemanticReadLease): RelationRequest =
    RelationRequest.start(
        relationSubject(lease),
        RelationMeaning.References,
        RelationBudget(
            ResourceBudget(
                ResultLimit.parse(8).refined(),
                WorkUnitLimit.parse(32L).refined(),
                ElapsedTimeLimitMillis.parse(1_000L).refined(),
            ),
            RelationByteLimit.parse(100_000L).refined(),
        ),
    )

internal fun relationSubject(lease: SemanticReadLease): SymbolSelector {
    val candidate =
        SymbolDiscoveryCandidate.fromBoundary(
                SymbolDiscoveryKind.SYMBOL,
                "run",
                lease,
                Path.of("${lease.workspaceRoot.value}/src/Subject.kt"),
                "file://${lease.workspaceRoot.value}/src/Subject.kt",
                41,
            )
            .refined()
    val batch =
        SymbolDiscoveryBatch.create(
                subjectDiscovery(lease),
                listOf(candidate),
                SymbolDiscoveryByteCount.parse(candidate.projectedUtf8Size().value).refined(),
                SymbolDiscoveryWorkCount.parse(1L).refined(),
                SymbolDiscoveryTimings(
                    SymbolDiscoveryElapsedNanoseconds.parse(1L).refined(),
                    SymbolDiscoveryElapsedNanoseconds.parse(1L).refined(),
                ),
            )
            .refined()
    val selection = SymbolDiscoverySelection.select(batch, 0).refined()
    return SymbolSelector.issue(selection, subjectEvidence(selection)).refined()
}

private fun subjectDiscovery(lease: SemanticReadLease): SymbolDiscoveryRequest =
    SymbolDiscoveryRequest(
        SymbolSearchScopeRequest(
            lease,
            SymbolSearchScope.Workspace(
                SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
                SymbolGeneratedSourcePolicy.INCLUDE,
                SymbolLibraryPolicy.EXCLUDE,
            ),
        ),
        SymbolDiscoveryTarget.Name(
            kind = SymbolNameDiscoveryKind.SYMBOL,
            pattern = SymbolDiscoveryPattern.parse("run").refined(),
            match = SymbolDiscoveryMatch.FUZZY,
            locals = SymbolLocalDeclarationPolicy.INCLUDE,
        ),
        SymbolDiscoveryBudget(
            ResourceBudget(
                ResultLimit.parse(1).refined(),
                WorkUnitLimit.parse(8L).refined(),
                ElapsedTimeLimitMillis.parse(1_000L).refined(),
            ),
            SymbolDiscoveryByteLimit.parse(10_000L).refined(),
        ),
    )

private fun subjectEvidence(selection: SymbolDiscoverySelection): CompilerGroundedSymbolEvidence {
    val location = selection.candidate.location as SymbolDiscoveryCandidateLocation.Declaration
    return CompilerGroundedSymbolEvidence.fromBoundary(
            location.file,
            location.offset.value,
            location.offset.value + 10,
            selection.candidate.name.value,
            "sample.Subject.run",
            CompilerSymbolKind.FUNCTION,
            CanonicalCompilerSignature.function(
                    "sample.Subject.run",
                    null,
                    emptyList(),
                    emptyList(),
                    0,
                )
                .refined(),
        )
        .refined()
}

private fun <Strong, Failure> Refinement<Strong, Failure>.refined(): Strong =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error(failure.toString())
    }
