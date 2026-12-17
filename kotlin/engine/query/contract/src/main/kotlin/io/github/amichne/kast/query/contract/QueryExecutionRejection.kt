package io.github.amichne.kast.query.contract

/** Closed reasons a query execution is refused before or during its run. */
enum class QueryExecutionRejection {
    DISCOVERY_REJECTED,
    /** The discovery scope names a source set the model does not own; correct the source-set name. */
    DISCOVERY_SOURCE_SET_NOT_IN_MODEL,
    /** The discovery directory meets no source root the model imports; no source lies there. */
    DISCOVERY_DIRECTORY_OUTSIDE_SOURCE_ROOTS,
    /** The discovery directory meets only source roots the scope leaves out; widen the scope or name another one. */
    DISCOVERY_DIRECTORY_IN_EXCLUDED_SOURCE_ROOTS,
    /** The discovery directory or file does not exist; correct the path. */
    DISCOVERY_DIRECTORY_ABSENT,
    /**
     * Source files lie in a source root that the imported Gradle model owns but the IDE has not imported, so no index
     * covers them. Import the workspace again before you trust an empty or partial answer.
     */
    DISCOVERY_SOURCE_ROOT_NOT_IMPORTED,
    /**
     * The exact name has no source declaration in the selected file, but the compiler generates a member of that name
     * for a data or enum class declared there. The member exists without a declaration to select; select its owning
     * class or the constructor property it reads instead.
     */
    DISCOVERY_NAME_COMPILER_GENERATED,
    REFERENCE_STALE,
    BUDGET_REJECTED,
    TEXT_MATCH_LIMIT_EXCEEDED,
    /** The first relation-bearing stage received no input symbol, so no relation absence was examined. */
    RELATION_SEED_EMPTY,
    INTERNAL_CONTRACT_VIOLATION,
}
