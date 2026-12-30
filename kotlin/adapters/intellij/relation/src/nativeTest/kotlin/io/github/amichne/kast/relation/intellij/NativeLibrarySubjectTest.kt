package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.relation.contract.ConventionSearchGap
import io.github.amichne.kast.relation.contract.RelationAcceptedCompleteness
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationIncompleteCoverage
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationOmissionCause
import io.github.amichne.kast.relation.contract.RelationWorkCount
import java.nio.file.Path
import org.jetbrains.kotlin.idea.stubindex.KotlinFullClassNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelFunctionFqnNameIndex
import org.jetbrains.kotlin.psi.KtClassOrObject

/** A binary declaration can be a subject. Its destinations stay in source, and its body stays unread. */
class NativeLibrarySubjectTest : NativeLibraryFixture() {
    override val fixtureSdkName = "library-subject-jdk"

    fun testReferencesFindEverySourceUseOfOneOverload() {
        val fixture = libraryFixture()
        val single =
            fixture.complete(RelationMeaning.References) { function("kotlin.collections.listOfNotNull", false) }
        assertEquals(SINGLE_USES, single.sites("listOfNotNull"))
        val vararg = fixture.complete(RelationMeaning.References) { function("kotlin.collections.listOfNotNull", true) }
        assertEquals(VARARG_USES, vararg.sites("listOfNotNull"))
    }

    fun testReferencesFollowAnImportAliasAndAnInfixName() {
        val fixture = libraryFixture()
        val importName = SOURCE.indexOf("filterNotNull as")
        val alias = fixture.complete(RelationMeaning.References) { extension(FILTER, "Iterable") }
        assertEquals(listOf(importName, SOURCE.indexOf("dropNulls()")), alias.offsets())
        // The import names every overload. The aliased call still resolves to exactly one of them.
        val array = fixture.complete(RelationMeaning.References) { extension(FILTER, "Array") }
        assertEquals(listOf(importName), array.offsets())
        val callers = fixture.complete(RelationMeaning.Callers) { extension(FILTER, "Iterable") }
        assertEquals(listOf("useAlias"), callers.facts.map { it.source.name.value })
        val infix = fixture.complete(RelationMeaning.Callers) { function("kotlin.to", false) }
        assertEquals(listOf("usePair"), infix.facts.map { it.source.name.value })
    }

    fun testAnUnusedLibraryFunctionHasNoSourceUse() {
        val fixture = libraryFixture()
        val batch = fixture.complete(RelationMeaning.References) { function("kotlin.collections.emptyList", false) }
        assertEquals(emptyList<Int>(), batch.offsets())
    }

    fun testALibraryClassFindsSourceInheritors() {
        val fixture = libraryFixture()
        val batch = fixture.complete(RelationMeaning.Inheritors) { classlike("kotlin.Lazy") }
        assertEquals(listOf("SourceLazy"), batch.facts.map { it.source.name.value })
    }

    /** Native search misses convention uses of compiled declarations, such as destructuring a library data class. */
    fun testConventionUsesOfABinarySubjectFailClosed() {
        val fixture = libraryFixture()
        val subjects =
            mapOf<String, () -> PsiNamedElement>(
                "operator" to { extension("kotlin.collections.component1", "List") },
                "data property" to
                    {
                        classlike("kotlin.Pair")
                            .let { it as KtClassOrObject }
                            .declarations
                            .single { it.name == "first" } as PsiNamedElement
                    },
            )
        for ((label, subject) in subjects) {
            val read = fixture.read(RelationMeaning.References, subject = subject)
            assertTrue("$label must fail closed, received $read", read is RelationCompilation.Qualified)
        }
    }

    /** A compiled Java member reachable only by its own name is a subject like a compiled Kotlin one. */
    fun testReferencesAndCallersOfACompiledJavaMethod() {
        val fixture = libraryFixture()
        val references = fixture.complete(RelationMeaning.References) { javaMember("java.io.File", "mkdirs") }
        assertEquals(setOf("java method"), references.sites("mkdirs"))
        val callers = fixture.complete(RelationMeaning.Callers) { javaMember("java.io.File", "mkdirs") }
        assertEquals(listOf("useJavaMethod"), callers.facts.map { it.source.name.value })
    }

    fun testReferencesOfACompiledJavaField() {
        val fixture = libraryFixture()
        val references = fixture.complete(RelationMeaning.References) { javaMember("java.io.File", "separatorChar") }
        assertEquals(setOf("java field"), references.sites("separatorChar"))
    }

    /** No Kotlin code contains `parentFile`, so the explicit calls are every use of the getter. */
    fun testACompiledJavaAccessorWithoutPropertyUsesCompletes() {
        val fixture = libraryFixture()
        val references = fixture.complete(RelationMeaning.References) { javaMember("java.io.File", "getParentFile") }
        assertEquals(setOf("java getter"), references.sites("getParentFile"))
    }

    /** Kotlin source reads the compiled `getName` as the property `name`, and K2 selects the getter at that site. */
    fun testCompiledJavaAccessorListsItsPropertyUses() {
        val fixture = libraryFixture()
        val references = fixture.complete(RelationMeaning.References) { javaMember("java.io.File", "getName") }
        assertEquals(setOf("java accessor"), references.sites("name"))
        val callers = fixture.complete(RelationMeaning.Callers) { javaMember("java.io.File", "getName") }
        assertEquals(listOf("useJavaAccessor"), callers.facts.map { it.source.name.value })
    }

    /** `(val name) = file` reads a compiled property by its name, and native search never reports the entry. */
    fun testCompiledPropertiesListTheEntriesThatReadThemByName() {
        module.compileWith { nameBasedDestructuring = "complete" }
        val fixture = libraryFixture(NAMED_ENTRIES)
        for (meaning in listOf(RelationMeaning.References, RelationMeaning.Callers)) {
            val getter = fixture.complete(meaning) { javaMember("java.io.File", "getName") }
            assertEquals(listOf("useJavaGetterEntry"), getter.facts.map { it.source.name.value })
        }
        val length =
            fixture.complete(RelationMeaning.References) {
                (classlike("kotlin.String") as KtClassOrObject).declarations.single { it.name == "length" }
                    as PsiNamedElement
            }
        assertEquals(listOf("useLength", "useLengthEntry"), length.facts.map { it.source.name.value }.sorted())
        val field = fixture.complete(RelationMeaning.References) { javaMember("java.awt.Point", "x") }
        assertEquals(listOf("useJavaFieldEntry"), field.facts.map { it.source.name.value })
    }

    /** A compiled convention method also answers an operator, which native search misses for compiled declarations. */
    fun testCompiledJavaConventionUsesFailClosed() {
        val read = libraryFixture().read(RelationMeaning.References) { javaMember("java.io.File", "compareTo") }
        assertTrue("compareTo must fail closed, received $read", read is RelationCompilation.Qualified)
    }

    /** A read that needs a complete answer stops before it reads, because no read can find every operator use. */
    fun testACompleteOnlyConventionReadRefusesBeforeItReads() {
        val read =
            libraryFixture().read(RelationMeaning.References, RelationAcceptedCompleteness.COMPLETE) {
                javaMember("java.io.File", "compareTo")
            }
        assertTrue("compareTo must refuse, received $read", read is RelationCompilation.Qualified)
        val qualified = read as RelationCompilation.Qualified
        assertTrue(
            "The refusal reads nothing, received ${qualified.coverage}",
            qualified.coverage is RelationIncompleteCoverage.Refused,
        )
        assertEquals(RelationWorkCount.NONE, qualified.batch.examinedWorkUnits)
        assertEquals(emptyList<Int>(), qualified.batch.offsets())
        assertEquals(
            listOf(RelationOmissionCause.ConventionSearch(ConventionSearchGap.CompiledDeclaration)),
            qualified.batch.omissions.map { it.cause },
        )
    }

    /** A reader that accepts a partial answer gets the confirmed uses, which prove no absence. */
    fun testAPartialConventionReadKeepsItsConfirmedRows() {
        val read =
            libraryFixture().read(RelationMeaning.References, RelationAcceptedCompleteness.PARTIAL) {
                javaMember("java.io.File", "compareTo")
            }
        assertTrue("compareTo must stay partial, received $read", read is RelationCompilation.Qualified)
        val qualified = read as RelationCompilation.Qualified
        assertTrue(
            "The partial read is terminal, received ${qualified.coverage}",
            qualified.coverage is RelationIncompleteCoverage.TerminalIncomplete,
        )
        val confirmed = listOf(SOURCE.indexOf("< java.io.File(\"b\")"), SOURCE.indexOf("compareTo(java.io.File"))
        assertEquals(confirmed, qualified.batch.offsets())
        assertEquals(
            listOf(RelationOmissionCause.ConventionSearch(ConventionSearchGap.CompiledDeclaration)),
            qualified.batch.omissions.map { it.cause },
        )
    }

    /**
     * `a[i]` passes an index and `by a` passes two arguments, so neither can call a method that takes none. The name
     * alone then finds each use. The unresolved `missing[0]` could call a `get` with an index, but not this one.
     */
    fun testACompiledJavaMethodThatNoOperatorCanCallCompletes() {
        val fixture = libraryFixture()
        for ((owner, name, sites) in
            listOf(
                Triple("java.util.function.Supplier", "get", setOf("supplier get", "supplier reference")),
                Triple("java.util.concurrent.atomic.AtomicReference", "get", setOf("atomic get")),
                Triple("java.util.concurrent.atomic.AtomicReference", "set", setOf("atomic set")),
                Triple("java.util.concurrent.atomic.AtomicBoolean", "get", emptySet()),
            )) {
            val references = fixture.complete(RelationMeaning.References) { javaMember(owner, name) }
            assertEquals("$owner.$name", sites, references.sites(name))
        }
        val callers =
            fixture.complete(RelationMeaning.Callers) {
                javaMember("java.util.concurrent.atomic.AtomicReference", "get")
            }
        assertEquals(listOf("useAtomicGet"), callers.facts.map { it.source.name.value })
    }

    /** An index can call these, so the read keeps the gap that it has for each operator of a compiled declaration. */
    fun testACompiledJavaMethodThatAnIndexCanCallFailsClosed() {
        val fixture = libraryFixture()
        for ((owner, name) in
            listOf(
                "java.util.concurrent.atomic.AtomicReferenceArray" to "get",
                "java.util.concurrent.atomic.AtomicReferenceArray" to "set",
            )) {
            val read = fixture.read(RelationMeaning.References) { javaMember(owner, name) }
            assertTrue("$owner.$name must fail closed, received $read", read is RelationCompilation.Qualified)
        }
    }

    /** A decompiled body has no calls to read, so an empty callee set would be a false proof. */
    fun testCalleesOfABinaryBodyFailClosed() {
        val read =
            libraryFixture().read(RelationMeaning.Callees) { function("kotlin.collections.listOfNotNull", false) }
        assertFalse("A binary body must not complete, received $read", read is RelationCompilation.Complete)
    }

    /** Marked sites keep the expectation independent of offsets computed by the product. */
    private fun RelationBatch.sites(name: String): Set<String> =
        offsets()
            .map { offset ->
                assertEquals(name, SOURCE.substring(offset, offset + name.length))
                SOURCE.substring(offset).substringAfter("/*").substringBefore("*/")
            }
            .toSet()

    private fun function(name: String, vararg: Boolean): PsiNamedElement =
        KotlinTopLevelFunctionFqnNameIndex.get(name, project, GlobalSearchScope.allScope(project)).first {
            it.valueParameters.any { parameter -> parameter.isVarArg } == vararg
        }

    private fun extension(name: String, receiver: String): PsiNamedElement =
        KotlinTopLevelFunctionFqnNameIndex.get(name, project, GlobalSearchScope.allScope(project)).single {
            it.receiverTypeReference?.text?.substringBefore('<')?.substringAfterLast('.') == receiver
        }

    private fun javaMember(owner: String, name: String): PsiNamedElement {
        val type =
            checkNotNull(
                com.intellij.psi.JavaPsiFacade.getInstance(project)
                    .findClass(owner, GlobalSearchScope.allScope(project))
            ) {
                "Missing compiled Java class $owner"
            }
        assertTrue("$owner must be compiled", type is com.intellij.psi.impl.compiled.ClsClassImpl)
        return type.findMethodsByName(name, false).singleOrNull()
            ?: checkNotNull(type.findFieldByName(name, false)) {
                "Missing $owner.$name"
            }
    }

    private fun classlike(name: String): PsiNamedElement =
        KotlinFullClassNameIndex.get(name, project, GlobalSearchScope.allScope(project)).single()

    private fun libraryFixture(source: String = SOURCE): NativeReferenceFixture {
        lateinit var fixture: NativeReferenceFixture
        ApplicationManager.getApplication().invokeAndWait {
            fixture = prepareReferenceFixture(callerSource = source)
            ModuleRootModificationUtil.updateModel(module) { roots ->
                val library = roots.moduleLibraryTable.createLibrary("subject-stdlib").modifiableModel
                val jar = Path.of(PathManager.getHomePath(), "plugins/Kotlin/kotlinc/lib/kotlin-stdlib.jar")
                library.addRoot("jar://$jar!/", OrderRootType.CLASSES)
                library.commit()
            }
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        return fixture
    }
}

private val SINGLE_USES =
    setOf(
        "property",
        "init",
        "lazy",
        "parameter default",
        "stored lambda",
        "constructor default",
        "supertype",
        "reference",
    )

private val VARARG_USES = setOf("vararg")

private const val FILTER = "kotlin.collections.filterNotNull"

private val NAMED_ENTRIES =
    """
    package consumer
    fun useLength(text: String) = text.length
    fun useLengthEntry(text: String): Int { (val size = length) = text; return size }
    fun useJavaGetterEntry(file: java.io.File): String { (val name) = file; return name }
    fun useJavaFieldEntry(point: java.awt.Point): Int { (val left = x) = point; return left }
    """
        .trimIndent()

private val SOURCE =
    """
    package consumer
    import kotlin.collections.filterNotNull as dropNulls
    val top: List<String> = listOfNotNull("a") /*property*/
    class Holder {
        init { listOfNotNull(1) /*init*/ }
        val delayed by lazy { listOfNotNull(2) /*lazy*/ }
        fun defaulted(all: List<Int> = listOfNotNull(3) /*parameter default*/) = all
    }
    open class Base(val all: List<Int>)
    class Sub(first: List<Int> = listOfNotNull(4) /*constructor default*/) : Base(listOfNotNull(5) /*supertype*/)
    class SourceLazy : Lazy<Int> { override val value = 1; override fun isInitialized() = true }
    object Shadow { fun listOfNotNull(value: Int) = value }
    fun stored(block: () -> Unit): () -> Unit = block
    fun useStored() = stored { listOfNotNull(6) /*stored lambda*/ }
    fun useReference(): (Int?) -> List<Int> = ::listOfNotNull /*reference*/
    fun useVararg() = listOfNotNull(7, 8) /*vararg*/
    fun useShadow() = Shadow.listOfNotNull(9) /*shadow*/
    fun useAlias(all: List<String?>) = all.dropNulls()
    fun usePair() = 1 to 2
    fun useJavaMethod() = java.io.File("x").mkdirs() /*java method*/
    fun useJavaField() = java.io.File.separatorChar /*java field*/
    fun useJavaAccessor() = java.io.File("x").name /*java accessor*/
    fun useJavaGetter() = java.io.File("x").getParentFile() /*java getter*/
    fun useJavaConvention() = java.io.File("a") < java.io.File("b")
    fun useJavaConventionCall() = java.io.File("a").compareTo(java.io.File("b"))
    fun useSupplier(all: java.util.function.Supplier<Int>) = all.get() /*supplier get*/
    fun useSupplierReference(all: java.util.function.Supplier<Int>): () -> Int = all::get /*supplier reference*/
    fun useAtomicGet(all: java.util.concurrent.atomic.AtomicReference<Int>) = all.get() /*atomic get*/
    fun useAtomicSet(all: java.util.concurrent.atomic.AtomicReference<Int>) = all.set(1) /*atomic set*/
    fun useAtomicArray(all: java.util.concurrent.atomic.AtomicReferenceArray<Int>) = all.get(0) + all[1] /*array*/
    fun useUnresolvedIndex() = missing[0]
    """
        .trimIndent()
