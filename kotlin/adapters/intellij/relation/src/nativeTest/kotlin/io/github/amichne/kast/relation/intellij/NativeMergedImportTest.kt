package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.runReadAction
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.IdempotenceChecker
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtNamedDeclaration

/** An import can name a member that an object inherits from two supertypes, and its alias can name each use. */
class NativeMergedImportTest : NativeConventionFixture() {
    override val fixtureSdkName = "merged-import-jdk"

    fun testAnAliasNamesBothDeclarations() {
        for (owner in listOf("Left", "Right")) {
            assertEquals(
                "$owner.go",
                listOf("import consumer.Both.go as run", "fun called() = run()", "fun value() = ::run"),
                lines(RelationMeaning.References, owner, "go"),
            )
            assertEquals("$owner.go", listOf("fun called() = run()"), lines(RelationMeaning.Callers, owner, "go"))
            assertEquals(
                "$owner.to",
                listOf("import consumer.Both.to as onto", "fun infix() = \"a\" onto 1"),
                lines(RelationMeaning.References, owner, "to"),
            )
            assertEquals(
                "$owner.size",
                listOf("import consumer.Both.size as length", "fun sized() = length + 1"),
                lines(RelationMeaning.References, owner, "size"),
            )
        }
    }

    fun testAnImportWithoutAnAliasNamesBothDeclarations() {
        for (owner in listOf("Left", "Right")) assertEquals(
            owner,
            listOf("import consumer.Both.stop", "fun stopped() = stop()"),
            lines(RelationMeaning.References, owner, "stop"),
        )
    }

    fun testTheAliasOfAMergedMemberNamesNoOtherDeclaration() {
        assertEquals(
            listOf("import consumer.Single.go as start"),
            lines(RelationMeaning.References, "Other", "go"),
        )
        assertEquals(emptyList<String>(), lines(RelationMeaning.Callers, "Other", "go"))
    }

    /** The line of each use, in the order of the file. The read must be complete. */
    private fun lines(meaning: RelationMeaning, owner: String, name: String): List<String> {
        val read = fixture.relation(meaning) { declaration(owner, name) }
        val batch = (read as? RelationCompilation.Complete)?.batch ?: error("The read is not complete: $read")
        val occurrences =
            if (meaning == RelationMeaning.References) batch.referenceOccurrences.map { it.occurrence }
            else batch.facts.map { it.occurrence }
        return occurrences
            .map { it.range.startInclusive }
            .sorted()
            .map { start ->
                KOTLIN.substring(0, start).substringAfterLast('\n') + KOTLIN.substring(start).substringBefore('\n')
            }
    }

    private val fixture: NativeReferenceFixture by lazy {
        // Two instances of a merged member are equal for these tests, as in NativeMergedMemberTest.
        IdempotenceChecker.disableRandomChecksUntil(testRootDisposable)
        conventionFixture(KOTLIN)
    }

    private fun declaration(owner: String, name: String): KtNamedDeclaration = runReadAction {
        PsiTreeUtil.findChildrenOfType(psiManager.findFile(fixture.callerFile), KtClass::class.java)
            .single { it.name == owner }
            .declarations
            .filterIsInstance<KtNamedDeclaration>()
            .single { it.name == name }
    }
}

private val KOTLIN =
    """
    package consumer
    import consumer.Both.go as run
    import consumer.Both.size as length
    import consumer.Both.stop
    import consumer.Both.to as onto
    import consumer.Single.go as start
    open class Left {
        fun go(): Int = 1
        fun stop(): Int = 1
        infix fun String.to(other: Int): Int = other
        val size: Int = 1
    }
    interface Right {
        fun go(): Int
        fun stop(): Int
        infix fun String.to(other: Int): Int
        val size: Int
    }
    interface Other { fun go(): Int = 2 }
    object Both : Left(), Right
    object Single : Other
    fun called() = run()
    fun stopped() = stop()
    fun infix() = "a" onto 1
    fun sized() = length + 1
    fun value() = ::run
    """
        .trimIndent()
