package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

/**
 * A class name that stands for the class's companion, as in `Verdict.error(1)` or `Gateway("prod")`, is a use of the
 * class: the name is written there, and the compiler resolves it through the class. Such a use has its own context,
 * because the call binds to the companion. A companion member that a site names without the class is not a use.
 */
class NativeCompanionNameReferenceTest : NativeReferenceFixtureTest() {
    override val fixtureSdkName = "companion-name-reference-jdk"

    override fun runInDispatchThread() = false

    fun testAClassNameBeforeACompanionMemberIsAUseOfTheClass() {
        assertEquals(
            listOf(
                use("import proof.Verdict\n", "IMPORT", "Verdict"),
                use("import proof.Verdict.Companion", "IMPORT", "Verdict"),
                use("Verdict.error(1)", "COMPANION"),
                use("Verdict.Companion.error(2)", "CODE"),
                use("Verdict.error(4)", "COMPANION"),
                use("Verdict): Gateway?", "TYPE"),
            ),
            callerUses("Verdict"),
        )
    }

    fun testAClassNameThatInvokesItsCompanionIsAUseOfTheClass() {
        assertEquals(
            listOf(
                use("import proof.Gateway", "IMPORT", "Gateway"),
                use("Gateway(\"prod\")", "COMPANION"),
                use("Gateway?", "TYPE"),
            ),
            callerUses("Gateway"),
        )
    }

    /** `Gateway("prod")` calls `invoke`, not a constructor, so the class has no caller there. */
    fun testACompanionInvocationIsNotACallerOfTheClass() {
        val compilation = runBlocking { fixture { it.named("Gateway") }.read(RelationMeaning.Callers) }
        assertTrue("received $compilation", compilation is RelationCompilation.Complete)
        assertEquals(
            listOf("invoke"),
            (compilation as RelationCompilation.Complete).batch.facts.map { it.source.name.value },
        )
    }

    /** The member's own answer keeps every call, with or without the class name. */
    fun testTheCompanionMemberKeepsItsUses() {
        assertEquals(
            listOf(
                use("Companion.error\nimport", "IMPORT", "error"),
                use("Verdict.error(1)", "CODE", "error"),
                use("Companion.error(2)", "CODE", "error"),
                use("= error(3)", "CODE", "error"),
                use("Verdict.error(4)", "CODE", "error"),
            ),
            callerUses(CALLER_SOURCE) { file ->
                file.collectDescendantsOfType<KtNamedFunction>().single { it.name == "error" }
            },
        )
    }

    /**
     * A companion that carries its class's name leaves `Twin.member()` with two readings of `Twin`. The proof does not
     * tell them apart, so the occurrence qualifies the answer instead of leaving it.
     */
    fun testACompanionNamedAsItsClassStaysUnproven() {
        lateinit var fixture: NativeReferenceFixture
        ApplicationManager.getApplication().invokeAndWait {
            fixture =
                prepareReferenceFixture(
                    "package proof\nclass Twin { companion object Twin { fun make() = 1 } }\n",
                    "package consumer\nfun twin() = proof.Twin.make()\n",
                )
        }
        when (val compilation = runBlocking { fixture.read(RelationMeaning.References) }) {
            is RelationCompilation.Qualified ->
                assertEquals(setOf(RelationLimitation.UNRESOLVED_TARGET), compilation.coverage.limitations)
            is RelationCompilation.Complete,
            is RelationCompilation.Rejected -> fail("Expected a qualified read, received $compilation")
        }
    }

    /** An import alias of the class stands for the companion as the class's own name does. */
    fun testAnImportAliasBeforeACompanionMemberIsAUseOfTheClass() {
        val caller =
            "package consumer\nimport proof.Verdict as Ruling\nfun aliased(value: Ruling) = Ruling.error(value.code)\n"
        assertEquals(
            listOf(
                caller.indexOf("Verdict") to "ALIASED_IMPORT",
                caller.indexOf("Ruling)") to "TYPE",
                caller.indexOf("Ruling.error") to "COMPANION",
            ),
            callerUses(caller) { it.named("Verdict") },
        )
    }

    /** A link names the class before a companion member as code does. The link text needs no `Companion`. */
    fun testAClassNameInALinkToACompanionMemberIsAUseOfTheClass() {
        val caller =
            """
            package consumer
            /** A [proof.Verdict.code], a [proof.Verdict.error] and a [proof.Verdict.Companion.error]. */
            fun documented() = 0
            """
                .trimIndent()
        assertEquals(
            listOf(
                caller.indexOf("Verdict.code") to "CODE",
                caller.indexOf("Verdict.error") to "COMPANION",
                caller.indexOf("Verdict.Companion") to "CODE",
            ),
            callerUses(caller) { it.named("Verdict") },
        )
    }

    fun testAnImportAliasInALinkToACompanionMemberIsAUseOfTheClass() {
        val caller =
            """
            package consumer
            import proof.Verdict as Ruling
            /** A [Ruling.code] and a [Ruling.error]. */
            fun documented() = 0
            """
                .trimIndent()
        assertEquals(
            listOf(
                caller.indexOf("Verdict") to "ALIASED_IMPORT",
                caller.indexOf("Ruling.code") to "CODE",
                caller.indexOf("Ruling.error") to "COMPANION",
            ),
            callerUses(caller) { it.named("Verdict") },
        )
    }

    /** An import can give the companion itself another name. That name is a use of the companion only. */
    fun testAnImportAliasOfTheCompanionIsNoUseOfTheClass() {
        val caller =
            """
            package consumer
            import proof.Verdict.Companion as Factory
            /** A [Factory.error]. */
            fun documented() = Factory.error(1)
            """
                .trimIndent()
        assertEquals(listOf(caller.indexOf("Verdict") to "ALIASED_IMPORT"), callerUses(caller) { it.named("Verdict") })
    }

    /** An alias holds for a name without a qualifier. A qualified name still names the class. */
    fun testAnImportAliasOfTheCompanionLeavesAQualifiedNameOfTheClass() {
        val caller =
            """
            package consumer
            import proof.Verdict.Companion as Verdict
            /** A [proof.Verdict.error] and a [Verdict.error]. */
            fun documented() = listOf(proof.Verdict.error(1), Verdict.error(1))
            """
                .trimIndent()
        assertEquals(
            listOf(
                caller.indexOf("Verdict.Companion") to "ALIASED_IMPORT",
                caller.indexOf("Verdict.error]") to "COMPANION",
                caller.indexOf("Verdict.error(1)") to "COMPANION",
            ),
            callerUses(caller) { it.named("Verdict") },
        )
    }

    private fun callerUses(className: String): List<Pair<Int, String>> =
        callerUses(CALLER_SOURCE) { it.named(className) }

    private fun callerUses(caller: String, select: (KtFile) -> KtNamedDeclaration): List<Pair<Int, String>> {
        val fixture = fixture(caller, select)
        val compilation = runBlocking { fixture.read(RelationMeaning.References) }
        assertTrue("received $compilation", compilation is RelationCompilation.Complete)
        return (compilation as RelationCompilation.Complete)
            .batch
            .referenceOccurrences
            .filter { it.occurrence.file.toString().contains("Caller.kt") }
            .map { it.occurrence.range.startInclusive to it.context.name }
            .sortedBy { it.first }
    }

    private fun fixture(
        caller: String = CALLER_SOURCE,
        select: (KtFile) -> KtNamedDeclaration,
    ): NativeReferenceFixture {
        lateinit var fixture: NativeReferenceFixture
        ApplicationManager.getApplication().invokeAndWait {
            fixture = prepareReferenceFixture(TARGET_SOURCE, caller, select)
        }
        return fixture
    }
}

private fun KtFile.named(name: String): KtNamedDeclaration =
    declarations.filterIsInstance<KtNamedDeclaration>().single { it.name == name }

/** The offset of [name] inside the one occurrence of [marker] in the caller, with the context expected there. */
private fun use(marker: String, context: String, name: String = marker): Pair<Int, String> {
    val offset = CALLER_SOURCE.indexOf(marker)
    check(offset >= 0 && CALLER_SOURCE.indexOf(marker, offset + 1) < 0) { "marker must occur once: $marker" }
    return offset + marker.indexOf(name) to context
}

private val TARGET_SOURCE =
    """
    package proof
    class Verdict private constructor(val code: Int) {
        companion object {
            fun error(code: Int): Verdict = Verdict(code)
        }
    }
    class Gateway private constructor(val env: String) {
        companion object {
            operator fun invoke(env: String): Gateway = Gateway(env.trim())
        }
    }
    """
        .trimIndent()

private val CALLER_SOURCE =
    """
    package consumer
    import proof.Verdict
    import proof.Verdict.Companion.error
    import proof.Gateway
    fun short() = Verdict.error(1)
    fun explicit() = Verdict.Companion.error(2)
    fun imported() = error(3)
    fun chained() = listOf(Verdict.error(4).code)
    fun invoked() = Gateway("prod")
    fun typed(value: Verdict): Gateway? = null
    """
        .trimIndent()
