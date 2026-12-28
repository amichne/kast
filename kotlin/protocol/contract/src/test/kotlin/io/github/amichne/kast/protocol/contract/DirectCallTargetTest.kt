package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Only a key whose every direct call is a reference can be the target of a proof. */
class DirectCallTargetTest {
    @Test
    fun `a function key is a target and keeps its spelling`() {
        val functions =
            listOf(
                "v1:function:shop.save:(kotlin.String)",
                "v1:function:shop.Order.toString:(kotlin.Int)",
                "v1:function:shop.notToString:()",
                "v1:function:shop.Order.equals:(shop.Order)",
                "v1:function:shop.Order.hashCode:(kotlin.Int)",
            )
        for (raw in functions) {
            val target = (DirectCallTarget.parse(raw) as Refinement.Refined).value
            assertEquals(raw, target.key.value)
        }
    }

    @Test
    fun `each other key names why no proof is possible`() {
        val expected =
            mapOf(
                "v1:function:shop.Order.toString:()" to DirectCallTargetFailure.StringConversion,
                "v1:function:shop.Order.equals:(kotlin.Any?)" to DirectCallTargetFailure.Equality,
                "v1:function:shop.JavaOrder.equals:(kotlin.Any!)" to DirectCallTargetFailure.Equality,
                "v1:function:shop.JavaOrder.equals:(kotlin.Any)" to DirectCallTargetFailure.Equality,
                "v1:function:shop.Order.hashCode:()" to DirectCallTargetFailure.Equality,
                "v1:constructor:shop.Order:()" to DirectCallTargetFailure.Constructor,
                "v1:library:java_method:java.lang.Thread.start:()" to DirectCallTargetFailure.InLibrary,
                "v1:class:shop.Order" to DirectCallTargetFailure.NotAFunction,
                "v1:property:shop.total" to DirectCallTargetFailure.NotAFunction,
                "v1:function:shop.save" to
                    DirectCallTargetFailure.InvalidKey(DeclarationKeyDocumentFailure.INVALID_SIGNATURE),
                "v2:function:shop.save:()" to
                    DirectCallTargetFailure.InvalidKey(DeclarationKeyDocumentFailure.UNSUPPORTED_VERSION),
            )
        for ((raw, failure) in expected) assertEquals(Refinement.Rejected(failure), DirectCallTarget.parse(raw), raw)
    }
}
