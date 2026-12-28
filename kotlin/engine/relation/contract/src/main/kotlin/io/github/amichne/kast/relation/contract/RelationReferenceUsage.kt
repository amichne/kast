package io.github.amichne.kast.relation.contract

/** What a source occurrence does with its target. [RelationReferenceContext] says where the occurrence stands. */
enum class RelationReferenceUsage {
    /**
     * The occurrence calls the target function, constructor or Java method. An operator, a loop, a delegate and a
     * property name that calls a Java accessor are calls too.
     */
    CALL,
    /** A KDoc or Javadoc link: no code runs it. */
    DOCUMENTATION,
    /** The code names the target and does not call it, as an import, a type, a label or a callable reference does. */
    MENTION,
}
