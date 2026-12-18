package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.relation.contract.RelationBudget
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance

/**
 * Native search cannot prove these convention uses complete. Kast enumerates the syntax that can call each subject and
 * confirms every site with K2, so each read is exact and complete. A noise module that cannot see the subject repeats
 * the same syntax, and the subject's own module holds syntax of other conventions. Neither may spend work: a budget of
 * exactly the eligible sites must still complete the read.
 */
class NativeConventionInventoryTest : NativeConventionFixture() {
    override val fixtureSdkName = "convention-inventory-jdk"

    fun testEveryForLoopOverASourceIteratorCallsItsSteps() {
        val fixture = inventoryFixture(LOOP)
        assertEquals(listOf("useFor", "useNested", "useNested", "useNext"), fixture.callers("Steps.next"))
        assertEquals(listOf("useFor", "useNested", "useNested", "useWhile"), fixture.callers("Steps.hasNext"))
    }

    /** Three loops and one named call; the noise loops, the `while` loop and `count++` spend nothing. */
    fun testUnrelatedLoopsAndOtherSyntaxSpendNoLoopWork() {
        inventoryFixture(LOOP).assertExactWork("Steps.next", units = 4)
    }

    fun testACompoundIndexedAssignmentCallsTheIndexedWrite() {
        val fixture = inventoryFixture(INDEXED)
        assertEquals(listOf("useCompound", "useIncrement", "useNamed", "useSet"), fixture.callers("Grid.set"))
    }

    /** An indexed read and a write-back on a local variable cannot call `set`, so they spend nothing. */
    fun testIndexedReadsAndLocalWriteBacksSpendNoIndexedWriteWork() {
        inventoryFixture(INDEXED).assertExactWork("Grid.set", units = 4)
    }

    fun testADelegateWithAGenericGetValueIsACall() {
        val fixture = inventoryFixture(DELEGATE)
        assertEquals(listOf("useLocal", "useNamed", "useProvided"), fixture.callers("Held.getValue"))
    }

    /** A class delegation `: Port by port` is no property delegate, so it spends nothing. */
    fun testClassDelegationSpendsNoDelegateWork() {
        inventoryFixture(DELEGATE).assertExactWork("Held.getValue", units = 3)
    }

    /** A companion value that leaves its name can reach a call that native search does not follow. */
    fun testACompanionInvokeThroughAValueIsACall() {
        val fixture = inventoryFixture(COMPANION)
        assertEquals(listOf("useCompanion", "useNamed", "useValue"), fixture.callers("Traces.Companion.invoke"))
    }

    /** Every call expression of the subject's module can be an invoke; the noise module's calls spend nothing. */
    fun testCallsOfAModuleThatCannotSeeTheCompanionSpendNoInvokeWork() {
        inventoryFixture(COMPANION).assertExactWork("Traces.Companion.invoke", units = 6)
    }

    fun testComparisonAndEqualityOnAnOverrideAreCalls() {
        val fixture = inventoryFixture(COMPARISON)
        assertEquals(listOf("useAtLeast", "useLess"), fixture.callers("Version.compareTo"))
        assertEquals(listOf("useDiffer", "useSame"), fixture.callers("Version.equals"))
    }

    /** Arithmetic and identity call neither function, so they spend nothing. */
    fun testOtherOperatorsSpendNoComparisonOrEqualityWork() {
        val fixture = inventoryFixture(COMPARISON)
        fixture.assertExactWork("Version.compareTo", units = 2)
        // The equality inside `equals` compares two Int values; K2 still decides that site. Native search delivers
        // `a == null`, and confirmation drops it because a comparison with `null` calls no `equals`.
        fixture.assertExactWork("Version.equals", units = 4)
    }

    private fun NativeReferenceFixture.callers(name: String): List<String> {
        val references = relation(name, RelationMeaning.References)
        assertTrue("Expected complete references of $name, received $references", references.isCompleteRead())
        return complete(name, RelationMeaning.Callers).facts.map { it.source.name.value }.sorted()
    }

    /** A budget of exactly [units] completes the read, and the read examines exactly that many items. */
    private fun NativeReferenceFixture.assertExactWork(name: String, units: Long) {
        val read = relation(name, RelationMeaning.References, budget(units))
        assertTrue("Expected a complete read of $name within $units units, received $read", read.isCompleteRead())
        assertEquals(units, (read as RelationCompilation.Complete).batch.examinedWorkUnits.value)
    }

    private fun RelationCompilation.isCompleteRead(): Boolean =
        this is RelationCompilation.Complete && batch.omissions.isEmpty()

    private fun NativeReferenceFixture.budget(units: Long): RelationBudget {
        val resources = request.budget.resources as ResourceBudget.Bounded
        val limit = WorkUnitLimit.parse(units).nativeRefined()
        return request.budget.copy(resources = resources.copy(workUnitLimit = limit))
    }

    /** The subject's module holds [main]. The noise module repeats every construct but cannot see that module. */
    private fun inventoryFixture(main: String): NativeReferenceFixture {
        val single = conventionFixture(main)
        lateinit var noiseRoot: VirtualFile
        ApplicationManager.getApplication().invokeAndWait {
            val noise = createModule("noise")
            noiseRoot =
                WriteCommandAction.writeCommandAction(project).compute<VirtualFile, RuntimeException> {
                    val source = getOrCreateProjectBaseDir().createChildDirectory(this, "noise")
                    source.createChildData(this, "Noise.kt").setBinaryContent(NOISE.toByteArray())
                    source
                }
            ModuleRootModificationUtil.updateModel(noise) { model ->
                model.sdk = ModuleRootManager.getInstance(module).sdk
                model.addContentEntry(noiseRoot).addSourceFolder(noiseRoot, false)
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        val root = getOrCreateProjectBaseDir().toNioPath()
        fun boundary(moduleName: String, path: String, source: VirtualFile) =
            WorkspaceSourceRootBoundary(
                ideaModuleName = moduleName,
                linkedBuildRoot = root,
                gradleProjectPath = path,
                sourceSetName = "main",
                sourceRoot = source.toNioPath(),
                sourceKind = WorkspaceSourceRootKind.PRODUCTION,
                provenance = WorkspaceSourceRootProvenance.AUTHORED,
            )
        // Both modules are searched, so only module visibility keeps the noise out.
        val model =
            WorkspaceSearchScopeModel.compile(
                single.request.subject.lease.workspaceRoot,
                ImportedWorkspaceModelState.COMPLETE,
                listOf(
                    boundary(module.name, ":main", single.callerFile.parent),
                    boundary("noise", ":noise", noiseRoot),
                ),
            )
        return NativeReferenceFixture(
            project = project,
            target = single.target,
            callerFile = single.callerFile,
            request = single.request,
            model = model,
        )
    }
}

private val LOOP =
    """
    package consumer
    class Steps { operator fun hasNext() = false; operator fun next() = 1 }
    class Walk { operator fun iterator(): Steps = Steps() }
    fun useFor(walk: Walk) { for (step in walk) {} }
    fun useNested(walk: Walk) { for (outer in walk) { for (inner in walk) {} } }
    fun useNext(steps: Steps) = steps.next()
    fun useWhile(steps: Steps): Int { var count = 0; while (steps.hasNext()) count++; return count }
    """
        .trimIndent()

private val INDEXED =
    """
    package consumer
    class Grid { operator fun get(index: Int) = index; operator fun set(index: Int, value: Int) {} }
    fun useSet(grid: Grid) { grid[0] = 1 }
    fun useCompound(grid: Grid) { grid[0] += 1 }
    fun useIncrement(grid: Grid) { grid[1]++ }
    fun useNamed(grid: Grid) = grid.set(2, 3)
    fun useRead(grid: Grid) = grid[3]
    fun useLocal(): Int { var count = 0; count += 1; count++; return count }
    """
        .trimIndent()

private val DELEGATE =
    """
    package consumer
    class Held<T>(private val value: T) { operator fun getValue(owner: Any?, property: Any?): T = value }
    class Provider { operator fun provideDelegate(owner: Any?, property: Any?): Held<Int> = Held(1) }
    fun useLocal(): String { val name by Held("x"); return name }
    fun useProvided(): Int { val size by Provider(); return size }
    fun useNamed(held: Held<Int>) = held.getValue(null, null)
    interface Port { fun number(): Int }
    class Fixed(port: Port) : Port by port
    """
        .trimIndent()

/** The generic delegate can produce any receiver, so the native rule cannot prove the companion's calls. */
private val COMPANION =
    """
    package consumer
    class Traces(val id: Int) { companion object { operator fun invoke(name: String) = Traces(name.length) } }
    class Held<T>(private val value: T) { operator fun getValue(owner: Any?, property: Any?): T = value }
    fun useCompanion() = Traces("a")
    fun useValue(): Traces { val make = Traces; return make("b") }
    fun useNamed() = Traces.invoke("c")
    fun useConstructor() = Traces(1)
    """
        .trimIndent()

private val COMPARISON =
    """
    package consumer
    class Version(val number: Int) : Comparable<Version> {
        override fun compareTo(other: Version) = number - other.number
        override fun equals(other: Any?) = other is Version && other.number == number
        override fun hashCode() = number
    }
    class Held<T>(private val value: T) { operator fun getValue(owner: Any?, property: Any?): T = value }
    fun useLess(a: Version, b: Version) = a < b
    fun useAtLeast(a: Version, b: Version) = a >= b
    fun useSame(a: Version, b: Version) = a == b
    fun useDiffer(a: Version, b: Version) = a != b
    fun useMissing(a: Version?) = a == null
    fun useSum(a: Version, b: Version) = a.number + b.number
    fun useIdentity(a: Version, b: Version) = a === b
    """
        .trimIndent()

/** Every construct again, in a module that does not depend on the subject's module. */
private val NOISE =
    """
    package noise
    class Steps { operator fun hasNext() = false; operator fun next() = 1 }
    class Walk { operator fun iterator(): Steps = Steps() }
    class Grid { operator fun get(index: Int) = index; operator fun set(index: Int, value: Int) {} }
    class Held<T>(private val value: T) { operator fun getValue(owner: Any?, property: Any?): T = value }
    class Version(val number: Int) { operator fun compareTo(other: Version) = number - other.number }
    fun loops(walk: Walk) { for (a in walk) {}; for (b in walk) {} }
    fun writes(grid: Grid) { grid[0] = 1; grid[1] += 2; grid[2]++ }
    fun delegates(): Int { val a by Held(1); val b by Held(2); return a + b }
    fun calls(grid: Grid) = writes(grid)
    fun compares(a: Version, b: Version) = a < b && a == b && a != b
    """
        .trimIndent()
