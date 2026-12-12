package io.github.amichne.kast.relation.intellij

import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationReferenceContext
import org.jetbrains.kotlin.psi.KtProperty

/** The local binding supplies the function value, even when Kotlin omits the name `invoke`. */
class NativeLocalFunctionValueReferenceTest : NativeConventionFixture() {
    override val fixtureSdkName = "local-function-value-reference-jdk"

    fun testImplicitAndExplicitInvocationsReadOnlyTheNameAtEachSite() {
        val fixture = conventionFixture(SOURCE)
        fixture.assertReads("tiny", "tiny()")
        fixture.assertReads("same", "same()")
        fixture.assertReads("explicit", "explicit.invoke()")
        fixture.assertReads("sameExplicit", "sameExplicit.invoke()")
        fixture.assertReads("both", "both()", "both.invoke()")
        fixture.assertReads("typed", "typed()")
        fixture.assertReads("alias", "alias()")
        fixture.assertReads("member", "member()")
    }

    fun testCallingAndReturningOneValueProvesBothReadsAndLeavesTheUnusedLocalEmpty() {
        val fixture = conventionFixture(SOURCE)
        fixture.assertReads("mixed", "mixed()", "return mixed")
        fixture.assertReads("unused")
    }

    fun testReadingALocalDoesNotAttributeACallToTheBinding() {
        val batch = conventionFixture(SOURCE).property("tiny", RelationMeaning.Callers)
        assertEmpty(batch.facts)
        assertEmpty(batch.callbackObservations)
    }

    private fun NativeReferenceFixture.assertReads(name: String, vararg markers: String) {
        val batch = property(name, RelationMeaning.References)
        val reads = batch.referenceOccurrences.sortedBy { it.occurrence.range.startInclusive }
        assertEquals(
            name,
            markers.map { marker ->
                val offset = SOURCE.indexOf(marker)
                check(offset >= 0 && name in marker)
                val start = offset + marker.indexOf(name)
                start to start + name.length
            },
            reads.map { it.occurrence.range.startInclusive to it.occurrence.range.endExclusive },
        )
        assertTrue(reads.all { it.target.name.value == name && it.context == RelationReferenceContext.CODE })
        assertTrue(batch.omissions.isEmpty())
    }

    private fun NativeReferenceFixture.property(name: String, meaning: RelationMeaning): RelationBatch {
        val read =
            relation(meaning) {
                val file = checkNotNull(psiManager.findFile(callerFile))
                PsiTreeUtil.collectElementsOfType(file, KtProperty::class.java).single { it.name == name }
            }
        assertTrue("Expected a complete $meaning read of $name, received $read", read is RelationCompilation.Complete)
        return (read as RelationCompilation.Complete).batch
    }
}

private val SOURCE =
    """
    package consumer
    fun runIt() {
        val tiny = {}
        tiny()
        val same = {}; same()
        val explicit = {}
        explicit.invoke()
        val sameExplicit = {}; sameExplicit.invoke()
        val both = {}; both(); both.invoke()
        val typed: () -> Unit = {}
        typed()
    }
    fun shadow(tiny: () -> Unit) = tiny()
    fun returnIt(): () -> Unit {
        val unused = {}
        val mixed = {}
        mixed()
        return mixed
    }
    class Queue {
        val member = {}
        var pending: (() -> Unit)? = null
        fun run() {
            member()
            val alias = pending ?: return
            alias()
        }
    }
    """
        .trimIndent()
