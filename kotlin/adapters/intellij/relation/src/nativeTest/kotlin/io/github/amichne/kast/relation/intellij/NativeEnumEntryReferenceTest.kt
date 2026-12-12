package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtNamedDeclaration

/**
 * An enum entry is an exact compiler subject. Its references are the uses that resolve to that entry; the same name in
 * another enum is a different symbol.
 */
class NativeEnumEntryReferenceTest : NativeReferenceFixtureTest() {
    override val fixtureSdkName = "enum-entry-reference-jdk"

    override fun runInDispatchThread() = false

    fun testReferencesOfAnEnumEntryAreTheUsesOfThatEntry() {
        lateinit var fixture: NativeReferenceFixture
        ApplicationManager.getApplication().invokeAndWait {
            fixture =
                prepareReferenceFixture(TARGET_SOURCE, CALLER_SOURCE) { file ->
                    file.declarations
                        .filterIsInstance<KtClass>()
                        .single { it.name == "Mode" }
                        .declarations
                        .single { it.name == "target" } as KtNamedDeclaration
                }
        }
        val compilation = runBlocking { fixture.read(RelationMeaning.References) }
        assertTrue(
            "Enum entry references must be complete, received $compilation",
            compilation is RelationCompilation.Complete,
        )
        assertEquals(
            Regex("""Mode\.target""").findAll(CALLER_SOURCE).map { it.range.first + "Mode.".length }.toList(),
            (compilation as RelationCompilation.Complete)
                .batch
                .referenceOccurrences
                .map { it.occurrence.range.startInclusive }
                .sorted(),
        )
    }
}

private const val TARGET_SOURCE = "package proof\nenum class Mode { target, other }\nenum class Twin { target }\n"

// Two uses name Mode.target. Twin.target and Mode.other are different entries.
private val CALLER_SOURCE =
    """
    package consumer
    import proof.Mode
    import proof.Twin
    fun caller(): Int = listOf(Mode.target, Twin.target, Mode.other).size
    fun named(mode: Mode): Boolean = when (mode) { Mode.target -> true; Mode.other -> false }
    """
        .trimIndent()
