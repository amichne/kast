package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.workspace.contract.ImportedSourceRoots
import io.github.amichne.kast.workspace.contract.UnimportedSourceRoots

/** Finite host-neutral reasons the compiler port cannot produce discovery evidence. */
enum class SymbolCompilerRejection {
    SCOPE_REJECTED,
    SCOPE_SOURCE_SET_NOT_IN_MODEL,
    /** The directory meets no source root the model imports. */
    SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS,
    /** The directory meets only imported source roots that the scope leaves out. */
    SCOPE_DIRECTORY_IN_EXCLUDED_SOURCE_ROOTS,
    /** The directory or file does not exist. */
    SCOPE_DIRECTORY_ABSENT,
    /**
     * The exact name has no source declaration in the selected file, but a class declared there gets a member of that
     * name from the compiler (a data class `componentN`, `copy`, `equals`, `hashCode` or `toString`, or an enum class
     * `values`, `valueOf` or `entries`). The member exists, yet no source declaration can be selected.
     */
    NAME_COMPILER_GENERATED,
    WORKSPACE_INDEX_UNAVAILABLE,
    PROVIDER_UNAVAILABLE,
    INTERNAL_INVARIANT,
}

/** Closed output of one bounded scope-compiled symbol query. */
sealed interface SymbolCompilation {
    /** [imported] proves that the request's [evidenceSources] were imported before the enumeration. */
    data class Compiled(val outcome: SymbolDiscoveryOutcome, val imported: ImportedSourceRoots) : SymbolCompilation

    data class Rejected(val reason: SymbolCompilerRejection) : SymbolCompilation

    /**
     * Source files lie in source roots that the imported Gradle model owns but the captured IDE model does not contain,
     * so the IDE has not indexed them. Emptiness would be vacuous until the workspace is imported again; [roots] names
     * each one.
     */
    data class SourceRootsNotImported(val roots: UnimportedSourceRoots) : SymbolCompilation
}

/** Host-neutral boundary implemented by one native scope compiler and index adapter. */
fun interface SymbolCompilerPort {
    /**
     * Proof transition: `SymbolDiscoveryRequest -> SymbolCompilation`.
     *
     * A compiled result establishes scope-first bounded index work and detached candidates bound to the request lease.
     * [SymbolCompilerRejection] is the closed expected failure. Native project, scope, index, VFS, and PSI values may
     * exist only inside the implementation call.
     */
    suspend fun compile(request: SymbolDiscoveryRequest): SymbolCompilation
}

/** Finite internal failures for query declaration discovery. */
enum class SymbolDiscoveryRejection {
    WORKSPACE_NOT_READY,
    STALE_GENERATION,
    SCOPE_REJECTED,
    SCOPE_SOURCE_SET_NOT_IN_MODEL,
    /** The directory meets no source root the model imports. */
    SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS,
    /** The directory meets only imported source roots that the scope leaves out. */
    SCOPE_DIRECTORY_IN_EXCLUDED_SOURCE_ROOTS,
    /** The directory or file does not exist. */
    SCOPE_DIRECTORY_ABSENT,
    /**
     * The exact name has no source declaration in the selected file, but a class declared there gets a member of that
     * name from the compiler (a data class `componentN`, `copy`, `equals`, `hashCode` or `toString`, or an enum class
     * `values`, `valueOf` or `entries`). The member exists, yet no source declaration can be selected.
     */
    NAME_COMPILER_GENERATED,
    WORKSPACE_INDEX_UNAVAILABLE,
    PROVIDER_UNAVAILABLE,
    COMPILER_CONTRACT_VIOLATION,
}

/** Closed internal result of query declaration discovery. */
sealed interface SymbolDiscoveryResult {
    /** [imported] proves that the request's [evidenceSources] were imported before the enumeration. */
    data class Discovered(val outcome: SymbolDiscoveryOutcome, val imported: ImportedSourceRoots) :
        SymbolDiscoveryResult

    data class Rejected(val reason: SymbolDiscoveryRejection) : SymbolDiscoveryResult

    /** The scope meets owned source roots that hold unindexed source; [roots] names each one. */
    data class SourceRootsNotImported(val roots: UnimportedSourceRoots) : SymbolDiscoveryResult
}

/** Internal operation boundary for query declaration discovery. */
fun interface SymbolDiscoveryOperations {
    /**
     * Proof transition: `SymbolDiscoveryRequest -> SymbolDiscoveryResult`.
     *
     * A discovered result establishes current-generation admission plus bounded, detached, scope-compiled candidates.
     * [SymbolDiscoveryRejection] is the closed expected failure. Raw transport values may enter only before the typed
     * request is constructed.
     */
    suspend fun discover(request: SymbolDiscoveryRequest): SymbolDiscoveryResult
}
