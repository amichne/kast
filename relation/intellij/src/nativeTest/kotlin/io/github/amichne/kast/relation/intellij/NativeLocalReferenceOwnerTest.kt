package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationReferenceContext
import io.github.amichne.kast.relation.contract.RelationReferenceOwnership
import io.github.amichne.kast.symbol.contract.CompilerDeclarationAddress
import io.github.amichne.kast.symbol.contract.ExactDeclarationQualifiedIdentity
import kotlinx.coroutines.runBlocking

/** A reference owned by a local declaration keeps that exact owner and names its nearest qualified container. */
class NativeLocalReferenceOwnerTest : NativeReferenceFixtureTest() {
    override val fixtureSdkName = "local-reference-owner-jdk"

    override fun runInDispatchThread() = false

    fun testLocalOwnersKeepTheirExactIdentityBesideTheirQualifiedEnclosingDeclaration() {
        lateinit var fixture: NativeReferenceFixture
        ApplicationManager.getApplication().invokeAndWait {
            fixture = prepareReferenceFixture(TARGET_SOURCE, CALLER_SOURCE)
        }
        val compilation = runBlocking { fixture.read(RelationMeaning.References) }
        assertTrue("every expected reference must be proven: $compilation", compilation is RelationCompilation.Complete)
        val batch = (compilation as RelationCompilation.Complete).batch
        val occurrences = batch.referenceOccurrences.sortedBy { it.occurrence.range.startInclusive }

        assertEquals(
            listOf(
                CALLER_SOURCE.indexOf("Nested"),
                CALLER_SOURCE.indexOf("Nested? = null"),
                CALLER_SOURCE.indexOf("Nested) = value"),
            ),
            occurrences.map { it.occurrence.range.startInclusive },
        )
        assertTrue(batch.omissions.isEmpty())
        assertEquals(
            RelationReferenceOwnership.FileScoped(RelationReferenceContext.IMPORT),
            occurrences.first().ownership,
        )
        val owned = occurrences.drop(1).map { it.ownership as RelationReferenceOwnership.LocalDeclarationOwned }
        // The type use in a local val belongs to that val; the one in an anonymous object member belongs to the member.
        assertEquals(listOf("held", "use"), owned.map { it.local.name.value })
        assertTrue(owned.all { it.local.signature.declarationAddress is CompilerDeclarationAddress.Local })
        // The anonymous object is local too, so the nearest qualified container of both owners is Holder.run.
        assertEquals(
            listOf("consumer.Holder.run", "consumer.Holder.run"),
            owned.map { (it.enclosing.qualifiedIdentity as ExactDeclarationQualifiedIdentity.Available).value },
        )
        // Each edge still starts at the exact local owner.
        assertEquals(
            listOf("held", "use"),
            batch.facts.sortedBy { it.occurrence.range.startInclusive }.map { it.source.name.value },
        )
    }
}

private const val TARGET_SOURCE = "package proof\nclass Nested\n"

private val CALLER_SOURCE =
    """
    package consumer
    import proof.Nested
    class Holder {
        fun run(): Any {
            val held: Nested? = null
            return object {
                fun use(value: Nested) = value
            }
        }
    }
    """
        .trimIndent() + "\n"
