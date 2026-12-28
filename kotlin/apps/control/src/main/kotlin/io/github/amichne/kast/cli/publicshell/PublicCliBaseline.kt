package io.github.amichne.kast.cli.publicshell

/** The baseline that `kast rule check` reads. A path resolves against the caller's directory. */
internal sealed interface PublicCliBaseline {
    data object None : PublicCliBaseline

    data class File(val path: String) : PublicCliBaseline
}
