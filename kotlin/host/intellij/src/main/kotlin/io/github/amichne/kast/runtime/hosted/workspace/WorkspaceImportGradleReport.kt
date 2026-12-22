package io.github.amichne.kast.runtime.hosted.workspace

/** The failure that Gradle printed: the build file it named, when it named one, and what went wrong. */
internal data class GradlePrintedFailure(val site: GradlePrintedSite?, val message: String)

internal data class GradlePrintedSite(val file: String, val line: Int)

/**
 * Reads the first failure that Gradle prints during an import. A build script that does not compile stops the import
 * with no exception and no sync error, so this output is its only explanation.
 */
internal class WorkspaceImportGradleReport {
    private enum class Section {
        BEFORE_FAILURE,
        WHERE,
        WHAT_WENT_WRONG,
        COMPLETE,
    }

    private val pending = StringBuilder()
    private val message = StringBuilder()
    private var site: GradlePrintedSite? = null
    private var section = Section.BEFORE_FAILURE

    /** Gradle's text arrives in fragments, so a line is read only after its line break. */
    @Synchronized
    fun append(text: String) {
        for (character in text) {
            if (section == Section.COMPLETE) return
            if (character == '\n') {
                line(pending.toString().trim())
                pending.clear()
            } else if (pending.length < MAXIMUM_LINE) pending.append(character)
        }
    }

    @Synchronized
    fun failure(): GradlePrintedFailure? =
        message.toString().takeIf(String::isNotEmpty)?.let { GradlePrintedFailure(site, boundedSyncMessage(it)) }

    private fun line(line: String) {
        when {
            line == WHERE -> section = Section.WHERE
            line == WHAT_WENT_WRONG -> section = Section.WHAT_WENT_WRONG
            line.startsWith(SECTION) -> section = if (message.isEmpty()) Section.BEFORE_FAILURE else Section.COMPLETE
            line.isNotEmpty() -> content(line)
        }
    }

    private fun content(line: String) {
        when (section) {
            Section.WHERE -> site = site ?: printedSite(line)
            Section.WHAT_WENT_WRONG ->
                if (message.length < MAXIMUM_LINE) {
                    if (message.isNotEmpty()) message.append(' ')
                    message.append(line)
                }
            Section.BEFORE_FAILURE,
            Section.COMPLETE -> Unit
        }
    }

    private fun printedSite(line: String): GradlePrintedSite? {
        val (file, number) = SITE.find(line)?.destructured ?: return null
        return number.toIntOrNull()?.let { GradlePrintedSite(file, it) }
    }

    private companion object {
        const val SECTION = "* "
        const val WHERE = "* Where:"
        const val WHAT_WENT_WRONG = "* What went wrong:"
        const val MAXIMUM_LINE = 4_096
        val SITE = Regex("'(.+)' line: (\\d+)$")
    }
}
