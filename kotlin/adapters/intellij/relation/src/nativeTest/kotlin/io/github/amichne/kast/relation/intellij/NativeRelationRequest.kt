package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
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
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import java.nio.file.Path

/** Selector evidence supplies the production scope's address; native resolution is asserted independently. */
internal fun nativeRelationRequest(
    root: Path,
    file: Path,
    offset: Int,
    scope: SymbolSearchScope =
        SymbolSearchScope.Workspace(
            SymbolSourceKindPolicy.PRODUCTION_ONLY,
            SymbolGeneratedSourcePolicy.EXCLUDE,
            SymbolLibraryPolicy.EXCLUDE,
        ),
): RelationRequest {
    val lease =
        SemanticReadLease(
            CanonicalWorkspaceRoot.fromCanonicalPath(root).nativeRefined(),
            readTestGeneration(1L).nativeRefined(),
        )
    val resources =
        ResourceBudget(
            ResultLimit.parse(8).nativeRefined(),
            WorkUnitLimit.parse(10_000L).nativeRefined(),
            ElapsedTimeLimitMillis.parse(60_000L).nativeRefined(),
        )
    val selection =
        nativeDiscoverySelection(
            search = SymbolSearchScopeRequest(lease, scope),
            file = file,
            offset = offset,
            resources = resources,
        )
    val location = selection.candidate.location as SymbolDiscoveryCandidateLocation.Declaration
    val evidence =
        CompilerGroundedSymbolEvidence.fromBoundary(
                file = location.file,
                rawStartInclusive = offset,
                rawEndExclusive = offset + "target".length,
                rawName = "target",
                rawQualifiedIdentity = "proof.target",
                kind = CompilerSymbolKind.FUNCTION,
                signature =
                    CanonicalCompilerSignature.function(
                            rawQualifiedIdentity = "proof.target",
                            rawReceiverType = null,
                            rawContextReceiverTypes = emptyList(),
                            rawValueParameterTypes = emptyList(),
                            rawTypeParameterCount = 0,
                        )
                        .nativeRefined(),
            )
            .nativeRefined()
    return RelationRequest.start(
        SymbolSelector.issue(selection, evidence).nativeRefined(),
        RelationMeaning.References,
        RelationBudget(resources, RelationByteLimit.parse(NATIVE_RELATION_BYTE_LIMIT).nativeRefined()),
    )
}

private const val NATIVE_RELATION_BYTE_LIMIT = 100_000L

/** The compiler supplies current identity before the full adapter can revalidate the selector. */
internal fun reissuedNativeRelationRequest(
    request: RelationRequest,
    evidence: CompilerGroundedSymbolEvidence,
    meaning: RelationMeaning,
    budget: RelationBudget = request.budget,
): RelationRequest {
    val file = evidence.file as io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity.Workspace
    val selection =
        nativeDiscoverySelection(
            search = SymbolSearchScopeRequest(request.subject.lease, request.searchScope),
            file = Path.of(file.path.value),
            offset = evidence.range.startInclusive,
            resources = budget.resources,
            name = evidence.name.value,
        )
    return RelationRequest.start(SymbolSelector.issue(selection, evidence).nativeRefined(), meaning, budget)
}

private fun nativeDiscoverySelection(
    search: SymbolSearchScopeRequest,
    file: Path,
    offset: Int,
    resources: ResourceBudget,
    name: String = "target",
): SymbolDiscoverySelection {
    val discovery =
        SymbolDiscoveryRequest(
            search,
            SymbolDiscoveryTarget.Name(
                kind = SymbolNameDiscoveryKind.SYMBOL,
                pattern = SymbolDiscoveryPattern.parse(name).nativeRefined(),
                match = SymbolDiscoveryMatch.EXACT_NAME,
                locals = SymbolLocalDeclarationPolicy.INCLUDE,
            ),
            SymbolDiscoveryBudget(
                resources,
                SymbolDiscoveryByteLimit.parse(10_000L).nativeRefined(),
                ResultLimit.parse(1).nativeRefined(),
            ),
        )
    val candidate =
        SymbolDiscoveryCandidate.fromBoundary(
                kind = SymbolDiscoveryKind.SYMBOL,
                rawName = name,
                lease = search.lease,
                nativePath = file,
                virtualFileUrl = file.toUri().toString(),
                rawOffset = offset,
            )
            .nativeRefined()
    val batch =
        SymbolDiscoveryBatch.create(
                request = discovery,
                candidates = listOf(candidate),
                encodedBytes = SymbolDiscoveryByteCount.parse(candidate.projectedUtf8Size().value).nativeRefined(),
                examinedWorkUnits = SymbolDiscoveryWorkCount.parse(1L).nativeRefined(),
                timings =
                    SymbolDiscoveryTimings(
                        SymbolDiscoveryElapsedNanoseconds.parse(1L).nativeRefined(),
                        SymbolDiscoveryElapsedNanoseconds.parse(1L).nativeRefined(),
                    ),
            )
            .nativeRefined()
    return SymbolDiscoverySelection.select(batch, 0).nativeRefined()
}

internal fun <Value, Failure> Refinement<Value, Failure>.nativeRefined(): Value =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error(failure.toString())
    }
