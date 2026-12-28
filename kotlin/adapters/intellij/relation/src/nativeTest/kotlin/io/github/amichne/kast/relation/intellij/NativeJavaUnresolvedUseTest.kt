package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.vfs.findPsiFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiField
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty

/**
 * `Holder` has no `getLeaf`, `getLeaves` or `getCount` in its source, as when an annotation processor generates them.
 * Each Java use that depends on such a name keeps the read open, and every other read stays complete.
 */
class NativeJavaUnresolvedUseTest : NativeConventionFixture() {
    override val fixtureSdkName = "java-unresolved-use-jdk"

    fun testAUseThatDependsOnAnUnresolvedNameKeepsTheReadOpen() {
        val fixture = fixture()
        val expected =
            mapOf(
                "byCall" to 1,
                "byVar" to 1,
                "byLoop" to 1,
                "byLambda" to 1,
                "byInferred" to 1,
                "byReferenceVariable" to 1,
                "byField" to 1,
                "byArgument(int)" to 1,
                "byArgument(String)" to 1,
                "byObject(Object)" to 1,
                "byObject(String)" to 1,
                "decided(String,Object)" to 1,
                "toString" to 1,
                "inherited" to 1,
                "imported(int)" to 1,
            )
        val failures = expected.mapNotNull { (name, open) ->
            val read = fixture.read(RelationMeaning.References) { fixture.java(name) }
            val seen = (read as? RelationCompilation.Qualified)?.openSites()
            if (seen == open) null else "$name: $read"
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    fun testACallThatFitsNoOverloadKeepsTheReadOfEachOtherOverloadOpen() {
        val fixture = fixture()
        val open =
            listOf(
                "failed(int)",
                "failed(String,String)",
                "closest(String,String)",
                "applied(int,int)",
                "spread(int...)",
                "spread(String,String)",
                "bound(V,V)",
                "bound(String,int)",
                "listed(int)",
                "joined(int)",
                "nested(int)",
                "placed(int)",
            )
        val left =
            listOf(RelationMeaning.References, RelationMeaning.Callers).flatMap { meaning ->
                open.filterNot { name -> fixture.read(meaning) { fixture.java(name) }.isOpenAtOneSite() }
            }
        // Java selects `closest(int)` for `closest("text")`, because no other overload takes one argument.
        val used = listOf("closest(int)", "applied(String)", "alone").filterNot { fixture.completeUses(it) == 1 }
        assertEquals(emptyList<String>(), left + used)
    }

    fun testACallThatCanBelongToAnUnreadClassLeavesNoOtherOverloadOpen() {
        val fixture = fixture()
        val unused = listOf("wide(int)", "apart(int)", "strewn(int)", "taken(String,String)")
        assertEquals(
            emptyList<String>(),
            unused.filterNot { fixture.completeUses(it) == 0 },
        )
        // `new Branch()` can be a `Stem` through the superclass that Java cannot read.
        val taken = fixture.read(RelationMeaning.References) { fixture.java("taken(Stem)") }
        assertTrue("$taken", taken.isOpenAtOneSite())
    }

    fun testAConstructionThatDependsOnAnUnresolvedArgumentKeepsTheReadOpen() {
        val fixture = fixture()
        for (signature in listOf("Box(int)", "Box(String)")) {
            val read = fixture.read(RelationMeaning.References) { fixture.java(signature) }
            // `new Box(open)`, `Box::new` is resolved, and `super(open)` in a subclass.
            assertEquals("$signature: $read", 2, (read as? RelationCompilation.Qualified)?.openSites())
        }
    }

    fun testAProvenSiteDoesNotKeepTheReadOpen() {
        val fixture = fixture()
        val expected =
            mapOf(
                "unused" to 0,
                "single" to 1,
                "size" to 1,
                "decided(int,Object)" to 0,
                // A Javadoc link and an array name the class, and neither can call its constructor.
                "Crate()" to 1,
                // The receiver takes its type from `Pair.of(grade)`, which names a class that has no type.
                "grade" to 0,
            )
        val failures = expected.mapNotNull { (name, uses) ->
            val read = fixture.read(RelationMeaning.References) { fixture.java(name) }
            val seen = (read as? RelationCompilation.Complete)?.batch?.referenceOccurrences?.size
            if (seen == uses) null else "$name: $read"
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    fun testCallersKeepTheSameSitesOpen() {
        val fixture = fixture()
        for (name in listOf("byCall", "byVar", "byArgument(int)")) {
            val read = fixture.read(RelationMeaning.Callers) { fixture.java(name) }
            assertEquals("$name: $read", 1, (read as? RelationCompilation.Qualified)?.openSites())
        }
        val unused = fixture.read(RelationMeaning.Callers) { fixture.java("unused") }
        assertTrue("$unused", unused is RelationCompilation.Complete)
    }

    fun testAKotlinDeclarationIsOpenThroughItsJavaNames() {
        val fixture = fixture()
        for (name in listOf("run", "kept", "changed")) {
            val read = fixture.read(RelationMeaning.References) { fixture.kotlin(name) }
            assertEquals("$name: $read", 1, (read as? RelationCompilation.Qualified)?.openSites())
        }
        val still = fixture.read(RelationMeaning.References) { fixture.kotlin("still") }
        assertTrue("$still", still is RelationCompilation.Complete)
    }

    private fun NativeReferenceFixture.completeUses(name: String): Int? =
        (read(RelationMeaning.References) { java(name) } as? RelationCompilation.Complete)
            ?.batch
            ?.referenceOccurrences
            ?.size

    private fun RelationCompilation.isOpenAtOneSite(): Boolean =
        (this as? RelationCompilation.Qualified)?.openSites() == 1

    private fun RelationCompilation.Qualified.openSites(): Int {
        assertEquals(setOf(RelationLimitation.UNRESOLVED_TARGET), coverage.limitations)
        return batch.omissions.sumOf { it.samples.locations.size }
    }

    private fun NativeReferenceFixture.read(meaning: RelationMeaning, subject: () -> PsiNamedElement) =
        relation(meaning, subject)

    private fun NativeReferenceFixture.kotlin(name: String): PsiNamedElement =
        PsiTreeUtil.findChildrenOfType(callerFile.findPsiFile(project), KtDeclaration::class.java)
            .filter { it is KtNamedFunction || it is KtProperty || it is KtParameter }
            .filterIsInstance<PsiNamedElement>()
            .single { it.name == name }

    /** A member of `Leaf.java` by name, or by name and parameter types where the name has overloads. */
    private fun NativeReferenceFixture.java(name: String): PsiNamedElement {
        val file = callerFile.parent.findFileByRelativePath("consumer/Leaf.java")?.findPsiFile(project)
        return PsiTreeUtil.findChildrenOfType(file, PsiMember::class.java)
            .filter { it is PsiMethod || it is PsiField }
            .filterIsInstance<PsiNamedElement>()
            .single { member -> if ('(' in name) member.signature() == name else member.name == name }
    }

    private fun PsiNamedElement.signature(): String {
        val parameters = (this as? PsiMethod)?.parameterList?.parameters.orEmpty().map { it.type.presentableText }
        return "$name(${parameters.joinToString(",")})"
    }

    private fun fixture(): NativeReferenceFixture {
        val fixture = conventionFixture(KOTLIN)
        ApplicationManager.getApplication().invokeAndWait {
            WriteCommandAction.runWriteCommandAction(project) {
                val directory = fixture.callerFile.parent.createChildDirectory(this, "consumer")
                directory.createChildData(this, "Leaf.java").setBinaryContent(LEAF.toByteArray())
                directory.createChildData(this, "Use.java").setBinaryContent(USE.toByteArray())
                directory.createChildData(this, "Fails.java").setBinaryContent(FAILS.toByteArray())
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        return fixture
    }
}

private val KOTLIN =
    """
    package consumer
    class Bud(val kept: Int) {
        var changed: Int = 0
        fun run(): Int = 1
        fun still(): Int = 1
    }
    """
        .trimIndent()

private val LEAF =
    """
    package consumer;
    class Leaf {
        int byField;
        void byCall() { }
        void byVar() { }
        void byLoop() { }
        void byLambda() { }
        void byInferred() { }
        void byReferenceVariable() { }
        void byArgument(int count) { }
        void byArgument(String text) { }
        void byObject(Object value) { }
        void byObject(String text) { }
        void decided(int count, Object value) { }
        void decided(String text, Object value) { }
        static void imported(int count) { }
        static void imported(String text) { }
        void failed(int count) { }
        void failed(String text, String other) { }
        void closest(int count) { }
        void closest(String text, String other) { }
        void alone(int count) { }
        void applied(String text) { }
        void applied(int count, int other) { }
        void spread(int... counts) { }
        void spread(String text, String other) { }
        <V extends Number> void bound(V value, V other) { }
        void bound(String text, int count) { }
        void listed(int count) { }
        void listed(String text, String other) { }
        void joined(int count) { }
        void joined(String text, String other) { }
        static void placed(int count) { }
        static void placed(String text, String other) { }
        void nested(int count) { }
        void nested(String text, String other) { }
        void wide(int count) { }
        void apart(int count) { }
        void apart(String text) { }
        static void strewn(int count) { }
        static void strewn(String text) { }
        void taken(Stem value) { }
        void taken(int count) { }
        void taken(String text, String other) { }
        void single(Object value) { }
        void unused() { }
        int size() { return 1; }
        @Override public String toString() { return ""; }
    }
    class Trunk {
        void inherited() { }
    }
    /** {@link Crate} */
    class Crate {
        Crate() { }
    }
    class Graded implements Grade {
        public void grade() { }
    }
    class Box {
        Box(int count) { }
        Box(String text) { }
        Box(int count, int other) { }
    }
    """
        .trimIndent()

private val USE =
    """
    package consumer;
    import static consumer.Leaf.imported;
    interface Maker<T> { T make(T value); }
    interface Grade { void grade(); }
    class Holder { }
    class Other { void size(int count) { } }
    class Pair<T> {
        Pair(T value) { }
        T get() { return null; }
        static <V> Pair<V> of(V value) { return null; }
        Pair<T> each(Maker<T> maker) { return this; }
    }
    class Branch extends Missing { }
    class Special extends Box {
        Special(Holder holder) { super(holder.getCount()); }
    }
    class Use {
        void uses(Holder holder, Leaf leaf, Other other, Branch branch) {
            holder.getLeaf().byCall();
            var kept = holder.getLeaf();
            kept.byVar();
            for (var each : holder.getLeaves()) { each.byLoop(); }
            holder.getLeaves().forEach(each -> each.byLambda());
            Pair.of(holder.getLeaf()).get().byInferred();
            Pair.of(holder.getLeaf()).each(value -> { value.byReferenceVariable(); return value; });
            int read = holder.getLeaf().byField;
            leaf.byArgument(holder.getCount());
            leaf.byObject(holder.getCount());
            leaf.single(holder.getCount());
            leaf.decided("text", holder.getCount());
            holder.getLeaf().toString();
            other.toString();
            branch.inherited();
            leaf.size();
            other.size(holder.getCount());
            other.unused();
            imported(holder.getCount());
            new Box(holder.getCount());
            holder.getBud().run();
            holder.getBud().getKept();
            holder.getBud().setChanged(1);
        }
        void proven(Grade grade) {
            Pair.of(grade).each(value -> { value.grade(); return value; });
            Crate[] crates = new Crate[1];
            crates[0] = new Crate();
        }
    }
    """
        .trimIndent()

private val FAILS =
    """
    package consumer;
    import static consumer.Leaf.*;
    import static consumer.Leaf.placed;
    import static consumer.Missing.*;
    import static consumer.Missing.gone;
    interface Stem { }
    interface Knot { }
    class Shoot extends Leaf {
        void wide(int count, int other) { }
    }
    class Left extends Leaf implements Knot { }
    class Right extends Leaf implements Knot { }
    class Graft extends Leaf implements MissingFace {
        void run() { apart(1, 2); }
    }
    class Fails {
        void fails(Leaf leaf, java.util.List<? extends Leaf> leaves) {
            leaf.failed(1, 2, 3);
            leaf.closest("text");
            leaf.alone(1, 2);
            leaf.applied(() -> 1);
            leaf.spread("text", 1);
            leaf.bound("text", "other");
            leaves.get(0).listed(1, 2, 3);
            placed(1, 2, 3);
        }
        void joins(boolean first, Left left, Right right) { (first ? left : right).joined(1, 2, 3); }
        void compiles(Holder holder, Shoot shoot, Graft graft, Leaf leaf) {
            shoot.wide(1, 2);
            graft.apart(1, 2);
            holder.getLeaf().apart(1, 2);
            strewn(1, 2);
            leaf.taken(new Branch());
        }
    }
    class Around extends Leaf {
        class Read { void run() { nested(1, 2, 3); } }
        class Unread extends Missing { void run() { apart(1, 2); } }
    }
    """
        .trimIndent()
