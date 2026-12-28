package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.util.IdempotenceChecker
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationOccurrence
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import java.nio.file.Path
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction

/** `Joined` inherits each member from `Left` and from `Right`, so a use through it names both. */
class NativeMergedMemberTest : NativeConventionFixture() {
    override val fixtureSdkName = "merged-member-jdk"

    fun testAUseThroughATypeThatInheritsTwiceNamesBothKotlinDeclarations() {
        val fixture = mergedFixture()
        val expected =
            mapOf(
                "shared" to listOf("member", "deeper", "value", "receiver", "javaMember", "javaValue", "javaInside"),
                "size" to listOf("sized", "sum", "sizeValue", "triple", "javaSize", "javaTriple"),
                "plus" to listOf("added"),
                "get" to listOf("indexed"),
                "invoke" to listOf("invoked"),
                "put" to listOf("putBoth", "javaPut"),
            )
        for ((name, users) in expected) for (owner in listOf("Left", "Right")) assertEquals(
            "$owner.$name",
            users,
            fixture.users(RelationMeaning.References) { kotlin(owner, name) },
        )
        assertEquals(
            listOf("triple", "javaTriple"),
            fixture.users(RelationMeaning.References) { kotlin("Third", "size") },
        )
        for (owner in listOf("Base", "Named")) assertEquals(
            owner,
            listOf("based", "javaBased", "javaLabel"),
            fixture.users(RelationMeaning.References) { kotlin(owner, "label") },
        )
    }

    fun testAUseThroughATypeThatInheritsTwiceNamesBothJavaDeclarations() {
        val fixture = mergedFixture()
        for (owner in listOf("JavaLeft", "JavaRight")) {
            assertEquals(
                "$owner.twin",
                listOf("kotlinTwin", "twins", "twinValue", "twinUnbound"),
                fixture.users(RelationMeaning.References) { java(owner, "twin") },
            )
            assertEquals(
                "$owner.getTitle",
                listOf("kotlinTitle", "titles"),
                fixture.users(RelationMeaning.References) { java(owner, "getTitle") },
            )
        }
    }

    /** The value has the members of each upper bound of its type. */
    fun testAJavaUseThroughABoundNamesBothDeclarations() {
        val fixture = mergedFixture()
        for (meaning in listOf(RelationMeaning.References, RelationMeaning.Callers)) for (owner in
            listOf("BoundLeft", "BoundRight")) assertEquals(
            "$meaning $owner",
            listOf("parameter", "second", "nested", "wildcard", "cast", "unbounded", "field"),
            fixture.users(meaning) { java(owner, "tied") },
        )
        for ((owner, users) in
            mapOf(
                "KeptLeft" to listOf("parameterValue", "parameterUnbound", "constant", "argument"),
                "KeptRight" to listOf("parameterValue", "parameterUnbound", "constant", "argument"),
                "KeptOwn" to emptyList(),
            )) assertEquals(
            owner,
            users,
            fixture.users(RelationMeaning.References) { java(owner, "kept") },
        )
    }

    /** The copy of an array selects the method of `Object`, and the answer for another `clone()` stays complete. */
    fun testACopyOfAnArrayLeavesTheAnswerComplete() {
        val fixture = mergedFixture()
        for (meaning in listOf(RelationMeaning.References, RelationMeaning.Callers)) assertEquals(
            "$meaning",
            listOf("copy"),
            fixture.users(meaning) { java("Copied", "clone") },
        )
        assertEquals(emptyList<String>(), fixture.users(RelationMeaning.References) { java("Copied", "hashCode") })
    }

    /** A class that implements a type with `by` has members that no source declares. */
    fun testAUseThroughADelegatingClassNamesEachDeclaration() {
        val fixture = mergedFixture()
        for (owner in listOf("PassLeft", "PassRight")) assertEquals(
            owner,
            listOf("passed", "under", "inside", "javaPassed", "javaUnder", "javaPass"),
            fixture.users(RelationMeaning.References) { kotlin(owner, "pass") },
        )
        assertEquals(
            listOf("alone", "javaAlone"),
            fixture.users(RelationMeaning.References) { kotlin("Single", "alone") },
        )
        assertEquals(
            listOf("lone", "javaLone"),
            fixture.users(RelationMeaning.References) { java("JavaSingle", "lonely") },
        )
    }

    fun testCallersListTheUseForBothDeclarations() {
        val fixture = mergedFixture()
        for (owner in listOf("Left", "Right")) {
            val callers = fixture.users(RelationMeaning.Callers) { kotlin(owner, "invoke") }
            assertEquals(owner, listOf("invoked"), callers)
        }
        for (owner in listOf("JavaLeft", "JavaRight")) {
            val callers = fixture.users(RelationMeaning.Callers) { java(owner, "getTitle") }
            assertEquals(owner, listOf("kotlinTitle", "titles"), callers)
        }
    }

    /** Java writes no name when a loop calls `iterator()` and when a resource closes. */
    fun testAnImplicitJavaCallNamesBothDeclarations() {
        val fixture = mergedFixture()
        for (meaning in listOf(RelationMeaning.References, RelationMeaning.Callers)) {
            for (owner in listOf("OpenLeft", "OpenRight")) assertEquals(
                "$meaning $owner",
                listOf("resource", "resourceName", "delegated", "resourceBound", "closed", "passedOn"),
                fixture.users(meaning) { java(owner, "close") },
            )
            for (owner in listOf("OpenBase", "OpenName")) assertEquals(
                "$meaning $owner",
                listOf("inherited"),
                fixture.users(meaning) { java(owner, "close") },
            )
            assertEquals("$meaning", listOf("overridden"), fixture.users(meaning) { java("OpenOwn", "close") })
            for (owner in listOf("EachLeft", "EachRight")) assertEquals(
                "$meaning $owner",
                listOf("delegated", "loop", "loopBound", "loopWildcard"),
                fixture.users(meaning) { java(owner, "iterator") },
            )
        }
    }

    /** A caller question has a row of its own for a function value, because the value is no call. */
    fun testCallersListTheFunctionValueForBothDeclarations() {
        val fixture = mergedFixture()
        for (owner in listOf("HeldLeft", "HeldRight")) {
            val read = fixture.relation(RelationMeaning.Callers) { kotlin(owner, "held") }
            val batch = (read as? RelationCompilation.Complete)?.batch ?: error("The read is not complete: $read")
            assertEquals(owner, listOf("bound", "unbound"), batch.callableObservations.map { it.occurrence }.users())
        }
    }

    /** A member of a class in a function has no name outside that function. */
    fun testAUseInAFunctionOfALocalClassNamesItsDeclaration() {
        val fixture = mergedFixture()
        assertEquals(
            emptyList<String>(),
            fixture.users(RelationMeaning.References) { kotlin("Emitter", "emit") },
        )
        for (owner in listOf("LocalLeft", "LocalRight")) assertEquals(
            owner,
            listOf("both"),
            fixture.users(RelationMeaning.References) { kotlin(owner, "twice") },
        )
    }

    /** An overload and an override are other functions, and a type parameter calls through its first bound. */
    fun testAUseOfAnotherFunctionNamesNoMergedDeclaration() {
        val fixture = mergedFixture()
        val expected =
            mapOf(
                ("Left" to "only") to listOf("onlyLeft"),
                ("Right" to "only") to listOf("onlyRight"),
                ("Own" to "shared") to listOf("overridden", "nearest", "javaOverridden", "javaNearest"),
                ("Beside" to "shared") to listOf("nearest", "javaNearest"),
            )
        for ((declaration, users) in expected) assertEquals(
            "$declaration",
            users,
            fixture.users(RelationMeaning.References) { kotlin(declaration.first, declaration.second) },
        )
        for ((owner, users) in mapOf("JavaFirst" to listOf("bounded"), "JavaSecond" to emptyList())) assertEquals(
            owner,
            users,
            fixture.users(RelationMeaning.References) { java(owner, "bound") },
        )
    }

    /** The function around each use, the Kotlin file first, in the order of the file. The read must be complete. */
    private fun NativeReferenceFixture.users(meaning: RelationMeaning, subject: () -> PsiNamedElement): List<String?> {
        val read = relation(meaning, subject)
        val batch = (read as? RelationCompilation.Complete)?.batch ?: error("The read is not complete: $read")
        val occurrences =
            if (meaning == RelationMeaning.References) batch.referenceOccurrences.map { it.occurrence }
            else batch.facts.map { it.occurrence }
        return occurrences.users()
    }

    private fun List<RelationOccurrence>.users(): List<String?> = map {
        it.source() to it.range.startInclusive
    }
        .sortedWith(compareBy({ (file, _) -> file.name }, { (_, start) -> start }))
        .map { (file, start) -> runReadAction { file.functionAt(start) } }

    private fun PsiFile.functionAt(offset: Int): String? {
        val leaf = checkNotNull(findElementAt(offset))
        return PsiTreeUtil.getParentOfType(leaf, KtNamedFunction::class.java, PsiMethod::class.java)?.name
    }

    private fun RelationOccurrence.source(): PsiFile {
        val path = Path.of((file as SymbolDiscoveryFileIdentity.Workspace).path.value)
        val source = checkNotNull(LocalFileSystem.getInstance().findFileByNioFile(path))
        return runReadAction { checkNotNull(psiManager.findFile(source)) }
    }

    private lateinit var prepared: NativeReferenceFixture

    /**
     * The Kotlin plugin resolves a call to a merged Java method to both methods or to one, by the symbol instance that
     * it holds. The platform compares two such results at random, only in tests, and reports the difference as an
     * error. These tests assert that the answer does not depend on it, so the comparison is off here.
     */
    private fun mergedFixture(): NativeReferenceFixture {
        IdempotenceChecker.disableRandomChecksUntil(testRootDisposable)
        prepared = conventionFixture(KOTLIN)
        ApplicationManager.getApplication().invokeAndWait {
            WriteCommandAction.runWriteCommandAction(project) {
                val sources = prepared.callerFile.parent
                sources.createChildData(this, JAVA_FILE).setBinaryContent(JAVA.toByteArray())
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        return prepared
    }

    private fun kotlin(owner: String, name: String): KtNamedDeclaration =
        PsiTreeUtil.findChildrenOfType(psiManager.findFile(prepared.callerFile), KtClass::class.java)
            .single { it.name == owner }
            .declarations
            .filterIsInstance<KtNamedDeclaration>()
            .single { it.name == name }

    private fun java(owner: String, name: String): PsiMethod {
        val file = checkNotNull(prepared.callerFile.parent.findChild(JAVA_FILE))
        return PsiTreeUtil.findChildrenOfType(psiManager.findFile(file), PsiClass::class.java)
            .single { it.name == owner }
            .findMethodsByName(name, false)
            .single()
    }
}

private const val JAVA_FILE = "Uses.java"

private val KOTLIN =
    """
    package consumer
    interface Left<T> {
        fun shared(): Int
        val size: Int
        operator fun plus(other: Int): Int
        operator fun get(index: Int): Int
        operator fun invoke(): Int
        fun put(item: T): Int
        fun only(value: Int): Int
    }
    interface Right<T> {
        fun shared(): Int
        val size: Int
        operator fun plus(other: Int): Int
        operator fun get(index: Int): Int
        operator fun invoke(): Int
        fun put(item: T): Int
        fun only(value: String): Int
    }
    interface Joined : Left<String>, Right<String>
    interface Deeper : Joined
    interface Third { val size: Int }
    interface Triple : Joined, Third
    interface Own : Joined { override fun shared(): Int }
    interface Beside { fun shared(): Int }
    interface Nearest : Own, Beside
    open class Base { fun label(): Int = 1 }
    interface Named { fun label(): Int }
    class Labelled : Base(), Named
    fun based(labelled: Labelled) = labelled.label()
    fun member(joined: Joined) = joined.shared()
    fun deeper(deeper: Deeper) = deeper.shared()
    fun value(joined: Joined) = joined::shared
    fun Joined.receiver() = shared()
    fun sized(joined: Joined) = joined.size
    fun sum(joined: Joined) = joined.size + 1
    fun sizeValue(): (Joined) -> Int = Joined::size
    fun triple(triple: Triple) = triple.size
    fun added(joined: Joined) = joined + 1
    fun indexed(joined: Joined) = joined[0]
    fun invoked(joined: Joined) = joined()
    fun putBoth(joined: Joined) = joined.put("a")
    fun onlyLeft(joined: Joined) = joined.only(1)
    fun onlyRight(joined: Joined) = joined.only("a")
    fun overridden(own: Own) = own.shared()
    interface PassLeft<T> { fun pass(item: T): Int }
    interface PassRight<T> { fun pass(item: T): Int }
    interface PassBoth<T> : PassLeft<T>, PassRight<T>
    open class Passed<T>(both: PassBoth<T>) : PassBoth<T> by both
    class Under(both: PassBoth<String>) : Passed<String>(both)
    interface Single { fun alone(): Int }
    class Alone(single: Single) : Single by single
    fun passed(passed: Passed<String>) = passed.pass("a")
    fun under(under: Under) = under.pass("a")
    class Inner(both: PassBoth<String>) : PassBoth<String> by both { fun inside() = pass("a") }
    class Lone(single: JavaSingle) : JavaSingle by single
    fun lone(lone: Lone) = lone.lonely()
    fun alone(alone: Alone) = alone.alone()
    fun nearest(nearest: Nearest) = nearest.shared()
    interface HeldLeft { fun held(): Int }
    interface HeldRight { fun held(): Int }
    interface HeldBoth : HeldLeft, HeldRight
    fun bound(both: HeldBoth): () -> Int = both::held
    fun unbound(): (HeldBoth) -> Int = HeldBoth::held
    interface LocalLeft { fun twice(): Int }
    interface LocalRight { fun twice(): Int }
    interface Emitter { fun emit(value: String): Int }
    fun local(): Int {
        open class Generic<T> { fun emit(value: T) = 1 }
        class Text : Generic<String>()
        abstract class Both : LocalLeft, LocalRight
        fun both(value: Both) = value.twice()
        return Text().emit("x") + Generic<String>().emit("y")
    }
    class Opened(open: OpenBoth, each: EachBoth) : OpenBoth by open, EachBoth by each
    fun kotlinTwin(both: JavaBoth) = both.twin()
    fun kotlinTitle(both: JavaBoth) = both.title
    """
        .trimIndent()

private val JAVA =
    """
    package consumer;
    import java.util.Iterator;
    import java.util.List;
    import java.util.function.IntSupplier;
    import java.util.function.ToIntBiFunction;
    import java.util.function.ToIntFunction;
    interface JavaLeft { int twin(); String getTitle(); }
    interface JavaRight { int twin(); String getTitle(); }
    interface JavaBoth extends JavaLeft, JavaRight { }
    interface OpenLeft extends AutoCloseable { void close(); }
    interface OpenRight { void close(); }
    interface OpenBoth extends OpenLeft, OpenRight { }
    class OpenBase { public void close() { } }
    interface OpenName extends AutoCloseable { void close(); }
    class OpenMixed extends OpenBase implements OpenName { }
    class OpenOwn implements OpenBoth { public void close() { } }
    interface EachLeft extends Iterable<String> { Iterator<String> iterator(); }
    interface EachRight { Iterator<String> iterator(); }
    interface EachBoth extends EachLeft, EachRight { }
    interface BoundLeft { int tied(); }
    interface BoundRight { int tied(); }
    interface BoundBoth extends BoundLeft, BoundRight { }
    interface KeptLeft { int kept(); }
    interface KeptRight { int kept(); }
    interface KeptBoth extends KeptLeft, KeptRight { }
    class Copied { public Object clone() { return this; } public int hashCode() { return 1; } }
    interface JavaSingle { int lonely(); }
    interface JavaFirst { int bound(); }
    interface JavaSecond { int bound(); }
    class Uses {
        int javaMember(Joined joined) { return joined.shared(); }
        IntSupplier javaValue(Deeper deeper) { return deeper::shared; }
        int javaSize(Joined joined) { return joined.getSize(); }
        int javaTriple(Triple triple) { return triple.getSize(); }
        int javaPut(Joined joined) { return joined.put("a"); }
        int javaBased(Labelled labelled) { return labelled.label(); }
        int javaOverridden(Own own) { return own.shared(); }
        int javaPassed(Passed<String> passed) { return passed.pass("a"); }
        int javaUnder(Under under) { return under.pass("a"); }
        int javaAlone(Alone alone) { return alone.alone(); }
        int javaLone(Lone lone) { return lone.lonely(); }
        int javaNearest(Nearest nearest) { return nearest.shared(); }
        int twins(JavaBoth both) { return both.twin(); }
        IntSupplier twinValue(JavaBoth both) { return both::twin; }
        ToIntFunction<JavaBoth> twinUnbound() { return JavaBoth::twin; }
        ToIntFunction<Labelled> javaLabel() { return Labelled::label; }
        ToIntBiFunction<Passed<String>, String> javaPass() { return Passed<String>::pass; }
        void resource(OpenBoth both) { try (OpenBoth open = both) { open.hashCode(); } }
        void resourceName(OpenBoth both) { try (both) { both.hashCode(); } }
        void inherited(OpenMixed both) { try (both) { both.hashCode(); } }
        void overridden(OpenOwn both) { try (both) { both.hashCode(); } }
        void delegated(Opened both) { try (both) { for (String each : both) { each.length(); } } }
        <T extends OpenBoth> void resourceBound(T both) { try (both) { both.hashCode(); } }
        void closed(OpenBoth both) { both.close(); }
        void passedOn(Opened both) { both.close(); }
        void loop(EachBoth both) { for (String each : both) { each.length(); } }
        <T extends EachBoth> void loopBound(T both) { for (String each : both) { each.length(); } }
        void loopWildcard(List<? extends EachBoth> all) { for (String each : all.get(0)) { each.length(); } }
        <T extends BoundBoth> int parameter(T both) { return both.tied(); }
        <T extends KeptBoth> IntSupplier parameterValue(T both) { return both::kept; }
        <T extends KeptBoth> ToIntFunction<T> parameterUnbound() { return T::kept; }
        <T extends Runnable & BoundBoth> int second(T both) { return both.tied(); }
        <S extends BoundBoth, T extends S> int nested(T both) { return both.tied(); }
        int wildcard(List<? extends BoundBoth> all) { return all.get(0).tied(); }
        int cast(Object any) { return ((Runnable & BoundBoth) any).tied(); }
        int unbounded(Holder<?> holder) { return holder.held.tied(); }
        Object copy(Copied copied) { return copied.clone(); }
        int copies(int[] numbers, Copied[] all) { return numbers.clone().length + all.clone().length; }
        int hashes(int[] numbers, Copied[] all) { return numbers.hashCode() + all.hashCode(); }
        Copied[] copied(List<? extends Copied[]> all) { return all.get(0).clone(); }
        int constant() { return Kept.OWN.kept(); }
        String titles(JavaBoth both) { return both.getTitle(); }
        <T extends JavaFirst & JavaSecond> int bounded(T both) { return both.bound(); }
    }
    class Holder<T extends BoundBoth> { T held; int field() { return held.tied(); } }
    enum Kept implements KeptBoth { OWN { public int kept() { return 1; } } }
    class KeptOwn implements KeptLeft { KeptOwn(int value) { } public int kept() { return 1; } }
    abstract class Passing implements KeptBoth { Object argument() { return new KeptOwn(kept()) { }; } }
    abstract class Inside implements Joined { int javaInside() { return shared(); } }
    """
        .trimIndent()
