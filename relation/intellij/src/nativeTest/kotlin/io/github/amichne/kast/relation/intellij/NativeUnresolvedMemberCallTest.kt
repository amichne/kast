package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationOmissionMeasurement
import io.github.amichne.kast.relation.contract.RelationRemediation
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.relation.contract.RelationSearchBoundary
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryContainment
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryPackage
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryPackageConstraint
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCallOutcome
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadSearch
import io.github.amichne.kast.workspace.intellij.read.IntellijReadSearchScope
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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

    fun testParenthesesAndNonNullAssertionsPreserveTheBrokenReceiver() {
        assertBrokenReceiver("(box.get()!!).isAlive()")
    }

    fun testSafeCallsPreserveTheBrokenReceiver() {
        assertBrokenReceiver("box?.get()?.isAlive()")
    }

    fun testAnUnresolvedReceiverCannotRuleOutAMemberInFavorOfAnExtension() {
        assertBrokenReceiver("box.get().isAlive()\nfun Any?.isAlive() = false")
    }

    private fun assertBrokenReceiver(body: String) {
        val source = "package demo\nfun read(box: Holder<Server>) = $body\n"
        val fixture = fixture(source)
        for (meaning in MEANINGS) {
            val batch = fixture.qualified(meaning, source.indexOf("isAlive"))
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
        fixture(READ).onlyTarget().assertEmptyReads()
    }

    fun testAnOutsideLibraryInlineArgumentCannotSupplyAnInsideInvoker() {
        val source = "package demo\nfun read(box: Holder<Server>) { kotlin.run { box.get().isAlive() } }\n"
        val fixture = fixture(source)
        ApplicationManager.getApplication().invokeAndWait {
            ModuleRootModificationUtil.updateModel(module) { model ->
                val library = model.moduleLibraryTable.createLibrary("unresolved-member-stdlib")
                val roots = library.modifiableModel
                val stdlib = Path.of(PathManager.getHomePath(), "plugins/Kotlin/kotlinc/lib/kotlin-stdlib.jar")
                roots.addRoot("jar://$stdlib!/", OrderRootType.CLASSES)
                roots.commit()
            }
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        fixture.qualified(RelationMeaning.Callers, source.indexOf("isAlive"))
        fixture.onlyTarget().assertEmptyReads()
    }

    fun testOnlyTheDeferredCallCanReachTheSelectedInvokerAcrossFiles() {
        val registration =
            READ + "fun registerStored(store: Store, box: Holder<Server>) { store.put { box.get().isAlive() } }\n"
        val selected = fixture(registration, targetSource = SERVER + STORE).onlyTarget()
        assertTrue(selected.complete(RelationMeaning.References).referenceOccurrences.isEmpty())
        val callers = selected.qualified(RelationMeaning.Callers, registration.lastIndexOf("isAlive"))
        assertTrue(callers.facts.isEmpty())
        assertTrue(callers.callbackObservations.isEmpty())
    }

    fun testUnrelatedSelectorsCannotOverflowTheSearchGrantAndClaimAbsence() {
        val source =
            "package demo\nclass Other { fun isAlive() = true }\n" +
                "fun read(server: Server) = server.isAlive()\n" +
                "fun unrelated(other: Other) { other.isAlive(); other.isAlive(); other.isAlive() }\n"
        val fixture = fixture(source)
        val full = fixture.request.budget
        val resources = full.resources as ResourceBudget.Bounded
        val small = full.copy(resources = resources.copy(workUnitLimit = WorkUnitLimit.parse(1).nativeRefined()))
        for (meaning in MEANINGS) {
            val result = runBlocking { fixture.read(meaning, budget = small) }
            assertTrue("Expected incomplete $meaning, got $result", result is RelationCompilation.Qualified)
            val limits = (result as RelationCompilation.Qualified).coverage.limitations
            assertTrue("Expected the work limit, got $limits", RelationLimitation.WORK_LIMIT_REACHED in limits)
        }
        assertEquals("read", fixture.complete(RelationMeaning.Callers).facts.single().source.name.value)
        assertEquals(1, fixture.complete(RelationMeaning.References).referenceOccurrences.size)
    }

    fun testPackageConstrainedSelectorsStopAtTheWorkGrant() {
        val fixture = fixture("package demo\n" + OTHER_CALLS)
        for (meaning in MEANINGS) {
            val observed = SelectorSearchObservation()
            val result = fixture.readInDemo(meaning, observed)
            assertTrue("Expected incomplete $meaning, got $result", result is RelationCompilation.Qualified)
            val qualified = result as RelationCompilation.Qualified
            assertEquals(setOf(RelationLimitation.WORK_LIMIT_REACHED), qualified.coverage.limitations)
            assertEquals(1L, qualified.batch.examinedWorkUnits.value)
            // One reservation and one refusal. Counting receiver checks alone would miss eager index collection.
            assertEquals(2, observed.names.get())
            assertEquals(1, observed.fileSearches.get())
            assertFalse(observed.overlapping.get())
            assertEquals(0, observed.active.get())
        }
    }

    fun testExcludedPackagesDoNotSpendSelectorWork() {
        val fixture =
            fixture(
                "package elsewhere\n" + OTHER_CALLS,
                targetSource = SERVER + "fun inside(other: elsewhere.Other) = other.isAlive()\n",
            )
        for (meaning in MEANINGS) {
            val result = fixture.readInDemo(meaning)
            assertTrue("Expected complete $meaning, got $result", result is RelationCompilation.Complete)
            val batch = (result as RelationCompilation.Complete).batch
            assertEquals(1L, batch.examinedWorkUnits.value)
            assertTrue(batch.facts.isEmpty())
            assertTrue(batch.referenceOccurrences.isEmpty())
        }
    }

    fun testOnlyDeferredCallerSelectorsAreAdmittedOutsideThePackage() {
        val source = "package elsewhere\n" + OTHER_CALLS + "fun deferred(other: Other) = { other.isAlive() }\n"
        val fixture = fixture(source)
        val references = fixture.readInDemo(RelationMeaning.References)
        val callers = fixture.readInDemo(RelationMeaning.Callers)
        assertTrue("Expected complete references, got $references", references is RelationCompilation.Complete)
        assertTrue("Expected complete callers, got $callers", callers is RelationCompilation.Complete)
        assertEquals(0L, (references as RelationCompilation.Complete).batch.examinedWorkUnits.value)
        val batch = (callers as RelationCompilation.Complete).batch
        assertEquals(1L, batch.examinedWorkUnits.value)
        assertTrue(batch.facts.isEmpty())
        assertTrue(batch.callbackObservations.isEmpty())
    }

    private fun NativeReferenceFixture.readInDemo(
        meaning: RelationMeaning,
        observation: IntellijReadObservation = IntellijReadObservation.None,
    ): RelationCompilation = runBlocking {
        val owner = this@NativeUnresolvedMemberCallTest.project
        val subject =
            readAction {
                val projection = IntellijK2RelationProjection(owner, request.subject.lease.workspaceRoot)
                val evidence = (projection.project(target) as IntellijRelationDeclarationProjection.Projected).evidence
                reissuedNativeRelationRequest(request, evidence, meaning).subject
            }
        val demo =
            SymbolDiscoveryPackageConstraint(
                SymbolDiscoveryPackage.parse("demo").nativeRefined(),
                SymbolDiscoveryContainment.DIRECT,
            )
        val resources = request.budget.resources as ResourceBudget.Bounded
        val small = resources.copy(workUnitLimit = WorkUnitLimit.parse(1).nativeRefined())
        val selected =
            RelationRequest.start(
                subject = subject,
                meaning = meaning,
                budget = request.budget.copy(resources = small),
                boundary = RelationSearchBoundary.Explicit(request.searchScope, packageName = demo),
            )
        IntellijRelationCompilerQuery(observation = observation)
            .read(project = owner, currentLease = subject.lease, request = selected, modelCompilation = model)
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

    private fun NativeReferenceFixture.onlyTarget(): NativeReferenceFixture {
        lateinit var selected: NativeReferenceFixture
        ApplicationManager.getApplication().invokeAndWait { selected = targetFileOnly() }
        return selected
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

    private fun NativeReferenceFixture.qualified(
        meaning: RelationMeaning,
        selectorOffset: Int = READ.indexOf("isAlive"),
    ): RelationBatch {
        val result = runBlocking { read(meaning) }
        assertTrue("Expected a qualified $meaning read, received $result", result is RelationCompilation.Qualified)
        val qualified = result as RelationCompilation.Qualified
        assertEquals(setOf(RelationLimitation.UNRESOLVED_TARGET), qualified.coverage.limitations)
        val omission = qualified.batch.omissions.single()
        assertEquals(RelationLimitation.UNRESOLVED_TARGET, omission.reason)
        assertEquals(RelationRemediation.RESOLVE_SOURCE_ERRORS, omission.remediation)
        assertEquals(1L, (omission.measurement as RelationOmissionMeasurement.ObservedOnPage).items.value)
        val range = omission.samples.locations.single().range
        assertEquals(selectorOffset, range.startInclusive)
        assertEquals(range.startInclusive + "isAlive".length, range.endExclusive)
        return qualified.batch
    }

    private fun fixture(
        caller: String,
        member: String = "isAlive",
        targetSource: String = SERVER,
    ): NativeReferenceFixture {
        lateinit var fixture: NativeReferenceFixture
        ApplicationManager.getApplication().invokeAndWait {
            fixture =
                prepareReferenceFixture(targetSource, caller) { file ->
                    file.collectDescendantsOfType<KtNamedFunction>().single { it.name == member }
                }
        }
        return fixture
    }
}

private class SelectorSearchObservation : IntellijReadObservation by IntellijReadObservation.None {
    val names = AtomicInteger()
    val fileSearches = AtomicInteger()
    val active = AtomicInteger()
    val overlapping = AtomicBoolean()

    override fun enterSearch(search: IntellijReadSearch): IntellijReadSearchScope {
        if (active.incrementAndGet() > 1) overlapping.set(true)
        if (search == IntellijReadSearch.SCOPED_FILES) fileSearches.incrementAndGet()
        return object : IntellijReadSearchScope {
            override fun callbackEntered() {
                if (search == IntellijReadSearch.REFERENCES) names.incrementAndGet()
            }

            override fun finish(outcome: IntellijReadCallOutcome) {
                active.decrementAndGet()
            }
        }
    }
}

private val OTHER_CALLS =
    "class Other { fun isAlive() = true }\nfun unrelated(other: Other) { " + "other.isAlive(); ".repeat(256) + "}\n"

private val MEANINGS = listOf(RelationMeaning.References, RelationMeaning.Callers)
private const val SERVER = "package demo\nclass Server { fun isAlive() = true; fun unused() = false }\n"
private const val READ = "package demo\nfun read(box: Holder<Server>) = box.get().isAlive()\n"

private const val STORE =
    """
    class Store {
        private var pending: (() -> Unit)? = null
        fun put(block: () -> Unit) { pending = block }
        fun runStored() { pending?.invoke() }
    }
    """
