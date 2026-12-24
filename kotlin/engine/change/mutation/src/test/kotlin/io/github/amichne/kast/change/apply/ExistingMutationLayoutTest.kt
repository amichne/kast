package io.github.amichne.kast.change.apply

import io.github.amichne.kast.change.contract.LiveAddDeclarationPlanCodec
import io.github.amichne.kast.change.contract.LiveChangePlan
import io.github.amichne.kast.change.contract.LiveReplaceBodyPlanCodec
import io.github.amichne.kast.change.contract.SourceTextMutation
import io.github.amichne.kast.kernel.Refinement
import java.security.MessageDigest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

/** Both checked-in plans target the function that ends at offset 32 of [SOURCE]. */
class ExistingMutationLayoutTest {
    private val appendPlan =
        LiveAddDeclarationPlanCodec.decode(resource("/live-add-declaration-plan-v2.json")).refined()
    private val append = appendPlan.mutation()
    private val replace =
        LiveReplaceBodyPlanCodec.decode(resource("/live-replace-body-plan-v1.json")).refined().mutation()

    @Test
    fun `a replacement and an insert use original offsets in either order and preserve caller order`() {
        val output = "package sample\nfun service() { return 2 }\n\nfun added() = 1\n// unchanged ✏️ and 𐐀\n"
        val hash = MessageDigest.getInstance("SHA-256").digest(output.toByteArray()).toHexString()
        for (mutations in listOf(listOf(replace, append), listOf(append, replace))) {
            val derived = derive("$SOURCE// unchanged ✏️ and 𐐀\n", mutations).refined()
            assertEquals(output, derived.text)
            assertEquals(hash, derived.content.value)
            assertEquals(mutations, derived.mutations)
        }
    }

    @Test
    fun `a plan names the place that holds the added declaration after the write`() {
        val written = derive(SOURCE, listOf(append)).refined().text
        val place = appendPlan.addedText
        assertEquals("fun added() = 1", written.substring(place.startInclusive, place.endExclusive))
    }

    @Test
    fun `an empty set is rejected before overlaps then bounds then mismatched text`() {
        val truncated = "package sample"
        assertEquals(Refinement.Rejected(MutationAdmissionFailure.EMPTY_MUTATION_SET), derive(truncated, emptyList()))
        for (mutations in listOf(listOf(replace, replace), listOf(append, append))) {
            assertEquals(
                Refinement.Rejected(MutationAdmissionFailure.MUTATION_OVERLAP),
                derive(truncated, mutations),
            )
        }
        assertEquals(
            Refinement.Rejected(MutationAdmissionFailure.MUTATION_OUT_OF_BOUNDS),
            derive(truncated, listOf(replace)),
        )
        assertEquals(
            Refinement.Rejected(MutationAdmissionFailure.MUTATION_PREIMAGE_MISMATCH),
            derive(SOURCE.replace("service() { }", "service() {;}"), listOf(replace)),
        )
    }

    private fun derive(text: String, mutations: List<SourceTextMutation>) =
        DerivedMutationPostimage.derive(
            ObservedMutationSource.capture(appendPlan.target.file, text.toByteArray(), SourceWriteAccess.Writable)
                .refined(),
            mutations,
        )

    private fun resource(name: String): String = checkNotNull(javaClass.getResource(name)).readText().trim()

    private fun LiveChangePlan.mutation(): SourceTextMutation = writes.entries.single().mutations.single()

    private fun <T, F> Refinement<T, F>.refined(): T = assertInstanceOf<Refinement.Refined<T>>(this).value

    private companion object {
        const val SOURCE = "package sample\nfun service() { }\n"
    }
}
