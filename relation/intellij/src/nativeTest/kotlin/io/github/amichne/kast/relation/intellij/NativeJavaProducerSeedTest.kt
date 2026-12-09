package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiMethod
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationFact
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationProducer
import io.github.amichne.kast.relation.contract.RelationProducerUnseedable.JAVA_CALL_SITE
import io.github.amichne.kast.relation.contract.RelationSearchBoundary
import io.github.amichne.kast.relation.contract.ValueProducerSeedRead
import io.github.amichne.kast.relation.contract.ValueProducerSeedRequest
import io.github.amichne.kast.symbol.contract.SymbolSelector
import kotlinx.coroutines.runBlocking

/**
 * A Kotlin call of a Java method is a value-producing invocation like a call of Kotlin, so its callers row carries a
 * seed that selects the call. A row without a seed says whether it invokes nothing or why no seed can select it.
 */
class NativeJavaProducerSeedTest : NativeConventionFixture() {
    override val fixtureSdkName = "java-producer-seed-jdk"

    fun testKotlinCallsOfJavaStaticAndInstanceMethodsCarrySeedsThatSelectTheCall() {
        val fixture = javaFixture()
        val actual =
            listOf("format", "render").associateWith { method ->
                facts(fixture, method).associate { it.source.name.value to it.producer.kind() }
            }
        assertEquals(
            mapOf(
                "format" to mapOf("usesStatic" to "Seedable", "twice" to JAVA_CALL_SITE.name),
                "render" to mapOf("usesInstance" to "Seedable"),
            ),
            actual,
        )
        for (method in listOf("format", "render")) {
            for (fact in facts(fixture, method).filter { it.producer is RelationProducer.Seedable }) {
                val range = (fact.producer as RelationProducer.Seedable).invocation
                val seed = seed(fixture, fact)
                assertTrue("The seed must select the Java call: $seed", seed is ValueProducerSeedRead.Seeded)
                assertEquals(range, (seed as ValueProducerSeedRead.Seeded).seed.site.range)
                val call = if (method == "format") "Stamp.format(3)" else "stamp.render()"
                assertEquals(KOTLIN.indexOf(call), range.startInclusive)
                assertEquals(KOTLIN.indexOf(call) + call.length, range.endExclusive)
            }
        }
    }

    private fun RelationProducer.kind(): String =
        when (this) {
            RelationProducer.Unassessed -> "Unassessed"
            RelationProducer.NotInvocation -> "NotInvocation"
            is RelationProducer.Seedable -> "Seedable"
            is RelationProducer.Unseedable -> reason.name
        }

    private fun facts(fixture: NativeReferenceFixture, method: String): List<RelationFact> {
        val read = fixture.relation(RelationMeaning.Callers) { javaMethod(method) }
        assertTrue("Expected complete callers of $method, received $read", read is RelationCompilation.Complete)
        return (read as RelationCompilation.Complete).batch.facts
    }

    private fun seed(fixture: NativeReferenceFixture, fact: RelationFact): ValueProducerSeedRead = runBlocking {
        val owner = fact.source as RelationEndpoint.Resolved
        val selection =
            ValueProducerSeedRequest.create(
                    enclosing =
                        SymbolSelector.issue(
                            lease = owner.lease,
                            scope = owner.scope,
                            evidence = owner.evidence,
                            constraints = owner.constraints,
                        ),
                    anchor = (fact.producer as RelationProducer.Seedable).invocation,
                    expectedCallable = (fact.target as RelationEndpoint.Resolved).selector(),
                    budget = fixture.request.budget,
                    boundary = RelationSearchBoundary.WORKSPACE_EXPANSION,
                )
                .nativeRefined()
        IntellijValueFlowCompilerAdapter()
            .seed(project = project, current = owner.lease, request = selection, model = fixture.model)
    }

    private fun javaFixture(): NativeReferenceFixture {
        val fixture = conventionFixture(KOTLIN)
        ApplicationManager.getApplication().invokeAndWait {
            WriteCommandAction.runWriteCommandAction(project) {
                val directory = fixture.callerFile.parent.createChildDirectory(this, "consumer")
                directory.createChildData(this, "Stamp.java").setBinaryContent(JAVA.toByteArray())
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        return fixture
    }

    private fun javaMethod(name: String): PsiMethod {
        val file = checkNotNull(getOrCreateProjectBaseDir().findFileByRelativePath("src/consumer/Stamp.java"))
        return (psiManager.findFile(file) as PsiJavaFile).classes.single().findMethodsByName(name, false).single()
    }

    private companion object {
        val KOTLIN =
            """
            package consumer

            fun usesStatic(): String = Stamp.format(3)

            fun usesInstance(stamp: Stamp): String = stamp.render()
            """
                .trimIndent()

        val JAVA =
            """
            package consumer;

            public final class Stamp {
                public static String format(int count) { return "#" + count; }

                public static String twice(int count) { return format(count) + format(count + 1); }

                public String render() { return "stamp"; }
            }
            """
                .trimIndent()
    }
}
