package io.github.amichne.kast.distribution.contract.gradle

/**
 * Directories that the comparison of two checkouts leaves out by name. The Host compares with these names, and `kast
 * baseline verify` uses them to find what a build left in a checkout.
 */
object UncomparedNames {
    /** Python makes its own directory again from the scripts beside it, which do count. */
    val TOOL_DIRECTORIES: Set<String> = setOf(".git", ".gradle", ".idea", ".kotlin", "__pycache__")

    /** The Host leaves out such a directory only when the model names it as output. */
    const val BUILD_DIRECTORY: String = "build"

    val all: List<String> = TOOL_DIRECTORIES.toList() + BUILD_DIRECTORY
}
