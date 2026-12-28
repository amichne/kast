package io.github.amichne.kast.change.contract.replacement

/** The reason that a use of the old function stays. */
enum class ResidueReason {
    /** The use does not meet a condition of the recipe. */
    PRECONDITION_FALSE,
    /** Kast cannot show whether the use meets each condition of the recipe. */
    PRECONDITION_UNKNOWN,
    /** The new text has another meaning at this place, or the source loses a part that the recipe does not name. */
    CONFLICT,
    /** A tool writes the file, so a change in it does not last. */
    GENERATED_SOURCE,
    /** The compiler reads the changed file, and the result is not the one that the recipe promises. */
    POSTCONDITION_FAILED,
    /** A person accepts the call until a date, so the recipe does not decide it. */
    WAIVED,
}

/** The one cause behind the [reason] of a use that stays. */
enum class ResidueDetail(val reason: ResidueReason) {
    /** The function is used as a value, as in `::old`, so no call exists. */
    CALLABLE_REFERENCE(ResidueReason.PRECONDITION_FALSE),
    /** Java source calls the function. The recipe writes Kotlin. */
    JAVA_SOURCE(ResidueReason.PRECONDITION_FALSE),
    ARGUMENT_NOT_NULL_LITERAL(ResidueReason.PRECONDITION_FALSE),
    /** The call writes type arguments, and the recipe says nothing about them. */
    TYPE_ARGUMENTS(ResidueReason.PRECONDITION_FALSE),
    /** Named arguments give the call another order of evaluation than the new call has. */
    EVALUATION_ORDER(ResidueReason.PRECONDITION_FALSE),
    /** The call uses the default value of a parameter that the recipe reads. */
    ARGUMENT_OMITTED(ResidueReason.PRECONDITION_UNKNOWN),
    /** The compiler does not resolve the call, or it does not map an argument to a parameter. */
    CALL_UNRESOLVED(ResidueReason.PRECONDITION_UNKNOWN),
    /** The use is neither a call nor another form that Kast knows. */
    USE_NOT_RECOGNIZED(ResidueReason.PRECONDITION_UNKNOWN),
    /** The imported model does not say whether a tool writes the file. */
    SOURCE_ROOT_UNKNOWN(ResidueReason.PRECONDITION_UNKNOWN),
    /** At this place the name of the new function or constructor selects another declaration, also when qualified. */
    NAME_CAPTURED(ResidueReason.CONFLICT),
    /** The call holds a comment outside the arguments that stay. */
    COMMENT_LOST(ResidueReason.CONFLICT),
    /**
     * The new function or the class of a constructor in the recipe holds the call, so the new call could call itself.
     */
    INSIDE_REPLACEMENT(ResidueReason.CONFLICT),
    GENERATED_SOURCE_ROOT(ResidueReason.GENERATED_SOURCE),
    /** The compiler does not resolve the new call. */
    REPLACEMENT_UNRESOLVED(ResidueReason.POSTCONDITION_FAILED),
    /** The compiler does not show that the new call has the type of the old call. */
    RESULT_TYPE_DIFFERS(ResidueReason.POSTCONDITION_FAILED),
    /** The compiler does not show that each argument keeps its type. */
    ARGUMENT_TYPE_DIFFERS(ResidueReason.POSTCONDITION_FAILED),
    /** The change gives the file a new compiler error in or near the call. */
    COMPILER_ERROR(ResidueReason.POSTCONDITION_FAILED),
    /** The change moves a name in or near the call to another declaration. */
    BINDING_MOVED(ResidueReason.POSTCONDITION_FAILED),
    /** The change gives an expression or a declaration near the call another type. */
    NEARBY_TYPE_DIFFERS(ResidueReason.POSTCONDITION_FAILED),
    /** The changes of the file did not reach a combination that passes each check. */
    NOT_SETTLED(ResidueReason.POSTCONDITION_FAILED),
    /** A waiver in the baseline of a rule accepts the call. */
    RULE_WAIVER(ResidueReason.WAIVED),
}
