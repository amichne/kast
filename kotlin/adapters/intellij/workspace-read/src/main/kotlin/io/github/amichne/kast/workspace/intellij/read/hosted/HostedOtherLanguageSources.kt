package io.github.amichne.kast.workspace.intellij.read.hosted

import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import java.nio.file.Path

/**
 * The files of one project in a language that Kast has no compiler for, for the reads of one endpoint.
 *
 * [find] decodes the name of every file that the IDE knows, in each project and library, and most reads need the
 * result. A file that appears, moves or goes away changes the read authority, so the reads of one authority share the
 * result. The first read under another authority drops it. Only the paths are kept: a read gets the text itself.
 */
internal class HostedOtherLanguageSources(private val find: () -> List<Path>) {
    private var current: UnderAuthority? = null

    /** Finds the files when a read first needs them, in the read action of that read. */
    @Synchronized
    fun under(authority: SemanticReadAuthority): () -> List<Path> {
        val retained = current
        return if (retained != null && retained.authority == authority) retained::files
        else UnderAuthority(authority).also { current = it }::files
    }

    private inner class UnderAuthority(val authority: SemanticReadAuthority) {
        /** Reads that overlap can each find the files. No read waits in a read action for another one. */
        private val found by lazy(LazyThreadSafetyMode.PUBLICATION, find)

        fun files(): List<Path> = found
    }
}
