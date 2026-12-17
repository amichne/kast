package io.github.amichne.kast.relation.contract

/** Source context is independent of target identity and declaration ownership. */
enum class RelationReferenceContext {
    IMPORT,
    ALIASED_IMPORT,
    TYPE,
    CODE,
    /** The callable name of a callable reference: the callable is used as a value, not invoked. */
    CALLABLE_REFERENCE,
    /** A label that names the declaration, as in `this@f` or `return@f`: neither a call nor a value. */
    LABEL,
    /**
     * The class name stands for the class's companion, as in `Name.member()` or `Name(...)` through the companion's
     * `invoke`. The occurrence names the class, and the call binds to the companion.
     */
    COMPANION,
    FILE_ANNOTATION,
}
