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
     * The exact name has no source declaration in the selected file, but the compiler generates a member of that name
     * for a data or enum class declared there. The member exists without a declaration to select; select its owning
     * class or the constructor property it reads instead.
     */
    DISCOVERY_NAME_COMPILER_GENERATED,
    REFERENCE_STALE,
    BUDGET_REJECTED,
    /** No class in the workspace or its libraries has a name that a predicate uses; correct the qualified name. */
    PREDICATE_CLASS_ABSENT,
    /** A predicate names a type alias, or a Java class that Kotlin renames; use the name that the compiler gives. */
    PREDICATE_CLASS_NOT_CANONICAL,
    /** The indexes cannot say whether a class that a predicate names exists, so an empty answer would prove nothing. */
    PREDICATE_CLASS_UNPROVEN,
    TEXT_MATCH_LIMIT_EXCEEDED,
    /** The first relation-bearing stage received no input symbol, so no relation absence was examined. */
    RELATION_SEED_EMPTY,
    INTERNAL_CONTRACT_VIOLATION,
}
