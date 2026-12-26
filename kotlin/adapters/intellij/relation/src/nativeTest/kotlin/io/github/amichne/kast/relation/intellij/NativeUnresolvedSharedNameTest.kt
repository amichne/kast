package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

/**
 * An override of a universal member, such as `toString`, or a shared name, such as `map`, can be the target of any call
 * whose receiver K2 cannot type. The subject's own file has no such call, so a read scoped to that file is complete. A
 * read of the whole workspace finds the call, and the omission names its location.
 */
class NativeUnresolvedSharedNameTest : NativeReferenceFixtureTest() {
    override val fixtureSdkName = "unresolved-shared-name-jdk"

    override fun runInDispatchThread() = false

    fun testAnUnscopedToStringNamesTheUnresolvedCall() {
        assertUnresolvedCallNamed("toString", "fun shout(box: Holder<Status>) = box.get().toString()\n")
    }

    fun testAnUnscopedMapNamesTheUnresolvedCall() {
        assertUnresolvedCallNamed("map", "fun shout(box: Holder<Spec>) = box.get().map { it }\n")
    }

    /** Calls on receivers that K2 types as another class are decided, so they add no omission. */
    fun testTypedCallsOfToStringAreDecided() {
        assertTypedCallsDecided("toString")
    }

    fun testTypedCallsOfMapAreDecided() {
        assertTypedCallsDecided("map")
    }

    private fun assertTypedCallsDecided(member: String) {
        val fixture = fixture(CALLER, member)
        assertEquals(listOf("show"), fixture.complete(RelationMeaning.Callers).facts.map { it.source.name.value })
        val references = fixture.complete(RelationMeaning.References).referenceOccurrences
        assertEquals(listOf(CALLER.indexOf(".$member") + 1), references.map { it.occurrence.range.startInclusive })
    }

    private fun assertUnresolvedCallNamed(member: String, unresolved: String) {
        val caller = CALLER + unresolved
        val fixture = fixture(caller, member)
        val callers = fixture.qualifiedAt(RelationMeaning.Callers, caller.lastIndexOf(member), member.length)
        assertEquals(listOf("show"), callers.facts.map { it.source.name.value })
        val references = fixture.qualifiedAt(RelationMeaning.References, caller.lastIndexOf(member), member.length)
        assertEquals(
            listOf(caller.indexOf(".$member") + 1),
            references.referenceOccurrences.map { it.occurrence.range.startInclusive },
        )
        lateinit var scoped: NativeReferenceFixture
        ApplicationManager.getApplication().invokeAndWait { scoped = fixture.targetFileOnly() }
        for (meaning in listOf(RelationMeaning.Callers, RelationMeaning.References)) {
            val _ = scoped.complete(meaning)
        }
    }

    private fun NativeReferenceFixture.complete(meaning: RelationMeaning): RelationBatch {
        val result = runBlocking { read(meaning) }
        assertTrue("Expected a complete $meaning read, received $result", result is RelationCompilation.Complete)
        return (result as RelationCompilation.Complete).batch
    }

    private fun NativeReferenceFixture.qualifiedAt(meaning: RelationMeaning, offset: Int, length: Int): RelationBatch {
        val result = runBlocking { read(meaning) }
        assertTrue("Expected a qualified $meaning read, received $result", result is RelationCompilation.Qualified)
        val qualified = result as RelationCompilation.Qualified
        assertEquals(setOf(RelationLimitation.UNRESOLVED_TARGET), qualified.coverage.limitations)
        val omission = qualified.batch.omissions.single()
        assertEquals(RelationLimitation.UNRESOLVED_TARGET, omission.reason)
        val location = omission.samples.locations.single()
        assertTrue(location.file.stableValue, location.file.stableValue.endsWith("src/Caller.kt"))
        assertEquals(offset to offset + length, location.range.startInclusive to location.range.endExclusive)
        return qualified.batch
    }

    private fun fixture(caller: String, member: String): NativeReferenceFixture {
        lateinit var fixture: NativeReferenceFixture
        ApplicationManager.getApplication().invokeAndWait {
            fixture =
                // The first `map` is `Spec.map`, the subject; `Other.map` is the excluded input.
                prepareReferenceFixture(TARGET, caller) { file ->
                    file.collectDescendantsOfType<KtNamedFunction>().first { it.name == member }
                }
        }
        return fixture
    }
}

private const val TARGET =
    "package demo\n" +
        "class Status { override fun toString() = \"status\" }\n" +
        "class Spec { fun <R> map(next: (Int) -> R) = next(1) }\n" +
        "class Other { fun <R> map(next: (Int) -> R) = next(2) }\n"

private const val CALLER =
    "package demo\n" +
        "fun show(status: Status, spec: Spec) = status.toString() + spec.map { it }\n" +
        "fun other(value: Any, text: String, other: Other) = value.toString() + text.toString() + other.map { it }\n"
