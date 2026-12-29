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
                "v1:library:java_method:java.lang.Thread.start:()",
                "v1:library:java_method:java.util.ArrayList.add:(java.lang.Object)",
                "v1:library:function:kotlin.io.println:(kotlin.Any?)",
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
                "v1:library:java_method:java.nio.file.Path.equals:(java.lang.Object)" to
                    DirectCallTargetFailure.Equality,
                "v1:library:java_method:java.nio.file.Path.toString:()" to DirectCallTargetFailure.StringConversion,
                "v1:library:java_method:java.util.List.add:(java.lang.Object)" to DirectCallTargetFailure.MappedType,
                "v1:library:function:kotlin.collections.MutableList.add:(E)" to DirectCallTargetFailure.MappedType,
                "v1:library:function:kotlin.jvm.functions.Function1.invoke:(P1)" to DirectCallTargetFailure.MappedType,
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
