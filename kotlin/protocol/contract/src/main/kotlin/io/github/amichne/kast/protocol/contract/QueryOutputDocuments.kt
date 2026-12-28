package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class QuerySymbolFieldDocument {
    NAME,
    LOCATION,
    SIGNATURE,
    SOURCE,
    FACTS,
    KEY,
}

@Serializable
sealed interface QueryOutputDocument {
    @Serializable
    @SerialName("IMPACT_WITNESS")
    data class ImpactWitness(val section: ImpactWitnessSectionDocument) : QueryOutputDocument

    @Serializable
    @SerialName("SYMBOLS")
    data class Symbols(
        @ProtocolCollectionConstraint(uniqueItems = true) val fields: BoundedProtocolList<QuerySymbolFieldDocument>
    ) : QueryOutputDocument

    @Serializable @SerialName("OCCURRENCES") data object Occurrences : QueryOutputDocument

    @Serializable @SerialName("TRAVERSAL_RECORDS") data object TraversalRecords : QueryOutputDocument

    @Serializable @SerialName("BINDING_ROWS") data object BindingRows : QueryOutputDocument

    @Serializable @SerialName("VALUE_PATHS") data object ValuePaths : QueryOutputDocument
}
