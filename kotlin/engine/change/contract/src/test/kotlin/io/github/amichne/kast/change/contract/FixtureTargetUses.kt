package io.github.amichne.kast.change.contract

/** What a stored plan holds about the uses of its target. */
internal enum class FixtureTargetUses {
    /** A plan of an earlier build: one relation and one traversal of the uses. */
    LISTED,

    /** A plan of this build: the diagnostics of the target file only. */
    ABSENT,
}
