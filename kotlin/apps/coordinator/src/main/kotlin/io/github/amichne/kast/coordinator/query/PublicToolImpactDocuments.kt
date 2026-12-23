// Generated from tools.schema.json by packaging/internal/query/generate-public-query.py. Do not edit.
package io.github.amichne.kast.coordinator.query

import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ProtocolText
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable @SerialName("WORKSPACE") internal data object PublicToolImpactWorkspaceDomain : PublicToolExpansionScope

@Serializable
@SerialName("RETAINED_SEED")
internal data object PublicToolImpactRetainedDomain : PublicToolExpansionScope

@Serializable
@SerialName("SOURCE_DOMAIN")
internal data class PublicToolImpactSourceDomain(
    @SerialName("source_sets") val sourceSets: BoundedProtocolList<ProtocolText>? = null,
    val directory: ProtocolText? = null,
    @SerialName("include_subdirectories") val includeSubdirectories: Boolean? = null,
    @SerialName("package_name") val packageName: ProtocolText? = null,
    @SerialName("include_subpackages") val includeSubpackages: Boolean? = null,
    @SerialName("source_policy") val sourcePolicy: PublicToolSourcePolicy,
    @SerialName("generated_sources") val generatedSources: PublicToolGeneratedSources,
) : PublicToolExpansionScope

@Serializable
@SerialName("IMPACT")
internal data class PublicToolImpactSource(
    val seeds: BoundedProtocolList<io.github.amichne.kast.protocol.contract.QueryImpactProducerDocument>,
    val declarations: BoundedProtocolList<io.github.amichne.kast.protocol.contract.QueryImpactDeclarationDocument>,
    val models: BoundedProtocolList<io.github.amichne.kast.protocol.contract.ImpactRequestedModelDocument>,
    val domain: PublicToolExpansionScope,
    val flow: io.github.amichne.kast.protocol.contract.QueryImpactFlowDocument,
    @SerialName("requested_sites")
    val requestedSites:
        BoundedProtocolList<io.github.amichne.kast.protocol.contract.ImpactRequestedValueSiteDocument>? =
        null,
) : PublicToolSource

@Serializable
@SerialName("IMPACT_WITNESS")
internal data class PublicToolImpactWitnessOutput(
    val section: io.github.amichne.kast.protocol.contract.ImpactWitnessSectionDocument
) : PublicToolOutput, PublicToolReadResultOutput
