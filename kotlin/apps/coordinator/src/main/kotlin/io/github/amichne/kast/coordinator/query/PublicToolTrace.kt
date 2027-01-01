// Generated from tools.schema.json by packaging/internal/query/generate-public-query.py. Do not edit.
@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.coordinator.query

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
@SerialName("EMIT")
internal data class PublicToolEmit(
    val output: PublicToolOutput? = null,
) : PublicToolTerminalStep

@Serializable
@SerialName("TRACE")
internal data class PublicToolTrace(
    @SerialName("expansion_scope") val expansionScope: PublicToolExpansionScope? = null,
    val output: PublicToolTraceOutput? = null,
) : PublicToolTerminalStep

@Serializable
internal sealed interface PublicToolTerminalStep

@Serializable
internal sealed interface PublicToolTraceOutput
