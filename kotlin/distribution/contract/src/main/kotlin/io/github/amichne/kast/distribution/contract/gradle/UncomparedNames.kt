package io.github.amichne.kast.distribution.contract.gradle

/**
 * What never makes two checkouts differ, by its name. The Host compares with these names, and `kast baseline verify`
 * uses them to find what a build left in a checkout.
 */
object UncomparedNames {
    /** Directories of tools. Python makes its own again from the scripts beside it, which do count. */
    val TOOL_DIRECTORIES: Set<String> = setOf(".git", ".gradle", ".idea", ".kotlin", "__pycache__")

    /** Only the directory of a source file counts, because the IDE reads the file itself. */
    val SOURCE_SUFFIXES: List<String> = listOf(".kt", ".java")

    /** The Host leaves out such a directory only when the model names it as output. */
    const val BUILD_DIRECTORY: String = "build"

    /** The patterns of a shell for one name in a path. */
    val patterns: List<String> =
        TOOL_DIRECTORIES.toList() + BUILD_DIRECTORY + SOURCE_SUFFIXES.map { "*$it" }
}
