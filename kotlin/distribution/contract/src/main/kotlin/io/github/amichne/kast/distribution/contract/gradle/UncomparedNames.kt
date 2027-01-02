package io.github.amichne.kast.distribution.contract.gradle

/**
 * Directories that the comparison of two checkouts leaves out by name. The Host compares with these names, and `kast
 * baseline verify` uses them to find what a build left in a checkout.
 */
object UncomparedNames {
    /**
     * Python makes `__pycache__` again from the scripts beside it, and its package tools make `.venv` again from the
     * project files beside it. Those do count. A virtual environment can hold more directories than the checkout.
     */
    val TOOL_DIRECTORIES: Set<String> = setOf(".git", ".gradle", ".idea", ".kotlin", "__pycache__", ".venv")

    /** The Host leaves out such a directory only when the model names it as output. */
    const val BUILD_DIRECTORY: String = "build"

    val all: List<String> = TOOL_DIRECTORIES.toList() + BUILD_DIRECTORY
}
