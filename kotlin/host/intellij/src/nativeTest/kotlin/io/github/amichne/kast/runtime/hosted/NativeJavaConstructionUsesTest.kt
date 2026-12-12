package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.Sdk
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryDirectoryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryInclusionPolicyDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoverySourcePolicyDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionBudgetDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionKindDocument
import io.github.amichne.kast.protocol.contract.QueryExpansionScopeDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.SymbolKindDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.query.protocol.QueryInvocationPolicy
import java.nio.file.Path
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertTrue
import kotlinx.coroutines.runBlocking

/** A Kotlin constructor's uses include the Java `new` expressions that call it. */
class NativeJavaConstructionUsesTest : NativeSmartModeFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testKotlinConstructorUsesIncludeJavaConstructions() = runBlocking {
        val fixture = prepare(JAVA_CONSTRUCTION)
        val expected =
            listOf(
                fixture.path("src/Params.kt") to KOTLIN_PARAMS.indexOf("Params(\"a\""),
                fixture.path("src/Builder.java") to JAVA_CONSTRUCTION.indexOf("Params(\"b\""),
            )
        for (kind in listOf(RelationKindDocument.REFERENCES, RelationKindDocument.CALLERS)) {
            val outcome = fixture.execute(fixture.constructorUses(kind))
            assertTrue("$kind: $outcome", outcome is OperationOutcome.Complete)
            val rows = (outcome as OperationOutcome.Complete).evidence.payload.items.values
            assertEquals("$kind", expected.sortedBy { it.first }, rows.map { fixture.at(it) }.sortedBy { it.first })
        }
    }

    fun testABrokenJavaConstructionLeavesConstructorUsesIncomplete() = runBlocking {
        val fixture = prepare(JAVA_CONSTRUCTION.replace("\"b\", 2", "\"b\""))
        for (kind in listOf(RelationKindDocument.REFERENCES, RelationKindDocument.CALLERS)) {
            val outcome = fixture.execute(fixture.constructorUses(kind))
            assertTrue("$kind: $outcome", outcome !is OperationOutcome.Complete)
        }
    }

    private fun prepare(java: String): NativeScopedTraceFixture {
        lateinit var sdk: Sdk
        ApplicationManager.getApplication().invokeAndWait {
            sdk = JavaSdk.getInstance().createJdk("java-construction-jdk", System.getProperty("java.home"), false)
            registerTestProjectJdk(sdk)
        }
        return NativeSourceContextFixture(
                project = project,
                base = getOrCreateProjectBaseDir(),
                module = module,
                sdk = sdk,
            )
            .prepare(mapOf("Params.kt" to KOTLIN_PARAMS, "Builder.java" to java))
            .first
    }
}

private const val KOTLIN_PARAMS =
    "package mixed\nclass Params(val id: String, val count: Int)\nfun kotlinBuild() = Params(\"a\", 1)\n"
private const val JAVA_CONSTRUCTION =
    "package mixed;\npublic class Builder {\n    public Params build() { return new Params(\"b\", 2); }\n}\n"

private val budget = NativePacketQueryServices.budget
private val policy =
    QueryInvocationPolicy(
        previewRows = NativeScopedTraceFixture.resources.resultLimit,
        previewBytesLimit = budget.returnedBytes,
        retainedBytes = budget.returnedBytes,
        previewBytes = CanonicalQueryCliDocuments::previewBytes,
    )
private val domain =
    QueryExpansionScopeDocument.Sources(
        sourceSets = packetQueryList(listOf(packetQueryText("main"))),
        directory = QueryDirectoryScopeDocument(packetQueryText("src"), QueryContainmentDocument.DESCENDANTS),
        sourcePolicy = QueryDiscoverySourcePolicyDocument.PRODUCTION_ONLY,
        generatedSources = QueryDiscoveryInclusionPolicyDocument.EXCLUDE,
    )

private suspend fun NativeScopedTraceFixture.execute(request: QueryRunRequest.Run) =
    protocol().execute(request = request, lease = lease, budget = budget, policy = policy)

private suspend fun NativeScopedTraceFixture.constructorUses(kind: RelationKindDocument): QueryRunRequest.Run {
    val selected = execute(location(KOTLIN_PARAMS.indexOf("(val id")))
    assertTrue(selected.toString(), selected is OperationOutcome.Complete)
    val constructor =
        (selected as OperationOutcome.Complete).evidence.payload.items.values.single()
            as QueryResultItemDocument.ExactSymbol
    assertEquals(SymbolKindDocument.CONSTRUCTOR, constructor.kind)
    return location(0)
        .copy(
            from = QueryFromDocument.References(packetQueryList(listOf(constructor.ref))),
            steps = packetQueryList(listOf(QueryStepDocument.Related(kind, domain))),
            output = QueryOutputDocument.Occurrences,
        )
}

private fun location(offset: Int) =
    QueryRunRequest.Run(
        from = QueryFromDocument.Location(packetQueryText("src/Params.kt"), packetQueryOffset(offset)),
        steps = packetQueryList(emptyList()),
        output =
            QueryOutputDocument.Symbols(
                packetQueryList(listOf(QuerySymbolFieldDocument.NAME, QuerySymbolFieldDocument.LOCATION))
            ),
        execution =
            QueryExecutionDocument(QueryExecutionKindDocument.EXHAUSTIVE, QueryExecutionBudgetDocument.INTERACTIVE),
    )

private fun NativeScopedTraceFixture.path(relative: String) =
    Path.of(lease.workspaceRoot.value).resolve(relative).toString()

private fun NativeScopedTraceFixture.at(row: QueryResultItemDocument): Pair<String, Int> {
    val occurrence =
        when (row) {
            is QueryResultItemDocument.ReferenceOccurrence -> row.occurrence.occurrence
            is QueryResultItemDocument.Occurrence -> row.relation.occurrence
            else -> error("Expected an occurrence, got $row")
        }
    return path(occurrence.file.value) to occurrence.range.startInclusive.value
}
