package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiNamedElement
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction

/** K2's upward hierarchy authority is tested independently of the downward definitions index. */
class NativeSupersRelationTest : NativeConventionFixture() {
    override val fixtureSdkName = "supers-relation-jdk"

    fun testCallableAndClassSupersAreTransitiveAndComplete() {
        val fixture = conventionFixture(HIERARCHY)

        assertSupers(fixture, function(fixture, "LegacyStore", "save"), setOf("save"))
        assertSupers(fixture, function(fixture, "BaseStore", "load"), setOf("load"))
        assertSupers(fixture, function(fixture, "DiskStore", "save"), setOf("save"))
        assertSupers(fixture, function(fixture, "Store", "save"), emptySet())
        assertSupers(fixture, classlike(fixture, "LegacyStore"), setOf("BaseStore", "Store"))
        assertSupers(fixture, classlike(fixture, "DiskStore"), setOf("Store"))
    }

    private fun function(fixture: NativeReferenceFixture, owner: String, name: String): () -> PsiNamedElement = {
        val file = psiManager.findFile(fixture.callerFile) as KtFile
        PsiTreeUtil.collectElementsOfType(file, KtNamedFunction::class.java).single {
            it.name == name && PsiTreeUtil.getParentOfType(it, KtClassOrObject::class.java)?.name == owner
        }
    }

    private fun classlike(fixture: NativeReferenceFixture, name: String): () -> PsiNamedElement = {
        val file = psiManager.findFile(fixture.callerFile) as KtFile
        PsiTreeUtil.collectElementsOfType(file, KtClassOrObject::class.java).single { it.name == name }
    }

    private fun assertSupers(
        fixture: NativeReferenceFixture,
        subject: () -> PsiNamedElement,
        expected: Set<String>,
    ) {
        val result = fixture.relation(RelationMeaning.Supers, subject)
        assertTrue("Expected a complete supers read, received $result", result is RelationCompilation.Complete)
        assertEquals(
            expected,
            (result as RelationCompilation.Complete).batch.facts.map { it.source.name.value }.toSet(),
        )
    }
}

private val HIERARCHY =
    """
    package consumer
    interface Store {
        fun save(key: String)
        fun load(key: String): String
    }
    class DiskStore : Store {
        override fun save(key: String) {}
        override fun load(key: String) = key
    }
    abstract class BaseStore : Store {
        override fun load(key: String) = ""
    }
    class LegacyStore : BaseStore() {
        override fun save(key: String) {}
    }
    """
        .trimIndent()
