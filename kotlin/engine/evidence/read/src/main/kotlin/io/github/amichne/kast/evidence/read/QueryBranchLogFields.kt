package io.github.amichne.kast.evidence.read

import io.github.amichne.kast.workspace.contract.SemanticReadRevisionKey
import kotlinx.serialization.Serializable

/** Preserve the complete branch record. No standalone revision encoder is exported. */
@Serializable
class QueryBranchLogFields
private constructor(
    val readId: String?,
    val branch: String,
    val source: String,
    private val authority: String,
    val effectiveExpansionDomain: String,
    val scope: String,
    val sourceKinds: String,
    val generatedSources: String,
    val reads: Int,
    val chargedWorkUnits: Long,
    val examinedWorkUnits: Long?,
    val elapsedMillis: Long,
    val emittedFacts: Int,
    val outcome: String,
    val limitations: List<String>,
) {
    companion object {
        @EvidenceCodec
        fun forRead(
            readId: String?,
            branch: String,
            source: String,
            authority: SemanticReadRevisionKey,
            effectiveExpansionDomain: String,
            scope: String,
            sourceKinds: String,
            generatedSources: String,
            reads: Int,
            chargedWorkUnits: Long,
            examinedWorkUnits: Long?,
            elapsedMillis: Long,
            emittedFacts: Int,
            outcome: String,
            limitations: List<String>,
        ): QueryBranchLogFields =
            QueryBranchLogFields(
                readId,
                branch,
                source,
                authority.text(),
                effectiveExpansionDomain,
                scope,
                sourceKinds,
                generatedSources,
                reads,
                chargedWorkUnits,
                examinedWorkUnits,
                elapsedMillis,
                emittedFacts,
                outcome,
                limitations,
            )
    }
}
