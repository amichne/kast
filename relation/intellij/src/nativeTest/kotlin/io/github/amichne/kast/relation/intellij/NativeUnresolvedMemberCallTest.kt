package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationOmissionMeasurement
import io.github.amichne.kast.relation.contract.RelationRemediation
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

/** An unresolved receiver keeps a plausible member call open without creating a reference or a caller. */
class NativeUnresolvedMemberCallTest : NativeReferenceFixtureTest() {
    override val fixtureSdkName = "unresolved-member-call-jdk"

    override fun runInDispatchThread() = false

    fun testMissingHolderQualifiesBothReadsAtTheUnresolvedSelector() {
        val fixture = fixture(READ)
        for (meaning in MEANINGS) {
            val batch = fixture.qualified(meaning)
            assertTrue(batch.facts.isEmpty())
            assertTrue(batch.referenceOccurrences.isEmpty())
        }
    }

    fun testAddingHolderProvesTheExactCall() {
        val fixture = fixture(READ + "interface Holder<T> { fun get(): T }\n")
        val references = fixture.complete(RelationMeaning.References)
        assertEquals(READ.indexOf("isAlive"), references.referenceOccurrences.single().occurrence.range.startInclusive)
        val callers = fixture.complete(RelationMeaning.Callers)
        assertEquals("read", callers.facts.single().source.name.value)
    }

    fun testAnUnresolvedSelectorKeepsTheIndependentConfirmedUse() {
        val source = READ + "fun healthy(server: Server) = server.isAlive()\n"
        val fixture = fixture(source)
        val references = fixture.qualified(RelationMeaning.References)
        assertEquals(
            source.lastIndexOf("isAlive"),
            references.referenceOccurrences.single().occurrence.range.startInclusive,
        )
        val callers = fixture.qualified(RelationMeaning.Callers)
        assertEquals("healthy", callers.facts.single().source.name.value)
    }

    fun testAnUnusedMemberStaysCompleteBesideTheMissingHolder() {
        fixture(READ, "unused").assertEmptyReads()
    }

    fun testTheUnresolvedCallOutsideTheDestinationDoesNotQualifyTheAnswer() {
        val fixture = fixture(READ)
        lateinit var selected: NativeReferenceFixture
        ApplicationManager.getApplication().invokeAndWait { selected = fixture.targetFileOnly() }
        selected.assertEmptyReads()
    }

    fun testAnUnrelatedReceiverWrongArityAndPlainTextAreNotCandidates() {
        val fixture =
            fixture(
                """
                package demo
                class Other { fun isAlive() = true }
                fun other(other: Other) = other.isAlive()
                fun unrelated(other: String) = other.isAlive()
                fun wrong(box: Missing) = box.isAlive(1)
                fun different(box: Missing) = box.unrelated()
                val text = "box.isAlive()"
                // box.isAlive()
                """
                    .trimIndent()
            )
        fixture.assertEmptyReads()
    }

    private fun NativeReferenceFixture.assertEmptyReads() {
        for (meaning in MEANINGS) {
            val batch = complete(meaning)
            assertTrue(batch.facts.isEmpty())
            assertTrue(batch.referenceOccurrences.isEmpty())
        }
    }

    private fun NativeReferenceFixture.complete(meaning: RelationMeaning): RelationBatch {
        val result = runBlocking { read(meaning) }
        assertTrue("Expected a complete $meaning read, received $result", result is RelationCompilation.Complete)
        val batch = (result as RelationCompilation.Complete).batch
        assertTrue(batch.omissions.isEmpty())
        return batch
    }

    private fun NativeReferenceFixture.qualified(meaning: RelationMeaning): RelationBatch {
        val result = runBlocking { read(meaning) }
        assertTrue("Expected a qualified $meaning read, received $result", result is RelationCompilation.Qualified)
        val qualified = result as RelationCompilation.Qualified
        assertEquals(setOf(RelationLimitation.UNRESOLVED_TARGET), qualified.coverage.limitations)
        val omission = qualified.batch.omissions.single()
        assertEquals(RelationLimitation.UNRESOLVED_TARGET, omission.reason)
        assertEquals(RelationRemediation.RESOLVE_SOURCE_ERRORS, omission.remediation)
        assertEquals(1L, (omission.measurement as RelationOmissionMeasurement.ObservedOnPage).items.value)
        val range = omission.samples.locations.single().range
        assertEquals(READ.indexOf("isAlive"), range.startInclusive)
        assertEquals(range.startInclusive + "isAlive".length, range.endExclusive)
        return qualified.batch
    }

    private fun fixture(caller: String, member: String = "isAlive"): NativeReferenceFixture {
        lateinit var fixture: NativeReferenceFixture
        ApplicationManager.getApplication().invokeAndWait {
            fixture =
                prepareReferenceFixture(SERVER, caller) { file ->
                    file.collectDescendantsOfType<KtNamedFunction>().single { it.name == member }
                }
        }
        return fixture
    }
}

private val MEANINGS = listOf(RelationMeaning.References, RelationMeaning.Callers)
private const val SERVER = "package demo\nclass Server { fun isAlive() = true; fun unused() = false }\n"
private const val READ = "package demo\nfun read(box: Holder<Server>) = box.get().isAlive()\n"
