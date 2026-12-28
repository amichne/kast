package io.github.amichne.kast.relation.intellij

import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.relation.contract.RelationBudget
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCall
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCallScope
import io.github.amichne.kast.workspace.intellij.read.IntellijReadContributor
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadTermination
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.psiUtil.containingClass

/** A data class property is also the target of each destructuring entry at its position. */
class NativeComponentCallTest : NativeConventionFixture() {
    override val fixtureSdkName = "component-call-jdk"

    fun testEachPropertyHasOnlyTheEntriesOfItsOwnClass() {
        val fixture = conventionFixture(SOURCE)
        assertEquals(EXPECTED, EXPECTED.mapValues { (property, _) -> fixture.read(property).owners() })
    }

    /** Three entries of `Other` and two of a generic class share the position of `Entry.first`. */
    fun testEntriesOfAnotherClassSpendNoWork() {
        val fixture = conventionFixture(SOURCE)
        assertEquals(listOf("useEntry"), fixture.read("Entry.first", budget = fixture.budget(units = 1)).owners())
    }

    /** The fixture has two files. Only the first read may parse them for entries, whatever the later subjects are. */
    fun testReadsUnderOneAuthorityFindTheEntriesOfAFileOnce() {
        val fixture = conventionFixture(SOURCE)
        val retained = RetainedComponentCalls()
        val filesRead =
            EXPECTED.map { (property, owners) ->
                val observation = FilesRead()
                val calls = retained.under(fixture.request.subject.lease, ReadLimits.Default)
                assertEquals(owners, fixture.read(property, calls, observation).owners())
                observation.count
            }
        assertEquals(listOf(2, 0, 0, 0, 0), filesRead)
    }

    /** K2 has no type for the value, so the entry can call any component function and no read is complete. */
    fun testAnEntryOfAnUnresolvedValueLeavesEachPropertyOpen() {
        val fixture = conventionFixture("$SOURCE\nfun useMissing(): Int { val (a) = missing(); return a }")
        val calls = RetainedComponentCalls().under(fixture.request.subject.lease, ReadLimits.Default)
        for (property in listOf("Entry.first", "Other.left"))
            assertTrue("$property must stay open", fixture.read(property, calls) is RelationCompilation.Qualified)
    }

    private fun RelationCompilation.owners(): List<String> {
        assertTrue("Expected a complete read, received ${this::class.simpleName}", this is RelationCompilation.Complete)
        return (this as RelationCompilation.Complete).batch.facts.map { it.source.name.value }.sorted()
    }

    private fun NativeReferenceFixture.read(
        property: String,
        calls: ComponentCallReuse = ComponentCallReuse.Disabled,
        observation: IntellijReadObservation = IntellijReadObservation.None,
        budget: RelationBudget = request.budget,
    ): RelationCompilation {
        val query = IntellijRelationCompilerQuery(observation = observation, componentCalls = calls)
        return relation(RelationMeaning.References, budget, query) {
            PsiTreeUtil.collectElementsOfType(psiManager.findFile(callerFile) as KtFile, KtParameter::class.java)
                .single { "${it.containingClass()?.name}.${it.name}" == property }
        }
    }

    private fun NativeReferenceFixture.budget(units: Long): RelationBudget {
        val resources = request.budget.resources as ResourceBudget.Bounded
        val limit = WorkUnitLimit.parse(units).nativeRefined()
        return request.budget.copy(resources = resources.copy(workUnitLimit = limit))
    }

    private class FilesRead : IntellijReadObservation {
        var count = 0
            private set

        override fun enterCall(call: IntellijReadCall): IntellijReadCallScope = IntellijReadCallScope.None

        override fun count(counter: IntellijReadCounter, contributor: IntellijReadContributor, amount: Int) {
            if (counter == IntellijReadCounter.COMPONENT_CALL_FILES_READ) count += amount
        }

        override fun terminated(reason: IntellijReadTermination, contributor: IntellijReadContributor) = Unit
    }

    private companion object {
        val EXPECTED =
            mapOf(
                "Entry.first" to listOf("useEntry"),
                "Entry.second" to listOf("useEntry", "useSecond"),
                "Other.left" to listOf("useLambda", "useLoop", "useOther"),
                "Other.right" to listOf("useLoop", "useOther"),
                "Held.value" to listOf("useHeld", "useNested"),
            )

        val SOURCE =
            """
            package consumer

            data class Entry(val first: Int, val second: Int)
            data class Other(val left: Int, val right: Int)
            data class Held<T>(val value: T)
            fun useEntry(entry: Entry): Int { val (a, b) = entry; return a + b }
            fun useSecond(entry: Entry): Int { val (_, b) = entry; return b }
            fun useOther(other: Other): Int { val (a, b) = other; return a + b }
            fun useLoop(others: List<Other>) { for ((a, b) in others) println(a + b) }
            fun useLambda(others: List<Other>) = others.each { (a) -> a }
            fun List<Other>.each(read: (Other) -> Int) = read(get(0))
            fun useHeld(held: Held<String>): String { val (text) = held; return text }
            fun useNested(held: Held<Entry>): Entry { val (entry) = held; return entry }
            """
                .trimIndent()
    }
}
