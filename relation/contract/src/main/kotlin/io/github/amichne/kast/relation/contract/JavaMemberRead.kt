package io.github.amichne.kast.relation.contract

/** Whether the code can store a different value in a Java field after construction. */
enum class JavaFieldMutability {
    FINAL,
    REASSIGNABLE,
}

/** Whether a call runs the body that the compiler selected. */
enum class JavaDispatch {
    /** The method is final or private, or its class is final: the selected body runs. */
    DIRECT,

    /** A subclass can override the method, so another body can run. */
    OVERRIDABLE,
}

/** What the declared body of a Java accessor proves about its result. */
enum class JavaAccessorBody {
    /** `return field;` or `return this.field;` for a final instance field of the accessor's own class. */
    FINAL_FIELD_RETURN,

    /** The same return of an instance field that can be reassigned. */
    REASSIGNABLE_FIELD_RETURN,

    /** Any other body. */
    OTHER,
}

/**
 * Compiler facts about one Kotlin read through a Java member on the traced value, taken at the native boundary. K2
 * resolved each of them: none is an unresolved reference.
 */
sealed interface JavaMemberAccess {
    /** The member has no source body in the workspace. */
    data object Compiled : JavaMemberAccess

    /** A Java instance field, read with property syntax. */
    data class Field(val mutability: JavaFieldMutability) : JavaMemberAccess

    /** A Java instance method without parameters, called by name or through Kotlin property syntax. */
    data class Accessor(val body: JavaAccessorBody, val dispatch: JavaDispatch) : JavaMemberAccess

    /** Any other Java instance method called on the value, including a setter. */
    data object Method : JavaMemberAccess
}

sealed interface JavaMemberReadDecision {
    /** The member's result is the named field of the receiver. */
    data object ReadField : JavaMemberReadDecision

    /** The path stops at the member for this resolved reason. */
    data class Stop(val cause: ValueFlowUnsupportedCause) : JavaMemberReadDecision
}

/**
 * A Kotlin-only flow stops at every Java source member with [ValueFlowUnsupportedCause.JAVA_BOUNDARY]. The Java flow
 * reads a final field directly, and through an accessor only when its body returns that field and no override can
 * replace it.
 */
fun JavaMemberAccess.readDecision(semantics: ValueFlowSemantics): JavaMemberReadDecision =
    when (this) {
        JavaMemberAccess.Compiled -> stop(ValueFlowUnsupportedCause.EXTERNAL_CALL)
        else ->
            when (semantics) {
                ValueFlowSemantics.KOTLIN_FORWARD_V1 -> stop(ValueFlowUnsupportedCause.JAVA_BOUNDARY)
                ValueFlowSemantics.KOTLIN_JAVA_FORWARD_V2 -> javaFlowDecision()
            }
    }

private fun JavaMemberAccess.javaFlowDecision(): JavaMemberReadDecision =
    when (this) {
        JavaMemberAccess.Compiled -> stop(ValueFlowUnsupportedCause.EXTERNAL_CALL)
        is JavaMemberAccess.Field ->
            when (mutability) {
                JavaFieldMutability.FINAL -> JavaMemberReadDecision.ReadField
                JavaFieldMutability.REASSIGNABLE -> stop(ValueFlowUnsupportedCause.UNSUPPORTED_PROPERTY)
            }
        is JavaMemberAccess.Accessor ->
            when (body) {
                JavaAccessorBody.OTHER -> stop(ValueFlowUnsupportedCause.UNMODELED_CALL)
                JavaAccessorBody.REASSIGNABLE_FIELD_RETURN -> stop(ValueFlowUnsupportedCause.UNSUPPORTED_PROPERTY)
                JavaAccessorBody.FINAL_FIELD_RETURN ->
                    when (dispatch) {
                        JavaDispatch.DIRECT -> JavaMemberReadDecision.ReadField
                        JavaDispatch.OVERRIDABLE -> stop(ValueFlowUnsupportedCause.UNPROVEN_DISPATCH)
                    }
            }
        JavaMemberAccess.Method -> stop(ValueFlowUnsupportedCause.UNMODELED_CALL)
    }

private fun stop(cause: ValueFlowUnsupportedCause) = JavaMemberReadDecision.Stop(cause)
