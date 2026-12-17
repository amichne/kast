package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtNamedDeclaration

/**
 * An enum entry with arguments calls its enum's constructor. The call has no callee text: the compiler's reference is
 * empty, so the use is anchored to the entry's argument list.
 */
class NativeEnumConstructorReferenceTest : NativeReferenceFixtureTest() {
    override val fixtureSdkName = "enum-constructor-reference-jdk"

    override fun runInDispatchThread() = false

    fun testReferencesOfAnEnumConstructorAreTheArgumentListsOfItsEntries() {
        lateinit var fixture: NativeReferenceFixture
        ApplicationManager.getApplication().invokeAndWait {
            fixture =
                prepareReferenceFixture(TARGET_SOURCE, CALLER_SOURCE) { file ->
                    file.declarations.filterIsInstance<KtClass>().single { it.name == "Mode" }.primaryConstructor
                        as KtNamedDeclaration
                }
        }
        val compilation = runBlocking { fixture.read(RelationMeaning.References) }
        assertTrue(
            "Enum constructor references must be complete, received $compilation",
            compilation is RelationCompilation.Complete,
        )
        assertEquals(
            listOf(TARGET_SOURCE.indexOf("(1)"), TARGET_SOURCE.indexOf("(2)")),
            (compilation as RelationCompilation.Complete)
                .batch
                .referenceOccurrences
                .map { it.occurrence.range.startInclusive }
                .sorted(),
        )
    }
}

// Two entries call Mode's constructor, and Twin's entry of the same name calls Twin's.
private const val TARGET_SOURCE =
    "package proof\n" +
        "enum class Mode(val weight: Int) { light(1), heavy(2) }\n" +
        "enum class Twin(val weight: Int) { light(3) }\n"

private const val CALLER_SOURCE = "package consumer\nimport proof.Mode\nfun caller(): Int = Mode.light.weight\n"
