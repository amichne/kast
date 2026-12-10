package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiNamedElement
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationCompilerRejection
import io.github.amichne.kast.relation.contract.RelationMeaning
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction

/** Only a function or a property takes part in overriding; a type asked for its overrides is a request to correct. */
class NativeOverridesSubjectKindTest : NativeConventionFixture() {
    override val fixtureSdkName = "overrides-subject-kind-jdk"

    fun testOverridesOfATypeIsAnUnsupportedSubject() {
        val fixture = conventionFixture(HIERARCHY)
        val result = fixture.relation(RelationMeaning.Overrides) { declaration<KtClassOrObject>(fixture, "Store") }
        assertEquals(RelationCompilation.Rejected(RelationCompilerRejection.UNSUPPORTED_SUBJECT), result)
    }

    fun testOverridesOfAFunctionAndInheritorsOfATypeStillAnswer() {
        val fixture = conventionFixture(HIERARCHY)
        assertEquals(
            listOf("save"),
            complete(fixture.relation(RelationMeaning.Overrides) { declaration<KtNamedFunction>(fixture, "save") }),
        )
        assertEquals(
            listOf("DiskStore"),
            complete(fixture.relation(RelationMeaning.Inheritors) { declaration<KtClassOrObject>(fixture, "Store") }),
        )
    }

    private fun complete(result: RelationCompilation): List<String> {
        assertTrue("Expected a complete read, received $result", result is RelationCompilation.Complete)
        return (result as RelationCompilation.Complete).batch.facts.map { it.source.name.value }
    }

    private inline fun <reified Declaration : PsiNamedElement> declaration(
        fixture: NativeReferenceFixture,
        name: String,
    ): PsiNamedElement =
        PsiTreeUtil.collectElementsOfType(psiManager.findFile(fixture.callerFile) as KtFile, Declaration::class.java)
            .first { it.name == name }
}

private val HIERARCHY =
    """
    package consumer
    interface Store { fun save(key: String) }
    class DiskStore : Store { override fun save(key: String) {} }
    """
        .trimIndent()
