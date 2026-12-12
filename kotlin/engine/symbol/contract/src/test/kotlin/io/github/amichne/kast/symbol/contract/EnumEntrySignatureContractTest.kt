package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class EnumEntrySignatureContractTest {
    @Test
    fun `an enum entry signature restores canonically and differs from a same-named class`() {
        val entry = CanonicalCompilerSignature.enumEntry("sample.Mode.ACTIVE").refined()
        val type = CanonicalCompilerSignature.classLike("sample.Mode.ACTIVE").refined()
        assertEquals(
            entry,
            CanonicalCompilerSignature.restoreCanonicalEncoding(entry.canonicalEncoding().value).refined(),
        )
        assertNotEquals(entry.canonicalEncoding(), type.canonicalEncoding())
        assertNotEquals(
            CompilerSymbolIdentity.fromCanonicalSignature(entry),
            CompilerSymbolIdentity.fromCanonicalSignature(type),
        )
        assertEquals(
            CanonicalCompilerSignatureFailure.INVALID_QUALIFIED_IDENTITY,
            CanonicalCompilerSignature.enumEntry(" \n ").rejected(),
        )
    }

    private fun <Strong, Failure> Refinement<Strong, Failure>.refined(): Strong =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Expected refinement but was rejected: $failure")
        }

    private fun <Strong, Failure> Refinement<Strong, Failure>.rejected(): Failure =
        when (this) {
            is Refinement.Refined -> error("Expected rejection but was refined: $value")
            is Refinement.Rejected -> failure
        }
}
