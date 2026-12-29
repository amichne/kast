package io.github.amichne.kast.workspace.contract

import io.github.amichne.kast.kernel.Refinement

/**
 * The name of a library in an answer: the file name of its archive, without the directory, which differs between
 * machines. A library without a file has the name that the build model gives it.
 */
@JvmInline
value class LibraryName private constructor(val value: String) {
    companion object {
        fun parse(raw: String): Refinement<LibraryName, LibraryNameFailure> =
            if (raw.isBlank()) Refinement.Rejected(LibraryNameFailure.BLANK) else Refinement.Refined(LibraryName(raw))
    }
}

enum class LibraryNameFailure {
    BLANK
}

/** The compiler of [module] reads [library], and the IDE cannot, so Kast sees no declaration of it there. */
data class UnreadableLibrary(val module: WorkspaceModuleIdentity, val library: LibraryName) {
    companion object {
        /** Refines the names that the build model has for the module and its library. A module always has a name. */
        fun parse(module: String, library: String): Refinement<UnreadableLibrary, LibraryNameFailure> =
            when (val name = LibraryName.parse(library)) {
                is Refinement.Refined ->
                    Refinement.Refined(UnreadableLibrary(WorkspaceModuleIdentity(module), name.value))
                is Refinement.Rejected -> name
            }
    }
}
