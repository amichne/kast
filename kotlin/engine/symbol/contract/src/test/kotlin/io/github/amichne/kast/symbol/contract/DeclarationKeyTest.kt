package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class DeclarationKeyTest {
    @Test
    fun `overloads receivers and contexts have different keys`() {
        assertEquals(
            "v1:function:demo.Order.add:(kotlin/String;kotlin/Int)",
            key(function("kotlin/String", "kotlin/Int")),
        )
        assertEquals("v1:function:demo.Order.add:(kotlin/String)", key(function("kotlin/String")))
        assertEquals("v1:function:demo.Order.add:[kotlin/String]()", key(function(receiver = "kotlin/String")))
        assertEquals(
            "v1:function:demo.Order.add:<1>context[demo/A;demo/B][T](T)",
            key(function("T", receiver = "T", contexts = listOf("demo/A", "demo/B"), typeParameters = 1)),
        )
    }

    @Test
    fun `an extension property states its receiver and no property states its own type`() {
        assertEquals("v1:property:demo.size:[kotlin/String]", key(property("kotlin/String", "kotlin/Int")))
        assertEquals("v1:property:demo.size", key(property(null, "kotlin/Int")))
        assertEquals(key(property(null, "kotlin/Int")), key(property(null, "kotlin/Long")))
    }

    @Test
    fun `a constructor names its class`() {
        val signature = signature("demo.Order.<init>", listOf("kotlin/String"))
        val key = parsed(key(signature, CompilerSymbolKind.CONSTRUCTOR))

        assertEquals("v1:constructor:demo.Order:(kotlin/String)", key.value)
        assertEquals(DeclarationKeySearch.ConstructorOf(parsed("v1:class:demo.Order")), key.search)
    }

    @Test
    fun `a type and an entry of one name have different keys`() {
        val type = key(CanonicalCompilerSignature.classLike("demo.Color.RED").refined(), CompilerSymbolKind.CLASSLIKE)
        val entry = key(CanonicalCompilerSignature.enumEntry("demo.Color.RED").refined(), CompilerSymbolKind.ENUM_ENTRY)

        assertEquals("v1:class:demo.Color.RED", type)
        assertEquals("v1:enum_entry:demo.Color.RED", entry)
        assertEquals(
            "v1:type_alias:demo.Id",
            key(CanonicalCompilerSignature.typeAlias("demo.Id").refined(), CompilerSymbolKind.TYPE_ALIAS),
        )
    }

    @Test
    fun `a local declaration says that it has no key`() {
        val local =
            CanonicalCompilerSignature.localProperty(localAddress(), "kotlin/Int", LocalPropertyMutability.VAL)
                .refined()

        assertEquals(
            DeclarationKeyAvailability.Unavailable(DeclarationKeyAbsence.LOCAL_DECLARATION),
            DeclarationKey.of(CompilerSymbolKind.PROPERTY, local),
        )
    }

    @Test
    fun `the position and the file of a declaration do not change its key`() {
        val first = selector("/workspace/src/Service.kt", 7)
        val moved = selector("/workspace/src/Moved.kt", 90)
        val otherCheckout = selector("/other/src/Service.kt", 7, root = "/other")

        assertNotEquals(CanonicalSymbolId.from(first), CanonicalSymbolId.from(moved))
        assertEquals(DeclarationKey.of(first), DeclarationKey.of(moved))
        assertEquals(DeclarationKey.of(first), DeclarationKey.of(otherCheckout))
    }

    @Test
    fun `every projected key parses to itself`() {
        listOf(
                key(function("suspendkotlinx/coroutines/CoroutineScope.()->T", typeParameters = 1)),
                key(function("kotlin/collections/Map<kotlin/String,kotlin/Int?>")),
                key(property("kotlin/String", "kotlin/Int")),
                key(signature("demo.Test.does a, b (c)", emptyList())),
            )
            .forEach { assertEquals(it, parsed(it).value) }
        assertEquals(
            DeclarationKeySearch.Named("does a, b (c)", CompilerSymbolKind.FUNCTION),
            parsed("v1:function:demo.Test.does a, b (c):()").search,
        )
    }

    @Test
    fun `an alias and a lambda parameter name do not change the key`() {
        val plain = key(function("suspend(kotlin/Int,kotlin/String?)->kotlin/Unit"))

        assertEquals(
            plain,
            key(
                function(
                    "suspend(@R|kotlin/ParameterName|(name=String(index))kotlin/Int,{demo/Id?=}kotlin/String?)" +
                        "->kotlin/Unit"
                )
            ),
        )
        assertEquals(
            key(property("kotlin/String", "kotlin/Int")),
            key(property("{demo/Id=}kotlin/String", "kotlin/Int")),
        )
        assertEquals("v1:function:demo.Order.add:({demo/Id=kotlin/String)", key(function("{demo/Id=kotlin/String")))
    }

    @Test
    fun `parsing names the part that is not a key`() {
        val expected =
            mapOf(
                "" to DeclarationKeyFailure.MALFORMED,
                "demo.Order" to DeclarationKeyFailure.MALFORMED,
                "exact:v5:TMuFexPvd1H0MTll0_TMBA" to DeclarationKeyFailure.UNSUPPORTED_VERSION,
                "v2:class:demo.Order" to DeclarationKeyFailure.UNSUPPORTED_VERSION,
                "v1:interface:demo.Order" to DeclarationKeyFailure.UNKNOWN_KIND,
                "v1:class:" to DeclarationKeyFailure.INVALID_QUALIFIED_NAME,
                "v1:class:demo..Order" to DeclarationKeyFailure.INVALID_QUALIFIED_NAME,
                "v1:class:demo/Order" to DeclarationKeyFailure.INVALID_QUALIFIED_NAME,
                "v1:class:demo.Order:()" to DeclarationKeyFailure.INVALID_SIGNATURE,
                "v1:function:demo.run" to DeclarationKeyFailure.INVALID_SIGNATURE,
                "v1:function:demo.run:" to DeclarationKeyFailure.INVALID_SIGNATURE,
                "v1:function:demo.run:(kotlin/Int;)" to DeclarationKeyFailure.INVALID_SIGNATURE,
                "v1:function:demo.run:<0>()" to DeclarationKeyFailure.INVALID_SIGNATURE,
                "v1:property:demo.size:" to DeclarationKeyFailure.INVALID_SIGNATURE,
                "v1:property:demo.size:()" to DeclarationKeyFailure.INVALID_SIGNATURE,
            )

        assertEquals(
            expected,
            expected.mapValues { (raw, _) -> (DeclarationKey.parse(raw) as Refinement.Rejected).failure },
        )
    }

    private fun function(
        vararg parameters: String,
        receiver: String? = null,
        contexts: List<String> = emptyList(),
        typeParameters: Int = 0,
    ) =
        CanonicalCompilerSignature.function(
                rawQualifiedIdentity = "demo.Order.add",
                rawReceiverType = receiver,
                rawContextReceiverTypes = contexts,
                rawValueParameterTypes = parameters.toList(),
                rawTypeParameterCount = typeParameters,
            )
            .refined()

    private fun signature(name: String, parameters: List<String>) =
        CanonicalCompilerSignature.function(
                rawQualifiedIdentity = name,
                rawReceiverType = null,
                rawContextReceiverTypes = emptyList(),
                rawValueParameterTypes = parameters,
                rawTypeParameterCount = 0,
            )
            .refined()

    private fun property(receiver: String?, type: String) =
        CanonicalCompilerSignature.property(
                rawQualifiedIdentity = "demo.size",
                rawReceiverType = receiver,
                rawContextReceiverTypes = emptyList(),
                rawReturnType = type,
            )
            .refined()

    private fun key(
        signature: CanonicalCompilerSignature,
        kind: CompilerSymbolKind =
            if (signature is CanonicalCompilerSignature.Property) CompilerSymbolKind.PROPERTY
            else CompilerSymbolKind.FUNCTION,
    ): String = (DeclarationKey.of(kind, signature) as DeclarationKeyAvailability.Available).key.value

    private fun localAddress(): LocalDeclarationAddress {
        val owner = CompilerSymbolIdentity.fromCanonicalSignature(signature("demo.Order.add", emptyList()))
        return LocalDeclarationAddress.create(
                file = LocalDeclarationAddress.restoreFile("workspace", "/workspace/src/Service.kt").refined(),
                kind = LocalDeclarationKind.PROPERTY,
                range = ExactDeclarationTextRange.parse(20, 40).refined(),
                ownerIdentity = owner,
                ownerRange = ExactDeclarationTextRange.parse(0, 90).refined(),
                lexicalOwners = emptyList(),
            )
            .refined()
    }

    private fun parsed(raw: String): DeclarationKey = DeclarationKey.parse(raw).refined()

    private fun selector(file: String, start: Int, root: String = "/workspace"): SymbolSelector {
        val selection = selection(Path.of(root), Path.of(file), start)
        return SymbolSelector.issue(selection, evidence(selection, "kotlin/String")).refined()
    }

    private fun <Strong, Failure> Refinement<Strong, Failure>.refined(): Strong =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error(failure.toString())
        }
}
