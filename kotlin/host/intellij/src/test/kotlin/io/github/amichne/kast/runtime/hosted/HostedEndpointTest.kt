package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ChangeApplyRequest
import io.github.amichne.kast.protocol.contract.ChangeIntentDocument
import io.github.amichne.kast.protocol.contract.ChangePlanRequest
import io.github.amichne.kast.protocol.contract.ChangeRecoverRequest
import io.github.amichne.kast.protocol.contract.ModelInputRevision
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionBudgetDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionKindDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryResultReference
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.protocol.wire.CanonicalOperationWireBindings
import io.github.amichne.kast.protocol.wire.WireEncoding
import io.github.amichne.kast.runtime.hosted.workspace.ModelInputDemand
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

class HostedEndpointTest {
    private val host =
        io.github.amichne.kast.workspace.contract.IdeReadHostLifetime.fromBoundary(
            java.util.UUID.fromString("00000000-0000-0000-0000-000000000001")
        )

    @Test
    fun `one hosted request retains the complete canonical query and exact schema`() {
        fun <T> bounded(values: List<T>) = (BoundedProtocolList.create(values) as Refinement.Refined).value
        fun text(value: String) = (ProtocolText.parse(value) as Refinement.Refined).value
        val request =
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
        val canonical =
            (CanonicalOperationWireBindings.queryRun.encodeRequest(request) as WireEncoding.Encoded).document
        fun hosted(document: String) =
            com.google.gson.Gson().toJson(mapOf("type" to "QUERY_RUN", "root" to "/workspace", "document" to document))
        val admitted = (HostedRequests.decode(hosted(canonical)) as Refinement.Refined).value as HostedRequest.Query
        assertEquals(
            canonical,
            (CanonicalOperationWireBindings.queryRun.encodeRequest(admitted.request) as WireEncoding.Encoded).document,
        )
        assertTrue(canonical.contains("kast.query.run.v11"))
        assertEquals(
            Refinement.Rejected(HostedEndpointFailure.INVALID_REQUEST),
            HostedRequests.decode(hosted(canonical.replace("kast.query.run.v11", "kast.query.run.v10"))),
        )
        assertEquals(
            Refinement.Rejected(HostedEndpointFailure.INVALID_REQUEST),
            HostedRequests.decode(hosted(canonical.replace("query.run", "change.apply"))),
        )
    }

    @Test
    fun `direct supertype accepts a qualified identity and rejects mixed selectors`() {
        assertTrue(
            HostedRequests.decode(
                """{"type":"DIRECT_SUPERTYPE","root":"/workspace","qualifiedName":"example.Outer.Child"}"""
            ) is Refinement.Refined
        )
        for (request in
            listOf(
                """{"type":"DIRECT_SUPERTYPE","root":"/workspace","qualifiedName":"example..Child"}""",
                """{"type":"DIRECT_SUPERTYPE","root":"/workspace","qualifiedName":"example.Child","file":"Child.kt","offset":0}""",
                """{"type":"DIRECT_SUPERTYPE","root":"/workspace","qualifiedName":12}""",
            )) assertEquals(Refinement.Rejected(HostedEndpointFailure.INVALID_REQUEST), HostedRequests.decode(request))
    }

    @Test
    fun `request evidence distinguishes completed transport from rejected frames without semantic dispatch`() =
        runBlocking {
            val observations = mutableListOf<Pair<HostedEndpointStage, HostedEndpointOutcome>>()
            val observer = HostedEndpointObserver { stage, outcome -> observations += stage to outcome }
            val invalid = ByteArrayOutputStream().also { DataOutputStream(it).writeInt(16_385) }
            val rejectedOutput = ByteArrayOutputStream()
            serveHostedConnection(
                ByteArrayInputStream(invalid.toByteArray()),
                rejectedOutput,
                observer,
                smallRequestLimits,
            ) {
                fail("Rejected frames must not reach semantic dispatch")
            }
            assertEquals(
                listOf(HostedEndpointOutcome.STARTED, HostedEndpointOutcome.REJECTED),
                observations.map { it.second },
            )
            assertTrue(rejectedOutput.toString(Charsets.UTF_8).contains("REQUEST_TOO_LARGE"))

            observations.clear()
            val admitted =
                ByteArrayOutputStream().also {
                    val _ = HostedFrames.write(it, """{"type":"DESCRIBE","root":"/workspace"}""")
                }
            var dispatched = 0
            serveHostedConnection(ByteArrayInputStream(admitted.toByteArray()), ByteArrayOutputStream(), observer) {
                assertTrue(it is HostedRequest.Describe)
                dispatched++
                HostedResponse.Completed("{}")
            }
            assertEquals(1, dispatched)
            assertEquals(
                listOf(HostedEndpointOutcome.STARTED, HostedEndpointOutcome.COMPLETED),
                observations.map { it.second },
            )
            assertTrue(observations.all { it.first == HostedEndpointStage.REQUEST })
        }

    @Test
    fun `twelve simultaneous clients can connect while semantic dispatch is occupied`() {
        val root = (CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")) as Refinement.Refined).value
        val directory = Files.createTempDirectory(Path.of("/tmp").toRealPath(), "khe-")
        val start = java.util.concurrent.CyclicBarrier(12)
        val clients = java.util.Collections.synchronizedList(mutableListOf<java.nio.channels.SocketChannel>())
        val executor = java.util.concurrent.Executors.newFixedThreadPool(12)
        try {
            (OwnedHostedEndpoint.open(directory, root, host) as Refinement.Refined).value.use { owner ->
                val attempts =
                    (1..12).map {
                        executor.submit<Boolean> {
                            val client = java.nio.channels.SocketChannel.open(java.net.StandardProtocolFamily.UNIX)
                            clients.add(client)
                            start.await(5, java.util.concurrent.TimeUnit.SECONDS)
                            try {
                                client.connect(java.net.UnixDomainSocketAddress.of(owner.socket))
                            } catch (_: java.io.IOException) {
                                false
                            }
                        }
                    }
                assertEquals(12, attempts.count { it.get(5, java.util.concurrent.TimeUnit.SECONDS) })
            }
        } finally {
            clients.forEach { it.close() }
            executor.shutdownNow()
            Files.deleteIfExists(directory.resolve("owner.lock"))
            Files.delete(directory)
        }
    }

    @Test
    fun `endpoint ownership excludes contenders and permits reattachment only after retirement`() {
        val root = (CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")) as Refinement.Refined).value
        // Keep the socket path within the platform limit independently of the JUnit temp prefix.
        val directory = Files.createTempDirectory(Path.of("/tmp").toRealPath(), "khe-")
        try {
            val owned = (OwnedHostedEndpoint.open(directory, root, host) as Refinement.Refined).value
            assertEquals(
                Refinement.Rejected(HostedEndpointFailure.OWNERSHIP_CONFLICT),
                OwnedHostedEndpoint.open(directory, root, host),
            )
            assertTrue(Files.exists(owned.socket))
            owned.close()
            assertFalse(Files.exists(directory.resolve("endpoint.json")))
            assertFalse(Files.exists(owned.socket))
            (OwnedHostedEndpoint.open(directory, root, host) as Refinement.Refined).value.close()
        } finally {
            Files.deleteIfExists(directory.resolve("owner.lock"))
            Files.delete(directory)
        }
    }

    @Test
    fun `unowned socket artifacts remain untouched on admission failure`() {
        val root = (CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")) as Refinement.Refined).value
        val directory = Files.createTempDirectory(Path.of("/tmp").toRealPath(), "khe-")
        try {
            val descriptor = directory.resolve("endpoint.json")
            Files.writeString(descriptor, "unowned")
            assertEquals(
                Refinement.Rejected(HostedEndpointFailure.OWNERSHIP_CONFLICT),
                OwnedHostedEndpoint.open(directory, root, host),
            )
            assertEquals("unowned", Files.readString(descriptor))
        } finally {
            Files.deleteIfExists(directory.resolve("endpoint.json"))
            Files.deleteIfExists(directory.resolve("owner.lock"))
            Files.delete(directory)
        }
    }

    @Test
    fun `framing rejects oversized and incomplete requests without invoking semantic work`() {
        val oversized = ByteArrayOutputStream().also { DataOutputStream(it).writeInt(16_385) }
        assertEquals(
            Refinement.Rejected(HostedEndpointFailure.REQUEST_TOO_LARGE),
            HostedFrames.read(ByteArrayInputStream(oversized.toByteArray()), smallRequestLimits),
        )
        val truncated =
            ByteArrayOutputStream().also {
                DataOutputStream(it).apply {
                    writeInt(3)
                    writeByte(1)
                }
            }
        assertEquals(
            Refinement.Rejected(HostedEndpointFailure.REQUEST_INCOMPLETE),
            HostedFrames.read(ByteArrayInputStream(truncated.toByteArray())),
        )
    }

    private val smallRequestLimits =
        (ReadLimits.resolve(mapOf("KAST_READ_HOST_REQUEST_BYTES" to "16384")) as Refinement.Refined).value

    @Test
    fun `a repeated request names the model change that the import must contain`() {
        val repeated = decoded(requests("repeated-request.json").single())
        val first = decoded(requests("first-request.json").single())
        assertEquals("Subject", assertInstanceOf<HostedRequest.Classes>(repeated.work).lookup.name.value)
        assertEquals(ModelInputDemand.Latest, first.demand)
        assertEquals(
            ModelInputDemand.Before(
                assertInstanceOf<Refinement.Refined<ModelInputRevision>>(ModelInputRevision.parse(7)).value
            ),
            repeated.demand,
        )
        for (request in requests("invalid-repeated-requests.jsonl")) assertEquals(
            Refinement.Rejected(HostedEndpointFailure.INVALID_REQUEST),
            HostedRequests.decode(request),
        )
    }

    @Test
    fun `only the rest of an earlier answer or edit needs less than the latest model`() {
        fun <T> refined(parsed: Refinement<T, *>): T = assertInstanceOf<Refinement.Refined<T>>(parsed).value
        val root = refined(CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")))
        val exact = refined(ProtocolText.parse("exact:v5:ZJ0-eU0JwDt3KvgABWJbFA"))
        val result = refined(QueryResultReference.parse("result:v1:00000000-0000-0000-0000-000000000001"))
        fun query(from: QueryFromDocument) =
            HostedRequest.Query(
                root,
                QueryRunRequest.Run(
                    from = from,
                    steps = refined(BoundedProtocolList.create(emptyList())),
                    output = QueryOutputDocument.Symbols(refined(BoundedProtocolList.create(emptyList()))),
                    execution =
                        QueryExecutionDocument(
                            QueryExecutionKindDocument.EXHAUSTIVE,
                            QueryExecutionBudgetDocument.INTERACTIVE,
                        ),
                ),
            )
        val references = refined(BoundedProtocolList.create(listOf(QueryReferenceDocument.ExactSymbol(exact))))
        val intent = ChangeIntentDocument.AddDeclaration(exact, refined(ProtocolText.parse("fun added() = Unit")))

        for (work in
            listOf(
                query(QueryFromDocument.References(references)),
                query(QueryFromDocument.Result(result)),
                HostedRequest.PlanChange(root, ChangePlanRequest(intent)),
            )) assertEquals(ModelInputDemand.Latest, work.demand)
        for (work in
            listOf(
                HostedRequest.ApplyChange(root, ChangeApplyRequest(exact)),
                HostedRequest.RecoverChange(root, ChangeRecoverRequest(exact)),
            )) assertEquals(ModelInputDemand.EarlierAnswer, work.demand)
    }

    private fun requests(name: String): List<String> =
        checkNotNull(javaClass.getResource("/ide-hosted/$name")).readText().trim().lines()

    private fun decoded(request: String): HostedRequest =
        assertInstanceOf<Refinement.Refined<HostedRequest>>(HostedRequests.decode(request)).value

    @Test
    fun `wire parser closes operation and field shapes before semantic admission`() {
        assertTrue(
            HostedRequests.decode("""{"type":"CLASS_LOOKUP","root":"/workspace","name":"Refinement"}""")
                is Refinement.Refined
        )
        for (request in
            listOf(
                "{}",
                """{"type":"CLASS_LOOKUP","root":"/workspace","name":1}""",
                """{"type":"IMPORT","root":"/workspace"}""",
                """{"type":"DESCRIBE","root":"/workspace","extra":true}""",
                """{"type":"DESCRIBE","type":"DESCRIBE","root":"/workspace"}""",
                """{type:"DESCRIBE",root:"/workspace"}""",
                """{"type":"DESCRIBE","root":"/workspace"}{}""",
            )) {
            assertEquals(Refinement.Rejected(HostedEndpointFailure.INVALID_REQUEST), HostedRequests.decode(request))
        }
    }
}
