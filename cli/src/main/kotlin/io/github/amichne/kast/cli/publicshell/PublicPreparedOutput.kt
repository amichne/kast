package io.github.amichne.kast.cli.publicshell

internal sealed interface PublicOutputContent {
    data object DOCUMENT : PublicOutputContent

    data class Projection(
        val limits: PublicJqLimits,
        val recovery: io.github.amichne.kast.protocol.wire.presentation.QueryCompletionPublicReadQuery? = null,
    ) : PublicOutputContent

    data object HELP : PublicOutputContent
}

/**
 * Whether the reply is a qualified document. Its rows are proven and its coverage is not, so `--jq` may project them
 * while the exit status keeps the qualification.
 */
internal enum class PublicQualifiedRows {
    ABSENT,
    PRESENT,
}

/** What the shell prints, its exit status, and what an optional `--jq` projection may read. */
internal data class PublicPreparedOutput(
    val text: String,
    val exit: PublicShellExit,
    val content: PublicOutputContent = PublicOutputContent.DOCUMENT,
    val recovery: io.github.amichne.kast.protocol.wire.presentation.QueryCompletionPublicReadQuery? = null,
    val qualifiedRows: PublicQualifiedRows = PublicQualifiedRows.ABSENT,
)
