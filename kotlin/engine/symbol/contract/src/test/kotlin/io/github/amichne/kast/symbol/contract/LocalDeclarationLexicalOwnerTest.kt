package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The lexical owners of a local declaration address, apart from its compiler owner. */
class LocalDeclarationLexicalOwnerTest {
    @Test
    fun `a lexical owner may share the declaration range but the compiler owner and an outer scope may not`() {
        val file = LocalDeclarationAddress.restoreFile("workspace", "/workspace/Sole.kt").value()
        val signature = CanonicalCompilerSignature.function("sample.owner", null, emptyList(), emptyList(), 0).value()
        val owner = CompilerSymbolIdentity.fromCanonicalSignature(signature)
        fun create(ownerRange: ExactDeclarationTextRange, owners: List<ExactDeclarationTextRange>) =
            LocalDeclarationAddress.create(
                file,
                LocalDeclarationKind.PROPERTY,
                range(20, 30),
                owner,
                ownerRange,
                owners,
            )

        // `scope { val item = 1 }`: the lambda body holds only the declaration, so both have one range.
        val sole = create(range(0, 100), listOf(range(10, 90), range(20, 30))).value()
        val local = CanonicalCompilerSignature.localProperty(sole, "kotlin.Int", LocalPropertyMutability.VAL).value()

        assertEquals(listOf(range(10, 90), range(20, 30)), sole.lexicalOwners)
        assertEquals(
            local,
            CanonicalCompilerSignature.restoreCanonicalEncoding(local.canonicalEncoding().value).value(),
        )
        assertEquals(
            Refinement.Rejected(LocalDeclarationAddressFailure.INVALID_OWNER_RANGE),
            create(range(20, 30), emptyList()),
        )
        assertEquals(
            Refinement.Rejected(LocalDeclarationAddressFailure.INVALID_LEXICAL_OWNER),
            create(range(0, 100), listOf(range(20, 30), range(20, 30))),
        )
    }

    private fun range(start: Int, end: Int) = ExactDeclarationTextRange.parse(start, end).value()

    private fun <V, F> Refinement<V, F>.value(): V =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Rejected: $failure")
        }
}
