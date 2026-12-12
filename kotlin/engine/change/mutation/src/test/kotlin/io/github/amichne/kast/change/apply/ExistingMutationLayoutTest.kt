package io.github.amichne.kast.change.apply

import io.github.amichne.kast.change.contract.ChangePlan
import io.github.amichne.kast.kernel.Refinement
import java.security.MessageDigest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ExistingMutationLayoutTest {
    private val fixture = ApplyTestFixture()
    private val append = fixture.plan.mutation()
    private val rename = fixture.renamePlan().mutation()
    private val replace = fixture.replaceDeclarationPlan().mutation()

    @Test
    fun `replacements and inserts use original offsets in either order and preserve caller order`() {
        val original = fixture.sourceText + "// unchanged ✏️ and 𐐀\n"
        for ((edit, expected) in listOf(rename to "renamedService(): Int = 0", replace to "service(): Int = 1")) {
            val output = "package sample\n\nfun $expected\n\nfun added(): Int = 1\n// unchanged ✏️ and 𐐀\n"
            val hash = MessageDigest.getInstance("SHA-256").digest(output.toByteArray()).toHexString()
            for (mutations in listOf(listOf(edit, append), listOf(append, edit))) {
                val derived = DerivedMutationPostimage.derive(fixture.observed(original), mutations).refined()
                assertEquals(output, derived.text)
                assertEquals(hash, derived.content.value)
                assertEquals(mutations, derived.mutations)
            }
        }
    }

    @Test
    fun `mixed mutation kinds are rejected before overlaps then bounds then mismatched text`() {
        val truncated = fixture.observed("package sample")
        val mixed = listOf(rename, rename, fixture.addFilePlan().mutation())
        assertEquals(
            Refinement.Rejected(MutationAdmissionFailure.MUTATION_KIND_MISMATCH),
            DerivedMutationPostimage.derive(truncated, mixed),
        )
        for (mutations in listOf(listOf(rename, replace), listOf(append, append))) {
            assertEquals(
                Refinement.Rejected(MutationAdmissionFailure.MUTATION_OVERLAP),
                DerivedMutationPostimage.derive(truncated, mutations),
            )
        }
        assertEquals(
            Refinement.Rejected(MutationAdmissionFailure.MUTATION_OUT_OF_BOUNDS),
            DerivedMutationPostimage.derive(truncated, listOf(rename)),
        )
        val changed = fixture.observed(fixture.sourceText.replace("service", "another"))
        assertEquals(
            Refinement.Rejected(MutationAdmissionFailure.MUTATION_PREIMAGE_MISMATCH),
            DerivedMutationPostimage.derive(changed, listOf(rename)),
        )
    }

    @Test
    fun `a long rename with reversed edits preserves every untouched character`() {
        val many = ApplyTestFixture(additionalCalls = 128)
        val edits = many.renamePlan().writes.entries.single().mutations.reversed()
        val expected = many.sourceText.replace("service", "renamedService")
        assertEquals(129, edits.size)
        val derived = DerivedMutationPostimage.derive(many.observed(), edits).refined()
        assertEquals(expected, derived.text)
        assertEquals(edits, derived.mutations)
    }

    private fun ChangePlan.mutation() = writes.entries.single().mutations.single()
}
