package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.vfs.findPsiFile
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import org.jetbrains.kotlin.psi.KtNamedDeclaration

/**
 * `missing()` has no declaration, as when a build generates it later. Each Kotlin use of its result can name a member,
 * also where the use is an operator without the name.
 */
class NativeKotlinUnresolvedUseTest : NativeConventionFixture() {
    override val fixtureSdkName = "kotlin-unresolved-use-jdk"

    fun testAUseThatDependsOnAnUnresolvedValueKeepsTheReadOpen() {
        val fixture = conventionFixture(SOURCE)
        val expected =
            mapOf(
                "read" to 1,
                "written" to 1,
                "applied" to 1,
                "infixed" to 1,
                "extended" to 1,
                "extension" to 1,
                "referenced" to 1,
                "overloaded" to 1,
                "topOverloaded" to 1,
                "plus" to 1,
                "contains" to 1,
                "get" to 1,
                "component1" to 2,
                "not" to 1,
                "iterator" to 1,
                "around" to 1,
            )
        val failures = expected.mapNotNull { (name, open) ->
            val read = fixture.read(name, RelationMeaning.References)
            val seen = (read as? RelationCompilation.Qualified)?.openSites()
            if (seen == open) null else "$name: $read"
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
        val invoke = fixture.read("invoke", RelationMeaning.References)
        // `missing()(1)`, and `missing` itself, which can be a value.
        assertTrue("$invoke", invoke is RelationCompilation.Qualified)
    }

    fun testAProvenSiteDoesNotKeepTheReadOpen() {
        val fixture = conventionFixture(SOURCE)
        val expected = mapOf("unused" to 0, "single" to 1, "minus" to 0, "local" to 0, "typed" to 1, "outside" to 0)
        val failures = expected.mapNotNull { (name, uses) ->
            val read = fixture.read(name, RelationMeaning.References)
            val seen = (read as? RelationCompilation.Complete)?.batch?.referenceOccurrences?.size
            if (seen == uses) null else "$name: $read"
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    fun testCallersKeepOperatorSitesOpen() {
        val fixture = conventionFixture(SOURCE)
        for (name in listOf("plus", "infixed", "get")) {
            val read = fixture.read(name, RelationMeaning.Callers)
            assertEquals("$name: $read", 1, (read as? RelationCompilation.Qualified)?.openSites())
        }
    }

    private fun RelationCompilation.Qualified.openSites(): Int {
        assertEquals(setOf(RelationLimitation.UNRESOLVED_TARGET), coverage.limitations)
        return batch.omissions.sumOf { it.samples.locations.size }
    }

    /** The first declaration with this name in the source. */
    private fun NativeReferenceFixture.read(name: String, meaning: RelationMeaning): RelationCompilation =
        relation(meaning) {
            PsiTreeUtil.findChildrenOfType(callerFile.findPsiFile(project), KtNamedDeclaration::class.java)
                .filterIsInstance<PsiNamedElement>()
                .first { it.name == name }
        }
}

private val SOURCE =
    """
    package consumer
    class Target(val read: Int) {
        var written: Int = 0
        var applied: Int = 0
        var unused: Int = 0
        var local: Int = 0
        var typed: Int = 0
        infix fun infixed(other: Int): Int = other
        fun referenced(): Int = 1
        fun overloaded(value: Int): Int = value
        fun overloaded(value: String): Int = 1
        fun single(value: Any?): Int = 1
        fun around(): Int = 1
        fun outside(): Int = 1
        operator fun plus(other: Int): Target = this
        operator fun minus(other: Int): Target = this
        operator fun contains(other: Int): Boolean = true
        operator fun get(index: Int): Int = index
        operator fun component1(): Int = 1
        operator fun not(): Boolean = true
        operator fun iterator(): Steps = Steps()
        operator fun invoke(value: Int): Int = value
    }
    class Steps { operator fun hasNext(): Boolean = false; operator fun next(): Int = 1 }
    class Other { var typed: Int = 0; var unused: Int = 0 }
    val Target.extended: Int get() = 1
    fun Target.extension(): Int = 1
    fun topOverloaded(value: Int): Int = value
    fun topOverloaded(value: String): Int = 1

    fun uses(target: Target, other: Other) {
        missing().read
        missing().written = 1
        missing().apply { applied = 1 }
        missing() infixed 1
        missing().extended
        missing().extension()
        missing()::referenced
        target.overloaded(missing())
        topOverloaded(missing())
        target.single(missing())
        missing() + 1
        1 in missing()
        missing()[0]
        val (first) = missing()
        missing().let { (one) -> one }
        !missing()
        for (each in missing()) { each }
        missing()(1)
        val local = 1
        missing().apply { local }
        target.typed
        other.typed
        other.unused
        outside()
    }
    class Unread : Missing() { fun runs() = around() }
    """
        .trimIndent()
