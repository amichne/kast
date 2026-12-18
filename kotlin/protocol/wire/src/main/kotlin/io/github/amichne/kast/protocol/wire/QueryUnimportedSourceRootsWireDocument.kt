package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.protocol.contract.QueryUnimportedSourceRootsDocument
import kotlinx.serialization.Serializable

/** The Host wire form of the owned source roots that an execution rejection names. */
@Serializable internal data class QueryUnimportedSourceRootsWireDocument(val workspace: String, val roots: List<String>)

internal fun QueryUnimportedSourceRootsDocument.toWire(): QueryUnimportedSourceRootsWireDocument =
    QueryUnimportedSourceRootsWireDocument(workspace.value, roots.map { it.value })

/** An absent field names no roots; a present one must refine, or the whole rejection is rejected. */
internal fun QueryUnimportedSourceRootsWireDocument?.toNamedRoots():
    WireDocumentConversion<QueryUnimportedSourceRootsDocument?> =
    this?.let { QueryUnimportedSourceRootsDocument.of(it.workspace, it.roots).toWireDocumentConversion() }
        ?: WireDocumentConversion.Converted(null)
