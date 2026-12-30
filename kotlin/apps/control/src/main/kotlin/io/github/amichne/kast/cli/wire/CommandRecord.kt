package io.github.amichne.kast.cli.wire

import kotlinx.serialization.Serializable

/**
 * One line of `~/.local/state/kast/records/records.jsonl`: a finished command that read or changed code. The Go Control
 * executable writes it, and people and their scripts read it. `generateGoContracts` projects the Go type from here.
 *
 * [kind] is always `command`, so that another program can add lines of its own to the file. [status] is the exit code:
 * 0 for a complete answer and 10 for a partial one.
 */
@Serializable
internal data class CommandRecord(
    val kind: String,
    val at: String,
    val durationMillis: Long,
    val build: String,
    val directory: String,
    val arguments: List<String>,
    val status: Int,
)
