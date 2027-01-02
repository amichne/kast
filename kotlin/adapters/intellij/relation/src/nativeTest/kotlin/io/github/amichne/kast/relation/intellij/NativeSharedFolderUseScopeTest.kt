package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.UseScopeEnlarger
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.relation.contract.RelationBudget
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.ModelOwnedSourceRoot
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import io.github.amichne.kast.workspace.intellij.read.UnreadSources
import org.jetbrains.kotlin.psi.KtNamedDeclaration

/** The modules `first` and `second` compile one folder, and each one has its own dependent. */
class NativeSharedFolderUseScopeTest : NativeConventionFixture() {
    override val fixtureSdkName = "shared-folder-use-scope-jdk"

    fun testEachModuleThatReadsASharedFolderAndItsDependentsHoldUses() {
        ExtensionTestUtil.addExtensions(
            UseScopeEnlarger.EP_NAME,
            listOf(SharedFolderUseScope()),
            testRootDisposable,
        )
        val fixture = sharedFolderFixture()
        assertEquals(EACH_USE, fixture.files(RelationMeaning.References, "target"))
        assertEquals(EACH_USE, fixture.files(RelationMeaning.References, "LIMIT"))
        assertEquals(EACH_USE, fixture.files(RelationMeaning.References, "Base"))
        assertEquals(EACH_USE, fixture.files(RelationMeaning.Inheritors, "Base"))
        assertEquals(emptyList<String>(), fixture.files(RelationMeaning.References, "hidden"))
        assertEquals(
            "An operator has no name at its call",
            EACH_USE.filter { it.endsWith(".kt") },
            fixture.files(RelationMeaning.References, "plus"),
        )
    }

    /**
     * The compiler session of a module can hold an earlier reading of the shared file than the search does. Then the
     * two have different objects for one class. It happens after some of the drops, so one search does not prove the
     * rule.
     */
    fun testAClassStaysTheSameClassAfterThePlatformReadsItsFileAgain() {
        ExtensionTestUtil.addExtensions(
            UseScopeEnlarger.EP_NAME,
            listOf(SharedFolderUseScope()),
            testRootDisposable,
        )
        val fixture = sharedFolderFixture()
        repeat(READINGS) {
            assertEquals(EACH_USE, fixture.files(RelationMeaning.References, "Base"))
            ApplicationManager.getApplication().invokeAndWait { psiManager.dropPsiCaches() }
            assertEquals(EACH_USE, fixture.files(RelationMeaning.References, "target"))
            assertEquals(EACH_USE, fixture.files(RelationMeaning.Inheritors, "Base"))
            assertEquals(EACH_USE, fixture.files(RelationMeaning.Implementations, "Base"))
        }
    }

    /** IntelliJ reads the folder for one of the two modules, and that module does not see the sources of the other. */
    fun testASharedFolderCanMissOnlyADeclarationThatItsReadingModuleDoesNotSee() {
        val fixture = sharedFolderFixture()
        val folder = fixture.callerFile.parent
        val missed = runReadAction {
            listOf("First", "Second", "AfterFirst").associateWith { name ->
                SharedFolderFacts(
                        declaration(folderOf(name), "in$name"),
                        setOf("in$name"),
                        SubjectRows.Uses(emptyList()),
                    )
                    .openNames(folder.toNioPath())
            }
        }
        assertEquals(1, listOf("First", "Second").count { missed.getValue(it) == setOf("in$it") })
        assertEquals(emptySet<String>(), missed.getValue("AfterFirst"))
        val declared = runReadAction {
            SharedFolderFacts(declaration(fixture.callerFile, "target"), setOf("target"), SubjectRows.Uses(emptyList()))
                .openNames(folder.toNioPath())
        }
        assertEquals(emptySet<String>(), declared)
    }

    /**
     * `First` and `Second` each add their own `choose` for a text, so `choose("")` can bind to `choose(Any)` in one of
     * them.
     */
    fun testASharedFolderCanMissADeclarationThatOnlyItsReadingModuleOverloads() {
        val fixture = sharedFolderFixture()
        val missed = runReadAction {
            SharedFolderFacts(declaration(fixture.callerFile, "choose"), setOf("choose"), SubjectRows.Uses(emptyList()))
                .openNames(fixture.callerFile.parent.toNioPath())
        }
        assertEquals(setOf("choose"), missed)
    }

    /**
     * `First` and `Second` each add their own `choose` for a text and their own `Named`, which a shared declaration can
     * bind to.
     */
    fun testACalleeOrASuperOfASharedDeclarationCanDifferBetweenItsModules() {
        val fixture = sharedFolderFixture()
        assertTrue(fixture.isComplete(RelationMeaning.Callees, "sameCall"))
        assertTrue(fixture.isComplete(RelationMeaning.Callees, "unnamedPackageCall"))
        assertTrue(fixture.isComplete(RelationMeaning.Callees, "copyCall"))
        assertTrue(fixture.isComplete(RelationMeaning.Callees, "builtInCall"))
        assertFalse(fixture.isComplete(RelationMeaning.Callees, "otherCall"))
        assertFalse(fixture.isComplete(RelationMeaning.References, "choose"))
        assertFalse(fixture.isComplete(RelationMeaning.Callees, "defaultCall"))
        assertFalse(fixture.isComplete(RelationMeaning.References, "rated"))
        assertFalse(fixture.isComplete(RelationMeaning.Callees, "namedCall"))
        assertFalse(fixture.isComplete(RelationMeaning.Callees, "stampedCall"))
        assertFalse(fixture.isComplete(RelationMeaning.Callees, "inferredCall"))
        assertTrue(fixture.isComplete(RelationMeaning.Callees, "paidCall"))
        assertFalse(fixture.isComplete(RelationMeaning.Callees, "worthCall"))
        assertEquals(1, fixture.missed("worthOf"))
        assertTrue(fixture.isComplete(RelationMeaning.Callees, "onlyWorthCall"))
        assertTrue(fixture.isComplete(RelationMeaning.Supers, "Money"))
        assertFalse(fixture.isComplete(RelationMeaning.Supers, "OtherSuper"))
        assertFalse(fixture.isComplete(RelationMeaning.Supers, "BelowOtherSuper"))
        assertTrue(fixture.isComplete(RelationMeaning.Supers, "BelowSameTwin"))
        assertFalse(fixture.isComplete(RelationMeaning.Supers, "BelowOtherTwin"))
        assertFalse(fixture.isComplete(RelationMeaning.Supers, "BelowOtherAlias"))
        assertTrue(fixture.isComplete(RelationMeaning.Supers, "sameOverride"))
        assertFalse(fixture.isComplete(RelationMeaning.Supers, "otherOverride"))
        assertFalse(fixture.isComplete(RelationMeaning.Supers, "otherProperty"))
    }

    /** `First` and `Second` each have their own `Value`, and only the one of `First` is a `Marker`. */
    fun testAnOverloadCanDependOnTheTypeThatAnArgumentHasInEachModule() {
        val fixture = sharedFolderFixture()
        assertFalse(fixture.isComplete(RelationMeaning.Callees, "markedCall"))
        assertEquals(1, fixture.missed("marked"))
        assertTrue(fixture.isComplete(RelationMeaning.Callees, "plainMarkedCall"))
        assertEquals(0, fixture.missed("plainMarked"))
        assertEquals(1, fixture.missed("calledFromJava"))
        assertEquals(0, fixture.missed("plainFromJava"))
        assertFalse(fixture.isComplete(RelationMeaning.Callees, "extendedCall"))
        assertEquals(1, fixture.missed("extended"))
        assertFalse(fixture.isComplete(RelationMeaning.Callees, "builtCall"))
        assertFalse(fixture.isComplete(RelationMeaning.Callees, "addedCall"))
        assertEquals(1, fixture.missed("div"))
    }

    /**
     * IntelliJ has no reference for the call of `equals` in `when`. `Weighed` is another class in each module, so the
     * call is one of two functions. The third one is the same in each module.
     */
    fun testAWhenCanCallTheEqualsOfAnotherClassInEachModule() {
        val fixture = sharedFolderFixture()
        assertEquals(1, fixture.missed("equals"))
        assertTrue(fixture.shared(RelationMeaning.References, "equals", 2) is RelationCompilation.Complete)
    }

    /** `Amount` is another type in each module, so `OwnChosen` overrides another declaration there. */
    fun testAnOverrideCanBeOfAnotherDeclarationInEachModule() {
        val fixture = sharedFolderFixture()
        for (meaning in listOf(RelationMeaning.Overrides, RelationMeaning.Implementations)) {
            assertEquals(2, fixture.missed("chosen", meaning))
            assertEquals(0, fixture.missed("plainChosen", meaning))
        }
    }

    /** `marked` is in the Kotlin file only. That file must not end the search for the name that the Java file has. */
    fun testEachFileIsReadWhenADeclarationHasTwoNames() {
        val fixture = sharedFolderFixture()
        val open = runReadAction {
            listOf(0, 1).map { place ->
                SharedFolderFacts(
                        declaration(fixture.callerFile, "calledFromJava", place),
                        setOf("marked", "calledFromJava"),
                        SubjectRows.Uses(emptyList()),
                    )
                    .openNames(fixture.callerFile.parent.toNioPath())
            }
        }
        assertEquals(1, open.count { it.isNotEmpty() })
    }

    /**
     * How many of the two declarations with [name] have a use that the read leaves open. The one call is a use of one
     * of them in the module that IntelliJ reads the folder for, and can be a use of the other one in the other module.
     */
    private fun NativeReferenceFixture.missed(
        name: String,
        meaning: RelationMeaning = RelationMeaning.References,
    ): Int = listOf(0, 1).count { shared(meaning, name, it) is RelationCompilation.Qualified }

    private fun NativeReferenceFixture.isComplete(meaning: RelationMeaning, name: String): Boolean =
        when (val read = shared(meaning, name)) {
            is RelationCompilation.Complete -> true
            is RelationCompilation.Qualified -> false
            is RelationCompilation.Rejected -> error("The read of $name was rejected: $read")
        }

    private fun folderOf(name: String): VirtualFile =
        checkNotNull(getOrCreateProjectBaseDir().findFileByRelativePath("${name.lowercase()}/$name.kt"))

    private fun declaration(file: VirtualFile, name: String, place: Int = 0): PsiNamedElement =
        PsiTreeUtil.collectElementsOfType(psiManager.findFile(file), KtNamedDeclaration::class.java)
            .filter { it.name == name }[place]

    private fun NativeReferenceFixture.shared(
        meaning: RelationMeaning,
        name: String,
        place: Int = 0,
    ): RelationCompilation =
        relation(
            meaning,
            RelationBudget(
                resources = ResourceBudget.RunnerControlled,
                returnedBytes = request.budget.returnedBytes,
                pageResults = ResultLimit.parse(ROWS).nativeRefined(),
            ),
            IntellijRelationCompilerQuery(unread = UnreadSources(emptyList(), sourceRoots())),
        ) {
            declaration(callerFile, name, place)
        }

    private fun NativeReferenceFixture.sourceRoots(): List<ModelOwnedSourceRoot> =
        when (val compiled = model) {
            is WorkspaceSearchScopeModelCompilation.Compiled -> compiled.model.sourceRoots
            is WorkspaceSearchScopeModelCompilation.Rejected -> error(compiled.failures)
        }

    private fun NativeReferenceFixture.files(meaning: RelationMeaning, name: String): List<String> {
        val read = shared(meaning, name)
        val coverage = (read as? RelationCompilation.Qualified)?.coverage
        assertTrue("The read of $name stopped: $coverage", read is RelationCompilation.Complete)
        val batch = (read as RelationCompilation.Complete).batch
        val places =
            if (meaning == RelationMeaning.References) batch.referenceOccurrences.map { it.occurrence.file.toString() }
            else batch.facts.map { it.source.file.toString() }
        return places.map { it.substringAfterLast('/').trimEnd(')') }.distinct().sorted()
    }

    private fun sharedFolderFixture(): NativeReferenceFixture {
        val single = conventionFixture(SHARED)
        val shared = single.callerFile.parent
        val folders = linkedMapOf<Module, VirtualFile>()
        val roots = mutableListOf(module.name to shared, "second" to shared)
        ApplicationManager.getApplication().invokeAndWait {
            val second = createModule("second")
            folders[second] = folder("Second")
            WriteCommandAction.writeCommandAction(project).run<RuntimeException> {
                shared.createChildData(this, "JavaCaller.java").setBinaryContent(JAVA_CALLER.toByteArray())
            }
            val first = folder("First")
            folders[createModule("afterFirst")] = folder("AfterFirst")
            folders[createModule("afterSecond")] = folder("AfterSecond")
            for ((owner, folder) in folders) {
                ModuleRootModificationUtil.updateModel(owner) { model ->
                    model.sdk = ModuleRootManager.getInstance(module).sdk
                    model.addContentEntry(folder).addSourceFolder(folder, false)
                    if (owner == second) model.addContentEntry(shared).addSourceFolder(shared, false)
                }
            }
            ModuleRootModificationUtil.updateModel(module) { model ->
                model.addContentEntry(first).addSourceFolder(first, false)
            }
            roots += module.name to first
            val (_, afterFirst, afterSecond) = folders.keys.toList()
            ModuleRootModificationUtil.addDependency(afterFirst, module)
            ModuleRootModificationUtil.addDependency(afterSecond, second)
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        roots += folders.map { (owner, folder) -> owner.name to folder }
        return NativeReferenceFixture(
            project = project,
            target = single.target,
            callerFile = single.callerFile,
            request = single.request,
            model =
                WorkspaceSearchScopeModel.compile(
                    single.request.subject.lease.workspaceRoot,
                    ImportedWorkspaceModelState.COMPLETE,
                    roots.map { (owner, folder) -> boundary(owner, folder) },
                ),
        )
    }

    private fun folder(name: String): VirtualFile =
        WriteCommandAction.writeCommandAction(project).compute<VirtualFile, RuntimeException> {
            val folder = getOrCreateProjectBaseDir().createChildDirectory(this, name.lowercase())
            folder.createChildData(this, "$name.kt").setBinaryContent(use(name).toByteArray())
            folder.createChildData(this, "Own$name.kt").setBinaryContent(ownOverload(name).toByteArray())
            folder.createChildData(this, "Twin$name.kt").setBinaryContent(twin(name).toByteArray())
            folder.createChildData(this, "Java$name.java").setBinaryContent(javaUse(name).toByteArray())
            folder
        }

    private fun boundary(owner: String, folder: VirtualFile) =
        WorkspaceSourceRootBoundary(
            ideaModuleName = owner,
            linkedBuildRoot = getOrCreateProjectBaseDir().toNioPath(),
            gradleProjectPath = ":$owner",
            sourceSetName = "main",
            sourceRoot = folder.toNioPath(),
            sourceKind = WorkspaceSourceRootKind.PRODUCTION,
            provenance = WorkspaceSourceRootProvenance.AUTHORED,
        )
}

private const val READINGS = 20
private const val ROWS = 64
private const val OVERRIDES = "override fun otherOverride(): Int = 2; override val otherProperty: Int = 2"

private val EACH_USE =
    listOf("AfterFirst", "AfterSecond", "First", "Second").flatMap { listOf("$it.kt", "Java$it.java") }.sorted()

private val SHARED =
    """
    package shared
    fun target(): Int = 1
    const val LIMIT: Int = 4
    open class Base
    private fun hidden(): Int = 2
    fun choose(value: Any): Int = 1
    interface Worth
    open class OtherSuper : Named()
    class BelowOtherSuper : OtherSuper()
    class BelowSameTwin : twin.SameTwin()
    class BelowOtherTwin : twin.OtherTwin()
    class BelowOtherAlias : twin.SameAlias()
    class Overrides : twin.Declares() {
        override fun sameOverride(): Int = 3
        override fun otherOverride(): Int = 3
        override val otherProperty: Int = 3
    }
    fun sameCall(choose: Int): Money { val kept = choose; return if (kept > 0) Money() else Money() }
    fun otherCall(): Int = choose("")
    fun rated(value: Any): Int = 1
    fun defaultCall(): Int = rated("")
    fun named(value: Any): Int = 1
    fun namedCall(): Int = named(value = "")
    fun stamped(value: Any): Int = 1
    fun stampedCall(): Int = stamped("")
    fun inferred(value: Any): Any = 1
    fun inferredCall(): Any = inferred("")
    fun paid(value: Any): Int = 1
    fun paidCall(): Int = paid("")
    fun worthOf(value: Any): Int = 1
    fun worthOf(value: Amount): Int = 2
    fun worthCall(): Int = worthOf("")
    fun onlyWorthOf(value: Amount?): Int = 1
    fun onlyWorthCall(): Int = onlyWorthOf(null)
    fun pick(value: Any): Int = 1
    fun unnamedPackageCall(): Int = pick("")
    abstract class Chosen {
        abstract fun chosen(value: String): Int
        abstract fun chosen(value: Int): Int
        abstract fun plainChosen(value: String): Int
        abstract fun plainChosen(value: Int): Int
    }
    abstract class OwnChosen : Chosen() {
        override fun chosen(value: Amount): Int = 1
        override fun plainChosen(value: String): Int = 1
    }
    interface Marker { fun extended(): Int = 1 }
    fun Any.extended(): Int = 2
    fun extendedCall(value: twin.Value): Int = value.extended()
    class Built(value: Any) { constructor(value: Marker) : this(1) }
    fun builtCall(value: twin.Value): Built = Built(value)
    class Summed
    operator fun Summed.div(value: Any): Int = 1
    operator fun Summed.div(value: Marker): Int = 2
    fun addedCall(sum: Summed, value: twin.Value): Int = sum / value
    enum class Counted(val start: Int) { ONE(1) }
    fun counted(): Int { var count = Counted.ONE.start; count += 1; ++count; return count }
    class Light { override fun equals(other: Any?): Boolean = true }
    class Heavy { override fun equals(other: Any?): Boolean = false }
    class Plain { override fun equals(other: Any?): Boolean = false }
    fun weigh(value: Weighed, other: Any): Int = when (value) { other -> 1; else -> 2 }
    fun weighPlain(value: Plain, other: Any): Int = when (value) { other -> 1; else -> 2 }
    fun marked(value: Any): Int = 1
    fun marked(value: Marker): Int = 2
    fun markedCall(value: twin.Value): Int = marked(value)
    fun calledFromJava(value: Any): Int = 1
    fun calledFromJava(value: Marker): Int = 2
    fun plainFromJava(value: Any): Int = 1
    fun plainFromJava(value: Marker): Int = 2
    fun plainMarkedCall(value: String): Int = plainMarked(value)
    fun plainMarked(value: Any): Int = 1
    fun plainMarked(value: Marker): Int = 2
    data class Coin(val worth: Int)
    fun copyCall(coin: Coin): Coin = coin.copy(worth = 2)
    fun builtInCall(value: Int): Int = value - 1
    class Money : Worth { operator fun plus(other: Money): Money = other }
    """
        .trimIndent()

private val JAVA_CALLER =
    """
    package shared;
    class JavaCaller {
        int call(twin.Value value) { return CallerKt.calledFromJava(value); }
        int plainCall(String value) { return CallerKt.plainFromJava(value); }
    }
    """
        .trimIndent()

private fun use(name: String): String =
    """
    package ${name.lowercase()}
    import shared.Base
    import shared.LIMIT
    import shared.Money
    import shared.target
    fun pick(value: String, by: shared.Text$name): Int = 2
    class Sub$name : Base()
    fun in$name(): Int = target() + LIMIT
    fun hidden(): Int = 3
    class Stamp
    class Other { fun plus(other: Money): Int = 4 }
    fun sum$name(): Money = Money() + Money()
    """
        .trimIndent()

/** Each module adds its own `choose` for a text and its own `Named` to the package of the shared folder. */
private fun ownOverload(name: String): String =
    """
    package shared
    import ${name.lowercase()}.Stamp
    class Text$name { fun copy(worth: Text$name): Int = 1; fun minus(other: Text$name): Int = 1 }
    fun choose(value: String, by: Text$name = Text$name()): Int = 2
    fun rated(value: String, by: Int${if (name == "First") " = 0" else ""}): Int = 2
    fun named(${if (name == "First") "value" else "text"}: String): Int = 2
    fun stamped(value: Stamp): Int = 2
    fun inferred(value: String) = Text$name()
    fun paid(value: Money): Int = 2
    typealias Amount = ${if (name == "First") "String" else "Int"}
    typealias Named = twin.Above$name
    typealias Weighed = ${if (name == "First") "Light" else "Heavy"}
    """
        .trimIndent()

/** Two modules can have classes with equal names, as two versions of a library do. */
private fun twin(name: String): String =
    """
    package twin
    open class Above$name
    open class SameTwin
    class Value${if (name == "First") " : shared.Marker" else ""}
    open class OtherTwin : Above$name()
    typealias SameAlias = OtherTwin
    open class Root { open fun sameOverride(): Int = 1; open fun otherOverride(): Int = 1; open val otherProperty: Int = 1 }
    open class Declares : Root() { ${if (name == "First") OVERRIDES else ""} }
    """
        .trimIndent()

private fun javaUse(name: String): String =
    """
    package ${name.lowercase()};
    class Java$name extends shared.Base {
        int in$name() { return shared.CallerKt.target() + shared.CallerKt.LIMIT; }
    }
    """
        .trimIndent()
