package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class QueryContainmentDocument {
    DIRECT,
    DESCENDANTS,
}

@Serializable
data class QueryDirectoryScopeDocument(
    @ProtocolStringConstraint(pattern = "^(?:\\.|(?!/)(?!.*(?:^|/)(?:\\.|\\.\\.)(?:/|$))(?!.*//)[^\\x00-\\x1F\\x7F]+)$")
    val path: ProtocolText,
    val containment: QueryContainmentDocument,
) {
    internal val isWholeWorkspace: Boolean
        get() = path.value == "." && containment == QueryContainmentDocument.DESCENDANTS
}

@Serializable
data class QueryPackageScopeDocument(
    @ProtocolStringConstraint(pattern = "^(?!.*\\.(?:[0-9.]|$))[A-Za-z_][A-Za-z0-9_.]*$") val name: ProtocolText,
    val containment: QueryContainmentDocument,
)

/** Intersected source-set, directory, and semantic-package discovery domain. */
@Serializable
data class QueryScopeDocument(
    @ProtocolCollectionConstraint(minimumItems = 1, uniqueItems = true)
    @SerialName("source_sets")
    val sourceSets: BoundedProtocolList<ProtocolText>? = null,
    val directory: QueryDirectoryScopeDocument?,
    @SerialName("package_name") val packageName: QueryPackageScopeDocument?,
) {
    /** True when nothing narrows the search. A public request without a scope names the directory `.`. */
    val isWholeWorkspace: Boolean
        get() = sourceSets == null && packageName == null && (directory == null || directory.isWholeWorkspace)
}
