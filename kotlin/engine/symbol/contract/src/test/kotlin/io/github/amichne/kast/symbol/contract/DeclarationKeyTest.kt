package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class DeclarationKeyTest {
    @Test
    fun `a callable states its overload`() {
        assertEquals("v1:function:sample.Service.call:(kotlin.String)", key(selector()))
        assertEquals("v1:function:sample.Service.call:(T)", key(selector(overload = overload("(T)"))))
    }

    @Test
    fun `the position and the file of a declaration do not change its key`() {
        val moved = selector(file = "/workspace/src/Moved.kt", start = 90)
        val otherCheckout = selector(file = "/other/src/Service.kt", root = "/other")

        assertNotEquals(CanonicalSymbolId.from(selector()), CanonicalSymbolId.from(moved))
        assertEquals(key(selector()), key(moved))
        assertEquals(key(selector()), key(otherCheckout))
    }

    @Test
    fun `a declaration without a stated overload has no key`() {
        assertEquals(
            DeclarationKeyAvailability.Unavailable(DeclarationKeyAbsence.UNSUPPORTED_SIGNATURE),
            DeclarationKey.of(
                selector(overload = DeclarationOverload.Unstated),
                WorkspaceSourceRootProvenance.AUTHORED,
            ),
        )
    }

    @Test
    fun `only authored source has a key`() {
        for (root in
            listOf(WorkspaceSourceRootProvenance.GENERATED, WorkspaceSourceRootProvenance.UNKNOWN)) assertEquals(
            DeclarationKeyAvailability.Unavailable(DeclarationKeyAbsence.NOT_AUTHORED_SOURCE),
            DeclarationKey.of(selector(), root),
        )
    }

    @Test
    fun `the overload is part of the selector proof`() {
        val first = selector()
        val twin = selector(overload = overload("(vararg kotlin.String)"))

        assertEquals(CanonicalSymbolId.from(first), CanonicalSymbolId.from(twin))
        assertNotEquals(first.fingerprint, twin.fingerprint)
    }

    @Test
    fun `a key states where a search for its declaration starts`() {
        assertEquals(
            DeclarationKeySearch.Named("does a, b (c)", CompilerSymbolKind.FUNCTION),
            parsed("v1:function:demo.Test.does a, b (c):()").search,
        )
        assertEquals(
            DeclarationKeySearch.ConstructorOf(parsed("v1:class:demo.Order")),
            parsed("v1:constructor:demo.Order:(kotlin.String)").search,
        )
    }

    @Test
    fun `each kind of key parses to itself`() {
        listOf(
                "v1:class:demo.Color.RED",
                "v1:enum_entry:demo.Color.RED",
                "v1:type_alias:demo.Id",
                "v1:property:demo.size",
                "v1:property:demo.size:[kotlin.String]",
                "v1:property:demo.size::kotlin.Int",
                "v1:function:demo.total:():kotlin.Int",
                "v1:constructor:demo.Order:()",
            )
            .forEach { assertEquals(it, parsed(it).value) }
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
                "v1:function:demo.run:(kotlin.Int,)" to DeclarationKeyFailure.INVALID_SIGNATURE,
                "v1:property:demo.size:" to DeclarationKeyFailure.INVALID_SIGNATURE,
                "v1:property:demo.size:()" to DeclarationKeyFailure.INVALID_SIGNATURE,
            )

        assertEquals(
            expected,
            expected.mapValues { (raw, _) -> (DeclarationKey.parse(raw) as Refinement.Rejected).failure },
        )
    }

    private fun key(selector: SymbolSelector): String =
        (DeclarationKey.of(selector, WorkspaceSourceRootProvenance.AUTHORED) as DeclarationKeyAvailability.Available)
            .key
            .value

    private fun parsed(raw: String): DeclarationKey = DeclarationKey.parse(raw).refined()

    private fun overload(text: String): DeclarationOverload =
        DeclarationOverload.restore(CompilerSymbolKind.FUNCTION, text).refined()

    private fun selector(
        file: String = "/workspace/src/Service.kt",
        start: Int = 7,
        root: String = "/workspace",
        overload: DeclarationOverload = overload("(kotlin.String)"),
    ): SymbolSelector {
        val selection = selection(Path.of(root), Path.of(file), start)
        val evidence = evidence(selection, parameterType = "kotlin/String", overload = overload)
        return SymbolSelector.issue(selection, evidence).refined()
    }

    private fun <Strong, Failure> Refinement<Strong, Failure>.refined(): Strong =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error(failure.toString())
        }
}
