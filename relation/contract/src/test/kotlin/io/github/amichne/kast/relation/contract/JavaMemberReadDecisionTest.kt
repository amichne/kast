package io.github.amichne.kast.relation.contract

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class JavaMemberReadDecisionTest {
    @Test
    fun `a Kotlin-only flow stops at every resolved Java source member with the Java boundary`() {
        val members =
            listOf(
                JavaMemberAccess.Field(JavaFieldMutability.FINAL),
                JavaMemberAccess.Accessor(JavaAccessorBody.FINAL_FIELD_RETURN, JavaDispatch.DIRECT),
                JavaMemberAccess.Accessor(JavaAccessorBody.OTHER, JavaDispatch.OVERRIDABLE),
                JavaMemberAccess.Method,
            )
        for (member in members) {
            assertEquals(
                JavaMemberReadDecision.Stop(ValueFlowUnsupportedCause.JAVA_BOUNDARY),
                member.readDecision(ValueFlowSemantics.KOTLIN_FORWARD_V1),
                member.toString(),
            )
        }
    }

    @Test
    fun `the Java flow reads the field of a final field and of a direct accessor that returns a final field`() {
        for (member in
            listOf(
                JavaMemberAccess.Field(JavaFieldMutability.FINAL),
                JavaMemberAccess.Accessor(JavaAccessorBody.FINAL_FIELD_RETURN, JavaDispatch.DIRECT),
            )) {
            assertEquals(
                JavaMemberReadDecision.ReadField,
                member.readDecision(ValueFlowSemantics.KOTLIN_JAVA_FORWARD_V2),
            )
        }
    }

    @Test
    fun `the Java flow names why it cannot read through any other member`() {
        val expected =
            mapOf(
                JavaMemberAccess.Field(JavaFieldMutability.REASSIGNABLE) to
                    ValueFlowUnsupportedCause.UNSUPPORTED_PROPERTY,
                JavaMemberAccess.Accessor(JavaAccessorBody.REASSIGNABLE_FIELD_RETURN, JavaDispatch.DIRECT) to
                    ValueFlowUnsupportedCause.UNSUPPORTED_PROPERTY,
                JavaMemberAccess.Accessor(JavaAccessorBody.FINAL_FIELD_RETURN, JavaDispatch.OVERRIDABLE) to
                    ValueFlowUnsupportedCause.UNPROVEN_DISPATCH,
                JavaMemberAccess.Accessor(JavaAccessorBody.OTHER, JavaDispatch.DIRECT) to
                    ValueFlowUnsupportedCause.UNMODELED_CALL,
                JavaMemberAccess.Method to ValueFlowUnsupportedCause.UNMODELED_CALL,
            )
        assertEquals(
            expected.mapValues { (_, cause) -> JavaMemberReadDecision.Stop(cause) },
            expected.mapValues { (member, _) -> member.readDecision(ValueFlowSemantics.KOTLIN_JAVA_FORWARD_V2) },
        )
    }

    @Test
    fun `a compiled Java member stays outside the source domain under both flows`() {
        for (semantics in ValueFlowSemantics.entries) {
            assertEquals(
                JavaMemberReadDecision.Stop(ValueFlowUnsupportedCause.EXTERNAL_CALL),
                JavaMemberAccess.Compiled.readDecision(semantics),
            )
        }
    }
}
