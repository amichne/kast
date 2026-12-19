@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire.presentation

import io.github.amichne.kast.protocol.contract.MAX_PROTOCOL_ITEMS
import io.github.amichne.kast.protocol.contract.ProtocolCollectionConstraint
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryCompletionEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.SymbolDiscoveryMatchDocument
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable internal data class QueryCompletionPublicSeedQuery(val request: QueryCompletionPublicSeedRequest)

@Serializable
internal enum class QueryCompletionPublicSeedAction {
    RUN
}

@Serializable
internal enum class QueryCompletionPublicSeedSourceKind {
    SYMBOL_REFS
}

@Serializable
internal data class QueryCompletionPublicSeedSource(
    @ProtocolCollectionConstraint(minimumItems = 1, maximumItems = MAX_PROTOCOL_ITEMS)
    @SerialName("symbol_refs")
    val symbolRefs: List<ProtocolText>,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val type: QueryCompletionPublicSeedSourceKind = QueryCompletionPublicSeedSourceKind.SYMBOL_REFS,
)

@Serializable
internal data class QueryCompletionPublicSeedRequest(
    val source: QueryCompletionPublicSeedSource,
    @SerialName("terminal_step") val terminalStep: QueryCompletionPublicSeedTerminal,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @ProtocolCollectionConstraint(minimumItems = 1, maximumItems = 1)
    val steps: List<QueryCompletionPublicSourceUseStep>? = null,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val type: QueryCompletionPublicSeedAction = QueryCompletionPublicSeedAction.RUN,
)

@Serializable
internal enum class QueryCompletionPublicSeedTerminalKind {
    EMIT
}

@Serializable
internal data class QueryCompletionPublicSeedTerminal(
    val output: QueryCompletionPublicReadOutput,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val type: QueryCompletionPublicSeedTerminalKind = QueryCompletionPublicSeedTerminalKind.EMIT,
)

/** An exact seed is a separate, smaller question, never a replacement for original discovery coverage. */
internal fun completionSeedQuery(retained: QueryCompletionEvidenceDocument.Retained): QueryCompletionPublicSeedQuery? {
    val source = retained.question.from as? QueryFromDocument.Symbols ?: return null
    val match = source.match as? QueryMatchDocument.Name ?: return null
    if (match.matching != SymbolDiscoveryMatchDocument.EXACT_NAME || retained.question.steps.values.isNotEmpty())
        return null
    val output = retained.question.output as? QueryOutputDocument.Symbols ?: return null
    val row =
        retained.preview.values.firstOrNull { it is QueryResultItemDocument.ExactSymbol }
            as? QueryResultItemDocument.ExactSymbol ?: return null
    return QueryCompletionPublicSeedQuery(
        QueryCompletionPublicSeedRequest(
            QueryCompletionPublicSeedSource(listOf(row.ref.token)),
            QueryCompletionPublicSeedTerminal(output.toCompletionPublicOutput()),
        )
    )
}
