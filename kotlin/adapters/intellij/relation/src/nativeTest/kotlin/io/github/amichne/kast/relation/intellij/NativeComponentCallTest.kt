package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.relation.contract.RelationBudget
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCall
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCallScope
import io.github.amichne.kast.workspace.intellij.read.IntellijReadContributor
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadTermination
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
        val filesRead = EXPECTED.map { (property, owners) ->
            val observation = FilesRead()
            val calls = retained.under(fixture.request.subject.lease, ReadLimits.Default)
            assertEquals(owners, fixture.read(property, calls, observation).owners())
            observation.count
        }
        assertEquals(listOf(2, 0, 0, 0, 0), filesRead)
    }

    /**
     * The edit is in `Target.kt`. It changes the class that an entry in the unedited `Caller.kt` destructures, so the
     * calls of every file must be read again.
     */
    fun testAnEditOfAnotherFileDropsTheCallsOfAnUneditedFile() {
        val caller = "$SOURCE\nfun useTarget(): Int { val (a) = proof.target(); return a }"
        val fixture = conventionFixture(caller, targetSource = "package proof\nfun target() = consumer.Entry(1, 2)\n")
        val retained = RetainedComponentCalls()
        assertEquals(
            listOf(listOf("useEntry", "useTarget"), OTHER_LEFT) to 2,
            fixture.readBothFirsts(retained, fixture.request.subject.lease),
        )
        fixture.rewriteTarget("package proof\nfun target() = consumer.Other(1, 2)\n")
        val edited =
            SemanticReadLease(fixture.request.subject.lease.workspaceRoot, readTestGeneration(2L).nativeRefined())
        assertEquals(
            listOf(listOf("useEntry"), (OTHER_LEFT + "useTarget").sorted()) to 2,
            fixture.readBothFirsts(retained, edited),
        )
    }

    /** The owners of the entries at the first position of each class, and the files that both reads parsed. */
    private fun NativeReferenceFixture.readBothFirsts(
        retained: RetainedComponentCalls,
        lease: SemanticReadAuthority,
    ): Pair<List<List<String>>, Int> {
        val observation = FilesRead()
        val calls = retained.under(lease, ReadLimits.Default)
        val owners =
            listOf("Entry.first", "Other.left").map { property ->
                read(property = property, calls = calls, observation = observation, lease = lease).owners()
            }
        return owners to observation.count
    }

    private fun NativeReferenceFixture.rewriteTarget(source: String) {
        ApplicationManager.getApplication().invokeAndWait {
            val file = target.containingFile.virtualFile
            WriteCommandAction.runWriteCommandAction(project) { file.setBinaryContent(source.toByteArray()) }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
    }

    /** K2 has no type for the value, so the entry can call any component function and no read is complete. */
    fun testAnEntryOfAnUnresolvedValueLeavesEachPropertyOpen() {
        val fixture = conventionFixture("$SOURCE\nfun useMissing(): Int { val (a) = missing(); return a }")
        val calls = RetainedComponentCalls().under(fixture.request.subject.lease, ReadLimits.Default)
        for (property in listOf("Entry.first", "Other.left")) assertTrue(
            "$property must stay open",
            fixture.read(property, calls) is RelationCompilation.Qualified,
        )
    }

    private fun RelationCompilation.owners(): List<String> =
        when (this) {
            is RelationCompilation.Complete -> batch.facts.map { it.source.name.value }.sorted()
            is RelationCompilation.Qualified,
            is RelationCompilation.Rejected -> throw AssertionError("Expected a complete read, received $this")
        }

    private fun NativeReferenceFixture.read(
        property: String,
        calls: ComponentCallReuse = ComponentCallReuse.Disabled,
        observation: IntellijReadObservation = IntellijReadObservation.None,
        budget: RelationBudget = request.budget,
        lease: SemanticReadAuthority = request.subject.lease,
    ): RelationCompilation {
        val query = IntellijRelationCompilerQuery(observation = observation, componentCalls = calls)
        return relation(meaning = RelationMeaning.References, budget = budget, query = query, lease = lease) {
            PsiTreeUtil.collectElementsOfType(psiManager.findFile(callerFile), KtParameter::class.java).single {
                "${it.containingClass()?.name}.${it.name}" == property
            }
        }
    }

    private fun NativeReferenceFixture.budget(units: Long): RelationBudget {
        val limit = WorkUnitLimit.parse(units).nativeRefined()
        return when (val resources = request.budget.resources) {
            is ResourceBudget.Bounded -> request.budget.copy(resources = resources.copy(workUnitLimit = limit))
            ResourceBudget.RunnerControlled -> throw AssertionError("The fixture budget must be bounded")
        }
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
        val OTHER_LEFT = listOf("useLambda", "useLoop", "useOther")
        val EXPECTED =
            mapOf(
                "Entry.first" to listOf("useEntry"),
                "Entry.second" to listOf("useEntry", "useSecond"),
                "Other.left" to OTHER_LEFT,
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
