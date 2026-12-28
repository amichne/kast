package io.github.amichne.kast.cli.publicshell

/** The calls that a plan keeps because a person accepts them. */
internal sealed interface PublicCliWaivers {
    data object None : PublicCliWaivers

    /** The waivers in the file [baseline], as a check of the file [rule] reads them. */
    data class OfRule(val rule: String, val baseline: String) : PublicCliWaivers
}
