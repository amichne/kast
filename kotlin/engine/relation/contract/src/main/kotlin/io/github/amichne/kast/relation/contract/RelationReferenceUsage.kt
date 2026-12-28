package io.github.amichne.kast.relation.contract

/** What a source occurrence does with its target. [RelationReferenceContext] says where the occurrence stands. */
enum class RelationReferenceUsage {
    /**
     * The occurrence calls the target function, constructor or Java method. An operator, a loop, a delegate and a
     * property name that calls a Java accessor are calls too.
     */
    CALL,
    /**
     * A callable reference such as `::f` passes the target as a value. Whoever holds the value can call the target, and
     * an inline function such as `map` calls it at this place.
     */
    FUNCTION_VALUE,
    /** A KDoc or Javadoc link: no code runs it. */
    DOCUMENTATION,
    /** The code names the target and does not run it, as an import, a type, a label or an annotation does. */
    MENTION,
}
