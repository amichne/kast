package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.evidence.read.selector.CandidateSelectorDocument
import io.github.amichne.kast.evidence.read.selector.LiveSelectorAuthorityDocument
import io.github.amichne.kast.kernel.*
import io.github.amichne.kast.protocol.contract.*
import io.github.amichne.kast.protocol.contract.SourceReadFailureDetail
import io.github.amichne.kast.query.contract.*
import io.github.amichne.kast.symbol.contract.*
import io.github.amichne.kast.workspace.contract.*
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class CanonicalQueryProtocolTest {
    private val root = CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")).refined()
    private val lease = SemanticReadLease(root, readTestGeneration(7).refined())
    private val budget =
        QueryBudget(
            ResourceBudget(
                ResultLimit.parse(10).refined(),
                WorkUnitLimit.parse(100).refined(),
                ElapsedTimeLimitMillis.parse(1000).refined(),
            ),
            QueryByteLimit.parse(10000).refined(),
        )

    @Test
    fun `text source preserves word scope and kinds and rejects unsupported text before effects`() = runTest {
        var calls = 0
        val protocol =
            CanonicalQueryProtocol(
                QueryOperations { execution ->
                    calls += 1
                    val source = (execution.plan as AdmittedQueryPlan.Text).source
                    assertEquals("launchd", source.word.value)
                    assertEquals(listOf(CompilerSymbolKind.FUNCTION), source.declarationKinds.values)
                    val scope = source.scope as QueryScope.Restricted
                    assertEquals("coordinator", scope.directory!!.directory.value)
                    assertEquals(
                        setOf("main"),
                        (scope.sourceSets as SymbolDiscoverySourceSets.Exact).values.map { it.value }.toSet(),
                    )
                    QueryExecutionResult.Complete.create(
                        QueryResult(QueryRows.Symbols.of(emptyList()), emptyList()),
                        QueryCoverage.Complete(QueryCount.parse(0).refined()),
                    )
                },
                CanonicalQueryReferences(),
            )
        val source =
            QueryFromDocument.TextWord(
                text("launchd"),
                QueryScopeDocument(
                    bounded(listOf(text("main"))),
                    QueryDirectoryScopeDocument(text("coordinator"), QueryContainmentDocument.DESCENDANTS),
                    null,
                ),
                bounded(listOf(QueryDeclarationKindDocument.FUNCTION)),
            )
        assertTrue(protocol.executePage(request().copy(from = source), lease, budget) is OperationOutcome.Complete)
        for (invalid in listOf("CoordinatorAction.Disable", "restart lifecycle", "launchd|restart", " launchd")) {
            assertTrue(
                protocol.executePage(request().copy(from = source.copy(word = text(invalid))), lease, budget)
                    is OperationOutcome.Rejected
            )
        }
        val duplicates =
            source.copy(
                declarationKinds =
                    bounded(listOf(QueryDeclarationKindDocument.FUNCTION, QueryDeclarationKindDocument.FUNCTION))
            )
        assertTrue(protocol.executePage(request().copy(from = duplicates), lease, budget) is OperationOutcome.Rejected)
        assertEquals(1, calls)
    }

    @Test
    fun `location source is admitted as one exact-file query intent`() = runTest {
        var observed = false
        val protocol =
            CanonicalQueryProtocol(
                QueryOperations { execution ->
                    val source = (execution.plan as AdmittedQueryPlan.Location).source
                    assertEquals("/workspace/src/Subject.kt", source.file.value)
                    assertEquals(12, source.offset.value)
                    observed = true
                    QueryExecutionResult.Complete.create(
                        QueryResult(QueryRows.Symbols.of(emptyList()), emptyList()),
                        QueryCoverage.Complete(QueryCount.parse(0).refined()),
                    )
                },
                CanonicalQueryReferences(),
            )
        val input =
            request()
                .copy(from = QueryFromDocument.Location(text("src/Subject.kt"), ProtocolOffset.parse(12).refined()))
        assertTrue(protocol.executePage(input, lease, budget) is OperationOutcome.Complete)
        assertTrue(observed)
        val escaped =
            request().copy(from = QueryFromDocument.Location(text("../Subject.kt"), ProtocolOffset.parse(12).refined()))
        assertTrue(protocol.executePage(escaped, lease, budget) is OperationOutcome.Rejected)
    }

    @Test
    fun `host lookup expands the token before canonical authority and kind validation`() {
        val handle = text("candidate:v4:" + "a".repeat(64))
        val tokens = mutableMapOf<ProtocolText, ProtocolText>()
        val transport =
            object : QueryReferenceTransport {
                override fun issue(canonical: ProtocolText): Refinement<ProtocolText, QueryReferenceTransportFailure> {
                    tokens[handle] = canonical
                    return Refinement.Refined(handle)
                }

                override fun restore(token: ProtocolText): CanonicalSelectorDecoding<ProtocolText> =
                    tokens[token]?.let { CanonicalSelectorDecoding.Decoded(it) }
                        ?: CanonicalSelectorDecoding.Rejected(CanonicalSelectorDecodingFailure.STALE_AUTHORITY)
            }
        val references = CanonicalQueryReferences(transport)
        val file =
            SymbolDiscoveryFileIdentity.Workspace(
                CanonicalWorkspaceFilePath.fromCanonicalPath(root, Path.of("/workspace/Subject.kt")).refined()
            )
        val issued =
            (references.issueRangeCandidate(lease, file, 2, 5) as CandidateSelectorTokenIssuance.Issued).selector
        assertEquals(handle, issued)
        val restored = (references.restoreCandidate(issued, lease) as CanonicalSelectorDecoding.Decoded).value
        assertEquals(lease, restored.lease)
        assertEquals(file, (restored as CandidateSelector.Range).file)
        val stale = SemanticReadLease(root, readTestGeneration(8).refined())
        assertEquals(
            CanonicalSelectorDecodingFailure.STALE_AUTHORITY,
            (references.restoreCandidate(issued, stale) as CanonicalSelectorDecoding.Rejected).failure,
        )
        assertTrue(references.restoreExact(issued, lease) is CanonicalSelectorDecoding.Rejected)
        tokens.clear()
        assertEquals(
            CanonicalSelectorDecodingFailure.STALE_AUTHORITY,
            (references.restoreCandidate(issued, lease) as CanonicalSelectorDecoding.Rejected).failure,
        )
    }

    @Test
    fun `host supplied authority and budget reach query execution with exact scope`() = runTest {
        val protocol =
            CanonicalQueryProtocol(
                QueryOperations { request ->
                    assertSame(lease, request.lease)
                    assertSame(budget, request.budget)
                    val source = (request.plan as AdmittedQueryPlan.Symbols).source
                    val scope = source.scope as QueryScope.Restricted
                    assertEquals(
                        setOf("main", "test"),
                        (scope.sourceSets as SymbolDiscoverySourceSets.Exact).values.map { it.value }.toSet(),
                    )
                    QueryExecutionResult.Complete.create(
                        QueryResult(QueryRows.Symbols.of(emptyList()), emptyList()),
                        QueryCoverage.Complete(QueryCount.parse(0).refined()),
                    )
                },
                CanonicalQueryReferences(),
            )
        val result = protocol.executePage(request(), lease, budget)
        assertEquals(EvidenceBasis.Published(lease.generation), (result as OperationOutcome.Complete).evidence.basis)
    }

    @Test
    fun `qualified empty query stays qualified and semantic rejection stays rejected`() = runTest {
        val coverage =
            QueryCoverage.Qualified.create(
                    QueryCount.parse(0).refined(),
                    setOf(QueryLimitation.RESULT_LIMIT_REACHED),
                )
                .refined()
        val protocol =
            CanonicalQueryProtocol(
                QueryOperations {
                    QueryExecutionResult.Qualified(
                        QueryResult(QueryRows.Symbols.of(emptyList()), emptyList()),
                        coverage,
                    )
                },
                CanonicalQueryReferences(),
            )
        assertTrue(protocol.executePage(request(), lease, budget) is OperationOutcome.Qualified)
        val rejected =
            CanonicalQueryProtocol(
                    QueryOperations {
                        QueryExecutionResult.Rejected(QueryExecutionRejection.BUDGET_REJECTED)
                    },
                    CanonicalQueryReferences(),
                )
                .executePage(request(), lease, budget)
        assertTrue(rejected is OperationOutcome.Rejected)
    }

    @Test
    fun `every finite execution rejection keeps its own reason through the protocol projection`() = runTest {
        for (reason in QueryExecutionRejection.entries) {
            val projected =
                CanonicalQueryProtocol(
                        QueryOperations { QueryExecutionResult.Rejected(reason) },
                        CanonicalQueryReferences(),
                    )
                    .executePage(request(), lease, budget)
            val rejected = assertInstanceOf(OperationOutcome.Rejected::class.java, projected)
            assertEquals(
                QueryRunRejection.ExecutionRejected(QueryExecutionRejectionDocument.valueOf(reason.name)),
                rejected.reason,
            )
        }
        val seedEmpty =
            CanonicalQueryProtocol(
                    QueryOperations { QueryExecutionResult.Rejected(QueryExecutionRejection.RELATION_SEED_EMPTY) },
                    CanonicalQueryReferences(),
                )
                .executePage(request(), lease, budget)
        assertEquals(
            OperationOutcome.Rejected(
                QueryRunRejection.ExecutionRejected(QueryExecutionRejectionDocument.RELATION_SEED_EMPTY)
            ),
            seedEmpty,
        )
    }

    @Test
    fun `constrained candidate reference restores scope and preserves published authority`() {
        val constraints =
            SymbolDiscoveryConstraints(
                SymbolDiscoveryDirectoryConstraint(
                    SymbolDiscoveryDirectory.parse("src").refined(),
                    SymbolDiscoveryContainment.DESCENDANTS,
                ),
                SymbolDiscoveryPackageConstraint(
                    SymbolDiscoveryPackage.parse("example").refined(),
                    SymbolDiscoveryContainment.DIRECT,
                ),
                SymbolDiscoveryDeclarationKinds.from(setOf(CompilerSymbolKind.CLASSLIKE)).refined(),
                SymbolDiscoverySourceSets.Exact.from(setOf(WorkspaceSourceSetName.parse("integrationTest").refined()))
                    .refined(),
            )
        val file = Path.of("/workspace/src/Subject.kt")
        val candidate =
            SymbolDiscoveryCandidate.fromBoundary(
                    SymbolDiscoveryKind.CLASS,
                    "Subject",
                    lease,
                    file,
                    file.toUri().toString(),
                    0,
                )
                .refined()
        val scope =
            SymbolSearchScope.Workspace(
                SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
                SymbolGeneratedSourcePolicy.EXCLUDE,
                SymbolLibraryPolicy.EXCLUDE,
            )
        val selection = SymbolDiscoverySelection.restore(lease, scope, candidate, constraints).refined()
        val references = CanonicalQueryReferences()
        val token = (references.issueDeclarationCandidate(selection) as CandidateSelectorTokenIssuance.Issued).selector
        assertTrue(token.value.startsWith("candidate:v3:"))
        val restored =
            (references.restoreCandidate(token, lease) as CanonicalSelectorDecoding.Decoded).value
                as CandidateSelector.Declaration
        assertEquals(constraints, restored.selection.constraints)
        val stale = SemanticReadLease(root, readTestGeneration(8).refined())
        assertTrue(references.restoreCandidate(token, stale) is CanonicalSelectorDecoding.Rejected)
    }

    @Test
    fun `live detached identity rejects old host epoch root and version`() {
        val current =
            LiveSemanticReadReference(
                root,
                IdeReadHostLifetime.fromBoundary(UUID.randomUUID()),
                IdeReadEpochRevision.parse(4).refined(),
                IdeReadContentView.SAVED_PSI_COMMITTED,
                1,
            )
        val document = LiveSelectorAuthorityDocument(current.host.value.toString(), 4, current.contentView.name, 1)
        assertTrue(document.admitReference(root.value, current) is CanonicalSelectorDecoding.Decoded)
        assertEquals(
            CanonicalSelectorDecodingFailure.INCOMPATIBLE_WORKSPACE,
            document.admitReference("/foreign", current).rejected(),
        )
        assertEquals(
            CanonicalSelectorDecodingFailure.INCOMPATIBLE_AUTHORITY,
            document.copy(host = UUID.randomUUID().toString()).admitReference(root.value, current).rejected(),
        )
        assertEquals(
            CanonicalSelectorDecodingFailure.STALE_AUTHORITY,
            document.copy(epoch = 3).admitReference(root.value, current).rejected(),
        )
        assertEquals(
            CanonicalSelectorDecodingFailure.STALE_AUTHORITY,
            document.copy(contentView = "UNSAVED").admitReference(root.value, current).rejected(),
        )
        assertEquals(
            CanonicalSelectorDecodingFailure.UNSUPPORTED_REFERENCE_VERSION,
            document.copy(version = 2).admitReference(root.value, current).rejected(),
        )
        val raw =
            Json.encodeToString(
                CandidateSelectorDocument.serializer(),
                CandidateSelectorDocument.Range(
                    root = root.value,
                    live = document,
                    file = "/workspace/Subject.kt",
                    startInclusive = 0,
                    endExclusive = 1,
                ),
            )
        assertEquals(
            CanonicalSelectorDecodingFailure.LIVE_AUTHORITY_REQUIRED,
            (CanonicalSelectorCodec.decodeCandidate(token(raw)) as CanonicalSelectorDecoding.Rejected).failure,
        )
    }

    @Test
    fun `specialist source admission intersects both host projection caps`() = runTest {
        val request = sourceRequest()
        var executed = false
        val operations =
            io.github.amichne.kast.source.contract.SourceReadOperations { read ->
                executed = true
                assertEquals(2, read.entityLimit.value)
                assertEquals(64L, read.textByteLimit.value)
                assertEquals(10L, read.resources.bounded().workUnitLimit.value)
                assertEquals(100L, read.resources.bounded().elapsedTimeLimit.value)
                io.github.amichne.kast.source.contract.SourceReadResult.Rejected(
                    io.github.amichne.kast.source.contract.SourceReadRejection.WORKSPACE_NOT_READY
                )
            }
        val outcome =
            CanonicalSourceReadProtocol(operations, CanonicalQueryReferences())
                .execute(
                    request,
                    lease,
                    sourceProjectionBudget(),
                )
        assertTrue(executed)
        assertTrue(outcome is OperationOutcome.Rejected)
    }

    @Test
    fun `canonical source projection retains every finite domain rejection`() = runTest {
        val request = sourceRequest()
        for (reason in io.github.amichne.kast.source.contract.SourceReadRejection.entries) {
            val rejected =
                CanonicalSourceReadProtocol(
                        io.github.amichne.kast.source.contract.SourceReadOperations {
                            io.github.amichne.kast.source.contract.SourceReadResult.Rejected(reason)
                        },
                        CanonicalQueryReferences(),
                    )
                    .execute(request, lease, sourceProjectionBudget()) as OperationOutcome.Rejected
            when (val cause = rejected.reason) {
                is io.github.amichne.kast.protocol.contract.SourceReadRejection -> assertEquals(reason.name, cause.name)
                is SourceReadFailureDetail.InternalContractFailure ->
                    assertTrue(reason.name.startsWith("INTERNAL_") || reason.name == "CONTRACT_VIOLATION")
                is SourceReadFailureDetail.ReferenceRejected,
                is SourceReadFailureDetail.RequestRejected -> error("Unexpected source rejection $cause")
            }
        }
    }

    private fun sourceRequest(): SourceReadRequest {
        val file =
            SymbolDiscoveryFileIdentity.Workspace(
                CanonicalWorkspaceFilePath.fromCanonicalPath(
                        root,
                        Path.of("/workspace/Subject.kt"),
                    )
                    .refined()
            )
        val token =
            (CanonicalSelectorCodec.encodeCandidate(CandidateSelector.restoreRange(lease, file, 0, 1).refined())
                    as CanonicalSelectorEncoding.Encoded)
                .token
        return SourceReadRequest(
            SourceReadAnchorDocument.Candidate(token),
            SourceRegionSelectionDocument.Anchor,
            SourceEntitySelectionDocument.None,
            SourceTextRequestDocument.None,
            SourceEntityLimitDocument.parse(200).refined(),
            SourceTextByteLimitDocument.parse(2000).refined(),
            SourceReadPageDocument.First,
        )
    }

    private fun sourceProjectionBudget() =
        SourceProtocolBudget(
            io.github.amichne.kast.kernel.ResourceBudget(
                io.github.amichne.kast.kernel.ResultLimit.parse(2).refined(),
                io.github.amichne.kast.kernel.WorkUnitLimit.parse(10).refined(),
                io.github.amichne.kast.kernel.ElapsedTimeLimitMillis.parse(100).refined(),
            ),
            io.github.amichne.kast.source.contract.SourceTextByteLimit.parse(64).refined(),
        )

    private fun token(payload: String): ProtocolText {
        val bytes = payload.toByteArray()
        val digest =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        return ProtocolText.parse(
                "candidate:v3:${Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)}:$digest"
            )
            .refined()
    }

    private fun request() =
        QueryRunRequest.Run(
            QueryFromDocument.Symbols(
                QueryDiscoveryDocument(
                    QueryMatchDocument.All,
                    QueryScopeDocument(bounded(listOf(text("main"), text("test"))), null, null),
                    bounded(listOf(QueryDeclarationKindDocument.CLASS)),
                )
            ),
            bounded(emptyList()),
            QueryOutputDocument.Symbols(bounded(emptyList())),
            QueryExecutionDocument(QueryExecutionKindDocument.EXHAUSTIVE, QueryExecutionBudgetDocument.INTERACTIVE),
        )

    private fun text(value: String) = ProtocolText.parse(value).refined()

    private fun <Value> bounded(values: List<Value>) = BoundedProtocolList.create(values).refined()

    private fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error(failure.toString())
        }

    private fun CanonicalSelectorDecoding<Unit>.rejected(): CanonicalSelectorDecodingFailure =
        when (this) {
            is CanonicalSelectorDecoding.Rejected -> failure
            is CanonicalSelectorDecoding.Decoded -> error("Expected reference rejection")
        }

    private fun <Value, Failure> Refinement<Value, Failure>.rejected(): Failure =
        when (this) {
            is Refinement.Refined -> error("Expected rejection")
            is Refinement.Rejected -> failure
        }
}
