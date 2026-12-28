@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Original admitted semantic question; retained presentation never replaces its source, operators, or output. */
@Serializable
data class QueryQuestionDocument(
    val from: QueryFromDocument,
    val steps: BoundedProtocolList<QueryStepDocument>,
    val output: QueryOutputDocument,
    @kotlinx.serialization.Required
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.ALWAYS)
    @SerialName("proof_model")
    val proofModel: QueryProofModelDocument = QueryProofModelDocument(),
) {
    companion object {
        fun from(request: QueryRunRequest.Run): QueryQuestionDocument =
            QueryQuestionDocument(request.from, request.steps, request.output, request.completionBasis)
    }

    /** The question as an answer reports it: with the weakest callback evidence used, and the rules it applied. */
    fun withCallbackEvidence(evidence: QueryCallbackEvidenceDocument): QueryQuestionDocument =
        copy(proofModel = proofModel.withCallbackEvidence(evidence))
}
