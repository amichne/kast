package io.github.amichne.kast.runtime.hosted

import com.networknt.schema.InputFormat
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import io.github.amichne.kast.diagnostic.contract.DiagnosticBatch
import io.github.amichne.kast.diagnostic.contract.DiagnosticCheckResult
import io.github.amichne.kast.diagnostic.contract.DiagnosticCompilation
import io.github.amichne.kast.diagnostic.contract.DiagnosticIncompleteCoverage
import io.github.amichne.kast.diagnostic.contract.DiagnosticLimitation
import io.github.amichne.kast.diagnostic.contract.DiagnosticLimitationReason
import io.github.amichne.kast.diagnostic.contract.DiagnosticReadRejection
import io.github.amichne.kast.diagnostic.contract.DiagnosticScope
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.query.protocol.RelationPagingFixture
import io.github.amichne.kast.workspace.contract.UnimportedSourceRoots
import io.github.amichne.kast.workspace.contract.assumedImported
import io.github.amichne.kast.workspace.contract.assumedUnimported
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HostedPlanningEvidenceTest {
    @Test
    fun `evidence over unimported source names each root through the host response`() {
        val roots = assumedUnimported("core/src/main/java")
        val expected = HostedPlanningEvidenceFailure.SourceRootsNotImported(listOf("core/src/main/java"))

        assertEquals(expected, unimportedDiagnostic(roots).planningEvidence().failure())
        assertTrue(assertSchema(expected).contains("SOURCE_ROOTS_NOT_IMPORTED"))
    }

    private fun unimportedDiagnostic(roots: UnimportedSourceRoots): DiagnosticCheckResult {
        val authority = RelationPagingFixture.live().authority
        val scope = DiagnosticScope.fromCanonicalPaths(authority, listOf(Path.of("/workspace/Subject.kt"))).proven()
        return DiagnosticCheckResult.SourceRootsNotImported(
            DiagnosticBatch.empty(scope),
            scope.files,
            emptySet(),
            roots,
        )
    }

    @Test
    fun `native rejections retain every finite reason through the host response`() {
        for (cause in DiagnosticReadRejection.entries) {
            val failure = DiagnosticCheckResult.Rejected(cause).planningEvidence().failure()
            assertEquals(HostedPlanningEvidenceFailure.DiagnosticRejected(cause), failure)
            assertEncodedCause(failure, "DIAGNOSTIC_REJECTED", cause.name)
        }
    }

    @Test
    fun `incomplete diagnostic retains the actual limitation without inventing resumability`() {
        val fixture = RelationPagingFixture.live()
        val scope =
            DiagnosticScope.fromCanonicalPaths(fixture.authority, listOf(Path.of("/workspace/Subject.kt"))).proven()
        for (reason in DiagnosticLimitationReason.entries) {
            val coverage =
                DiagnosticIncompleteCoverage.create(
                        scope,
                        emptyList(),
                        setOf(DiagnosticLimitation(scope.files.single(), reason)),
                    )
                    .proven()
            val failure =
                DiagnosticCheckResult.Qualified(DiagnosticBatch.empty(scope), coverage, assumedImported)
                    .planningEvidence()
                    .failure()
            assertEquals(HostedPlanningEvidenceFailure.DiagnosticIncomplete(setOf(reason)), failure)
            val _ = assertSchema(failure)
        }
    }

    @Test
    fun `only a complete diagnostic proof advances planning`() {
        val fixture = RelationPagingFixture.live()
        val scope =
            DiagnosticScope.fromCanonicalPaths(fixture.authority, listOf(Path.of("/workspace/Subject.kt"))).proven()
        val compiled = DiagnosticCompilation.complete(DiagnosticBatch.empty(scope))
        val diagnostic = DiagnosticCheckResult.Complete(compiled.batch, compiled.coverage, assumedImported)
        assertSame(diagnostic, diagnostic.planningEvidence().proven())
    }

    private fun assertEncodedCause(failure: HostedPlanningEvidenceFailure, type: String, cause: String) {
        val document = assertSchema(failure)
        val detail =
            Json.parseToJsonElement(document).jsonObject.getValue("detail").jsonObject.getValue("cause").jsonObject
        assertEquals(type, detail.getValue("type").jsonPrimitive.content)
        assertEquals(cause, detail.getValue("cause").jsonPrimitive.content)
    }

    private fun assertSchema(failure: HostedPlanningEvidenceFailure): String {
        val document = HostedResponse.ChangeRejected(HostedChangeFailure.PlanningEvidence(failure)).document
        val schema =
            SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                .getSchema(checkNotNull(javaClass.getResource("/ide-hosted/hosted-endpoint.schema.json")).readText())
        assertTrue(schema.validate(document, InputFormat.JSON).isEmpty(), document)
        assertEquals(
            "CHANGE_PLANNING_EVIDENCE_REJECTED",
            Json.parseToJsonElement(document).jsonObject.getValue("failure").jsonPrimitive.content,
        )
        return document
    }

    private fun <T> Refinement<T, *>.proven(): T = (this as Refinement.Refined).value

    private fun <T> Refinement<T, HostedPlanningEvidenceFailure>.failure() = (this as Refinement.Rejected).failure
}
