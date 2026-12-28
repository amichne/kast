package io.github.amichne.kast.cli.publicshell

internal sealed interface PublicOutputContent {
    data object DOCUMENT : PublicOutputContent

    data class Projection(
        val limits: PublicJqLimits,
        val recovery: io.github.amichne.kast.protocol.wire.presentation.QueryCompletionPublicReadQuery? = null,
    ) : PublicOutputContent

    data object HELP : PublicOutputContent

    /** Nothing on stdout: a usage rejection for a caller that selects no machine output reads stderr guidance only. */
    data object ABSENT : PublicOutputContent
}

/**
 * The admitted semantic answer that a non-zero reply carries, if any. `--jq` projects a qualified or rejected answer
 * while the exit status keeps its completeness; every other non-zero reply is failure evidence that stays whole.
 */
internal enum class PublicSemanticAnswer {
    /** No admitted semantic answer, or a complete one whose exit status alone admits projection. */
    ABSENT,
    /** Proven rows whose coverage is incomplete. */
    PARTIAL,
    /** A complete answer whose exit status states a finding, such as a violated rule. */
    FINDING,
    /** A semantic rejection: its cause and recovery are the answer. */
    REJECTED,
}

/** What the shell prints, its exit status, and what an optional `--jq` projection may read. */
internal data class PublicPreparedOutput(
    val text: String,
    val exit: PublicShellExit,
    val content: PublicOutputContent = PublicOutputContent.DOCUMENT,
    val recovery: io.github.amichne.kast.protocol.wire.presentation.QueryCompletionPublicReadQuery? = null,
    val answer: PublicSemanticAnswer = PublicSemanticAnswer.ABSENT,
)
