package io.github.amichne.kast.runtime.hosted.lifecycle

/**
 * Moves the donor root to the recipient root in model text.
 *
 * A path under the donor root moves to the same place under the recipient root. A sibling directory that only shares
 * the root's prefix stays. A project-relative path that leaves the root, such as `$PROJECT_DIR$/../../gradle`, names a
 * place outside both worktrees; it becomes that absolute place, because the recipient can sit at another depth.
 */
internal class GradleRootRelocation(private val from: String, private val to: String) {
    private val pattern = Regex(Regex.escape(from) + """(?=[/\\;:"'\s<>&!]|$)""")
    private val replacement = Regex.escapeReplacement(to)
    private val donorSegments = from.trimEnd('/').split('/')

    private val escaped = xmlEscaped(from)
    private val xml: GradleRootRelocation? by
        lazy(LazyThreadSafetyMode.NONE) {
            if (escaped == from) null else GradleRootRelocation(escaped, xmlEscaped(to))
        }

    fun text(value: String): String {
        val anchored = if (PROJECT_DIR_ESCAPE !in value) value else PROJECT_ESCAPE.replace(value, ::outsideDonor)
        return if (from !in anchored) anchored else pattern.replace(anchored, replacement)
    }

    /**
     * The same move for an XML document. IntelliJ escapes the markup characters of a path in attributes and text, but
     * not in the CDATA that holds the tracker state, so a root with such characters moves in both forms.
     */
    fun xmlText(value: String): String = text(xml?.text(value) ?: value)

    /** The donor directory that `$PROJECT_DIR$/..` repeated names; the match itself when it climbs past the top. */
    private fun outsideDonor(match: MatchResult): String {
        val climbs = match.groupValues[1].length / PARENT_STEP.length
        val kept = donorSegments.size - climbs
        return if (kept < 2) match.value else donorSegments.subList(0, kept).joinToString("/")
    }

    private companion object {
        fun xmlEscaped(path: String): String =
            path.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

        const val PARENT_STEP = "/.."
        const val PROJECT_DIR_ESCAPE = "\$PROJECT_DIR\$/.."
        val PROJECT_ESCAPE = Regex("""\${'$'}PROJECT_DIR\${'$'}((?:/\.\.)+)(?=[/\\;:"'\s<>&!]|$)""")
    }
}
