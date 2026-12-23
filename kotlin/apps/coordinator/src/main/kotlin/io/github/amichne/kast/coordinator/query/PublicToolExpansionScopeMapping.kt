package io.github.amichne.kast.coordinator.query

import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryDirectoryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryInclusionPolicyDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoverySourcePolicyDocument
import io.github.amichne.kast.protocol.contract.QueryExpansionScopeDocument
import io.github.amichne.kast.protocol.contract.QueryPackageScopeDocument

/** Public domain syntax lowers to the existing expansion owner, independently of producer selection. */
internal fun PublicToolExpansionScope.lowerExpansionScope(): QueryExpansionScopeDocument =
    when (this) {
        PublicToolImpactWorkspaceDomain -> QueryExpansionScopeDocument.Workspace
        PublicToolImpactRetainedDomain -> QueryExpansionScopeDocument.RetainedSeed
        is PublicToolImpactSourceDomain ->
            QueryExpansionScopeDocument.Sources(
                sourceSets,
                directory?.let { QueryDirectoryScopeDocument(it, containment(includeSubdirectories)) },
                sourcePolicy.document(),
                generatedSources.document(),
                packageName?.let { QueryPackageScopeDocument(it, containment(includeSubpackages)) },
            )
    }

/** Omission selects descendants for both directories and packages. */
private fun containment(includeNested: Boolean?): QueryContainmentDocument =
    if (includeNested ?: true) QueryContainmentDocument.DESCENDANTS else QueryContainmentDocument.DIRECT

private fun PublicToolSourcePolicy.document(): QueryDiscoverySourcePolicyDocument =
    when (this) {
        PublicToolSourcePolicy.PRODUCTION_ONLY -> QueryDiscoverySourcePolicyDocument.PRODUCTION_ONLY
        PublicToolSourcePolicy.TEST_ONLY -> QueryDiscoverySourcePolicyDocument.TEST_ONLY
        PublicToolSourcePolicy.PRODUCTION_AND_TEST -> QueryDiscoverySourcePolicyDocument.PRODUCTION_AND_TEST
    }

private fun PublicToolGeneratedSources.document(): QueryDiscoveryInclusionPolicyDocument =
    when (this) {
        PublicToolGeneratedSources.EXCLUDE -> QueryDiscoveryInclusionPolicyDocument.EXCLUDE
        PublicToolGeneratedSources.INCLUDE -> QueryDiscoveryInclusionPolicyDocument.INCLUDE
    }
