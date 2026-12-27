package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class LocalClassIdentityTest {
    @Test
    fun `a local class round trips and is a class`() {
        val signature = CanonicalCompilerSignature.localClass(address(LocalDeclarationKind.CLASS), SUPERTYPES).value()
        assertRestored(signature)
        assertEquals(signature, evidence(signature, CompilerSymbolKind.CLASSLIKE).value().signature)
    }

    @Test
    fun `a constructor of a local class round trips and is not a function`() {
        val signature = callable(LocalDeclarationKind.CONSTRUCTOR).value()
        assertRestored(signature)
        assertEquals(signature, evidence(signature, CompilerSymbolKind.CONSTRUCTOR).value().signature)
        assertEquals(
            CompilerGroundedSymbolEvidenceFailure.SIGNATURE_KIND_MISMATCH,
            evidence(signature, CompilerSymbolKind.FUNCTION).failure(),
        )
    }

    @Test
    fun `a local class is apart from an anonymous object with the same place and supertypes`() {
        val named = CanonicalCompilerSignature.localClass(address(LocalDeclarationKind.CLASS), SUPERTYPES).value()
        val anonymous =
            CanonicalCompilerSignature.anonymousObject(address(LocalDeclarationKind.ANONYMOUS_OBJECT), SUPERTYPES)
                .value()
        assertNotEquals(
            CompilerSymbolIdentity.fromCanonicalSignature(named),
            CompilerSymbolIdentity.fromCanonicalSignature(anonymous),
        )
    }

    @Test
    fun `an address of another kind is rejected`() {
        for (rejected in
            listOf(
                CanonicalCompilerSignature.localClass(address(LocalDeclarationKind.CONSTRUCTOR), SUPERTYPES),
                CanonicalCompilerSignature.localClass(address(LocalDeclarationKind.ANONYMOUS_OBJECT), SUPERTYPES),
                CanonicalCompilerSignature.anonymousObject(address(LocalDeclarationKind.CLASS), SUPERTYPES),
                callable(LocalDeclarationKind.CLASS),
            )) {
            assertEquals(CanonicalCompilerSignatureFailure.LOCAL_ADDRESS_KIND_MISMATCH, rejected.failure())
        }
    }

    private fun assertRestored(signature: CanonicalCompilerSignature) =
        assertEquals(
            signature,
            CanonicalCompilerSignature.restoreCanonicalEncoding(signature.canonicalEncoding().value).value(),
        )

    private fun evidence(signature: CanonicalCompilerSignature, kind: CompilerSymbolKind) =
        CompilerGroundedSymbolEvidence.fromBoundary(
            file = FILE,
            rawStartInclusive = 20,
            rawEndExclusive = 30,
            rawName = "Local",
            rawQualifiedIdentity = null,
            kind = kind,
            signature = signature,
        )

    private fun callable(kind: LocalDeclarationKind) =
        CanonicalCompilerSignature.localFunction(
            address = address(kind),
            rawReceiverType = null,
            rawContextReceiverTypes = emptyList(),
            rawValueParameterTypes = listOf("kotlin.Int"),
            rawTypeParameterCount = 0,
            rawReturnType = "outer.Local",
        )

    private fun address(kind: LocalDeclarationKind) =
        LocalDeclarationAddress.create(
                file = FILE,
                kind = kind,
                range = range(20, 30),
                ownerIdentity = CompilerSymbolIdentity.fromCanonicalSignature(OWNER),
                ownerRange = range(0, 100),
                lexicalOwners = listOf(range(10, 90)),
            )
            .value()

    private companion object {
        val SUPERTYPES = listOf("sample.Base")
        val FILE = LocalDeclarationAddress.restoreFile("workspace", "/workspace/Probe.kt").value()
        val OWNER =
            CanonicalCompilerSignature.function(
                    rawQualifiedIdentity = "sample.owner",
                    rawReceiverType = null,
                    rawContextReceiverTypes = emptyList(),
                    rawValueParameterTypes = emptyList(),
                    rawTypeParameterCount = 0,
                )
                .value()

        fun range(start: Int, end: Int) = ExactDeclarationTextRange.parse(start, end).value()

        fun <V, F> Refinement<V, F>.value(): V =
            when (this) {
                is Refinement.Refined -> value
                is Refinement.Rejected -> error("Rejected: $failure")
            }

        fun <V, F> Refinement<V, F>.failure(): F =
            when (this) {
                is Refinement.Refined -> error("Accepted: $value")
                is Refinement.Rejected -> failure
            }
    }
}
