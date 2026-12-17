package io.github.amichne.kast.change.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationSearchBoundary
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryContainment
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectory
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectoryConstraint
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryPackage
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryPackageConstraint
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySourceSets
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.workspace.contract.WorkspaceSourceSetName
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Durable replay preserves expansion alternatives and case-owned restrictions. */
@Serializable
internal sealed interface LiveRelationBoundaryDocument {
    @Serializable @SerialName("RETAINED_SUBJECT") data object RetainedSubject : LiveRelationBoundaryDocument

    @Serializable @SerialName("WORKSPACE_EXPANSION") data object WorkspaceExpansion : LiveRelationBoundaryDocument

    @Serializable @SerialName("WORKSPACE_SOURCES") data object WorkspaceSources : LiveRelationBoundaryDocument

    @Serializable
    @SerialName("EXPLICIT")
    data class Explicit(
        val scope: LivePlanScopeDocument,
        val directory: LivePlanContainmentDocument?,
        val sourceSets: LiveExpansionSourceSetsDocument,
        val packageName: LivePlanContainmentDocument? = null,
    ) : LiveRelationBoundaryDocument
}

@Serializable
internal sealed interface LiveExpansionSourceSetsDocument {
    @Serializable @SerialName("ALL") data object All : LiveExpansionSourceSetsDocument

    @Serializable @SerialName("EXACT") data class Exact(val values: List<String>) : LiveExpansionSourceSetsDocument
}

internal fun RelationSearchBoundary.document(): LiveRelationBoundaryDocument =
    when (this) {
        RelationSearchBoundary.RETAINED_SUBJECT -> LiveRelationBoundaryDocument.RetainedSubject
        RelationSearchBoundary.WORKSPACE_EXPANSION -> LiveRelationBoundaryDocument.WorkspaceExpansion
        RelationSearchBoundary.WORKSPACE_SOURCES -> LiveRelationBoundaryDocument.WorkspaceSources
        is RelationSearchBoundary.Explicit ->
            LiveRelationBoundaryDocument.Explicit(
                SymbolSearchScope.snapshot(scope).document(),
                directory?.let { LivePlanContainmentDocument(it.directory.value, it.containment.name) },
                when (val sets = sourceSets) {
                    SymbolDiscoverySourceSets.All -> LiveExpansionSourceSetsDocument.All
                    is SymbolDiscoverySourceSets.Exact ->
                        LiveExpansionSourceSetsDocument.Exact(sets.values.map { it.value })
                },
                packageName?.let { LivePlanContainmentDocument(it.packageName.value, it.containment.name) },
            )
    }

internal fun LiveRelationBoundaryDocument.restore(
    basis: LiveChangeBasis
): Refinement<RelationSearchBoundary, LiveAddDeclarationPlanDecodeFailure> =
    when (this) {
        LiveRelationBoundaryDocument.RetainedSubject -> Refinement.Refined(RelationSearchBoundary.RETAINED_SUBJECT)
        LiveRelationBoundaryDocument.WorkspaceExpansion ->
            Refinement.Refined(RelationSearchBoundary.WORKSPACE_EXPANSION)
        LiveRelationBoundaryDocument.WorkspaceSources -> Refinement.Refined(RelationSearchBoundary.WORKSPACE_SOURCES)
        is LiveRelationBoundaryDocument.Explicit -> {
            val scope =
                restoreLivePlanScope(basis, scope).required {
                    return rejected()
                }
            val directory = directory?.let {
                SymbolDiscoveryDirectoryConstraint(
                    SymbolDiscoveryDirectory.parse(it.value).required {
                        return rejected()
                    },
                    SymbolDiscoveryContainment.entries.singleOrNull { selected -> selected.name == it.containment }
                        ?: return rejected(),
                )
            }
            val sets =
                when (val captured = sourceSets) {
                    LiveExpansionSourceSetsDocument.All -> SymbolDiscoverySourceSets.All
                    is LiveExpansionSourceSetsDocument.Exact -> {
                        if (captured.values.distinct().size != captured.values.size) return rejected()
                        SymbolDiscoverySourceSets.Exact.from(
                                captured.values.mapTo(linkedSetOf()) {
                                    WorkspaceSourceSetName.parse(it).required {
                                        return rejected()
                                    }
                                }
                            )
                            .required {
                                return rejected()
                            }
                    }
                }
            val packageName = packageName?.let {
                SymbolDiscoveryPackageConstraint(
                    SymbolDiscoveryPackage.parse(it.value).required {
                        return rejected()
                    },
                    SymbolDiscoveryContainment.entries.singleOrNull { selected -> selected.name == it.containment }
                        ?: return rejected(),
                )
            }
            Refinement.Refined(RelationSearchBoundary.Explicit(scope, directory, sets, packageName))
        }
    }

private fun rejected() = Refinement.Rejected(LiveAddDeclarationPlanDecodeFailure.EVIDENCE_INCOMPLETE)

private inline fun <T, F> Refinement<T, F>.required(onFailure: () -> Nothing): T =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> onFailure()
    }
