@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

@Serializable
@JsonClassDiscriminator("type")
sealed interface ImpactReviewedCollectionSectionsDocument {
    @Serializable
    @SerialName("GROUP_BY")
    data class GroupBy(
        @SerialName("group_by_lines") val groupByLines: ImpactReviewedSourceLinesDocument,
        @SerialName("group_by_to_lines") val groupByToLines: ImpactReviewedSourceLinesDocument,
    ) : ImpactReviewedCollectionSectionsDocument

    @Serializable
    @SerialName("GROUP_BY_TRANSFORM")
    data class GroupByTransform(
        @SerialName("group_by_lines") val groupByLines: ImpactReviewedSourceLinesDocument,
        @SerialName("group_by_to_lines") val groupByToLines: ImpactReviewedSourceLinesDocument,
    ) : ImpactReviewedCollectionSectionsDocument

    @Serializable
    @SerialName("FILTER")
    data class Filter(
        @SerialName("filter_lines") val filterLines: ImpactReviewedSourceLinesDocument,
        @SerialName("filter_to_lines") val filterToLines: ImpactReviewedSourceLinesDocument,
    ) : ImpactReviewedCollectionSectionsDocument

    @Serializable
    @SerialName("MAP_NOT_NULL")
    data class MapNotNull(
        @SerialName("map_not_null_lines") val mapNotNullLines: ImpactReviewedSourceLinesDocument,
        @SerialName("map_not_null_to_lines") val mapNotNullToLines: ImpactReviewedSourceLinesDocument,
        @SerialName("for_each_lines") val forEachLines: ImpactReviewedSourceLinesDocument,
    ) : ImpactReviewedCollectionSectionsDocument

    @Serializable
    @SerialName("MAP")
    data class Map(
        @SerialName("map_lines") val mapLines: ImpactReviewedSourceLinesDocument,
        @SerialName("map_to_lines") val mapToLines: ImpactReviewedSourceLinesDocument,
    ) : ImpactReviewedCollectionSectionsDocument

    @Serializable
    @SerialName("SORTED_BY")
    data class SortedBy(
        @SerialName("sorted_by_lines") val sortedByLines: ImpactReviewedSourceLinesDocument,
        @SerialName("sorted_with_lines") val sortedWithLines: ImpactReviewedSourceLinesDocument,
        @SerialName("to_list_lines") val toListLines: ImpactReviewedSourceLinesDocument,
        @SerialName("to_mutable_list_lines") val toMutableListLines: ImpactReviewedSourceLinesDocument,
        @SerialName("collection_to_mutable_list_lines")
        val collectionToMutableListLines: ImpactReviewedSourceLinesDocument,
    ) : ImpactReviewedCollectionSectionsDocument

    @Serializable
    @SerialName("ASSOCIATE")
    data class Associate(
        @SerialName("associate_lines") val associateLines: ImpactReviewedSourceLinesDocument,
        @SerialName("associate_to_lines") val associateToLines: ImpactReviewedSourceLinesDocument,
    ) : ImpactReviewedCollectionSectionsDocument
}

@Serializable
@JsonClassDiscriminator("type")
sealed interface ImpactReviewedTupleSectionsDocument {
    @Serializable
    @SerialName("TO")
    data class To(
        @SerialName("to_lines") val toLines: ImpactReviewedSourceLinesDocument,
        @SerialName("pair_lines") val pairLines: ImpactReviewedSourceLinesDocument,
    ) : ImpactReviewedTupleSectionsDocument

    @Serializable
    @SerialName("PAIR")
    data class Pair(@SerialName("pair_lines") val pairLines: ImpactReviewedSourceLinesDocument) :
        ImpactReviewedTupleSectionsDocument
}

@Serializable
enum class ImpactReviewedLibraryHelperKindDocument {
    GROUP_LOOKUP,
    NON_NULL_LET,
    SORT_COMPARISON,
    SORT_ARRAY,
    SORT_MUTABLE_LIST,
    MAP_INSERTION,
    MAP_CAPACITY,
    COLLECTION_CAPACITY,
}

@Serializable
data class ImpactReviewedClassEvidenceDocument(
    val entry: ProtocolText,
    @ProtocolStringConstraint(pattern = "^[0-9a-f]{64}$", minimumLength = 64, maximumLength = 64)
    val sha256: ProtocolText,
)

@Serializable
data class ImpactReviewedLibraryHelperDocument(
    val kind: ImpactReviewedLibraryHelperKindDocument,
    @SerialName("source_entry") val sourceEntry: ProtocolText,
    @ProtocolStringConstraint(pattern = "^[0-9a-f]{64}$", minimumLength = 64, maximumLength = 64)
    @SerialName("source_entry_sha256")
    val sourceEntrySha256: ProtocolText,
    @ProtocolCollectionConstraint(maximumItems = 8)
    @SerialName("source_sections")
    val sourceSections: BoundedProtocolList<ImpactReviewedSourceLinesDocument>,
    @ProtocolCollectionConstraint(maximumItems = 8)
    val classes: BoundedProtocolList<ImpactReviewedClassEvidenceDocument>,
)
