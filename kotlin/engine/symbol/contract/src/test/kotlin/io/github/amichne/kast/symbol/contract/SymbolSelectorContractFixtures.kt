package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import java.nio.file.Path

/** The selection and compiler evidence that the selector contract cases issue selectors from. */
internal fun evidence(
    selection: SymbolDiscoverySelection,
    parameterType: String,
    overload: DeclarationOverload = DeclarationOverload.Unstated,
): CompilerGroundedSymbolEvidence {
    val location = selection.candidate.location as SymbolDiscoveryCandidateLocation.Declaration
    val signature =
        CanonicalCompilerSignature.function(
                rawQualifiedIdentity = "sample.Service.call",
                rawReceiverType = null,
                rawContextReceiverTypes = emptyList(),
                rawValueParameterTypes = listOf(parameterType),
                rawTypeParameterCount = 0,
            )
            .refined()
    return CompilerGroundedSymbolEvidence.fromBoundary(
            file = location.file,
            rawStartInclusive = location.offset.value,
            rawEndExclusive = location.offset.value + 10,
            rawName = selection.candidate.name.value,
            rawQualifiedIdentity = "sample.Service.call",
            kind = CompilerSymbolKind.FUNCTION,
            signature = signature,
            overload = overload,
        )
        .refined()
}

internal fun selection(
    root: Path = Path.of("/workspace"),
    file: Path = root.resolve("src/Service.kt"),
    offset: Int = 7,
    name: String = "call",
): SymbolDiscoverySelection {
    val lease =
        SemanticReadLease(
            CanonicalWorkspaceRoot.fromCanonicalPath(root).refined(),
            readTestGeneration(7L).refined(),
        )
    val request = selectionRequest(lease)
    val candidate =
        SymbolDiscoveryCandidate.fromBoundary(
                kind = SymbolDiscoveryKind.SYMBOL,
                rawName = name,
                lease = lease,
                nativePath = file,
                virtualFileUrl = "file://$file",
                rawOffset = offset,
            )
            .refined()
    val batch =
        SymbolDiscoveryBatch.create(
                request,
                listOf(candidate),
                candidate.projectedUtf8Size(),
                SymbolDiscoveryWorkCount.parse(1L).refined(),
                SymbolDiscoveryTimings(
                    SymbolDiscoveryElapsedNanoseconds.parse(1L).refined(),
                    SymbolDiscoveryElapsedNanoseconds.parse(1L).refined(),
                ),
            )
            .refined()
    return SymbolDiscoverySelection.select(batch, 0).refined()
}

/** A fuzzy search for `call` that also searches locals, as the selector cases were written against. */
private fun selectionRequest(lease: SemanticReadLease): SymbolDiscoveryRequest =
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
            pattern = SymbolDiscoveryPattern.parse("call").refined(),
            match = SymbolDiscoveryMatch.FUZZY,
            locals = SymbolLocalDeclarationPolicy.INCLUDE,
        ),
        SymbolDiscoveryBudget(
            ResourceBudget(
                ResultLimit.parse(1).refined(),
                WorkUnitLimit.parse(10L).refined(),
                ElapsedTimeLimitMillis.parse(1_000L).refined(),
            ),
            SymbolDiscoveryByteLimit.parse(10_000L).refined(),
        ),
    )

private fun <Strong, Failure> Refinement<Strong, Failure>.refined(): Strong =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error(failure.toString())
    }
