package io.github.amichne.kast.cli.ide

import io.github.amichne.kast.appserver.DaemonChangeAction
import io.github.amichne.kast.appserver.DaemonOperationCall
import io.github.amichne.kast.appserver.DaemonOperationClient
import io.github.amichne.kast.appserver.DaemonOperationClientRejection
import io.github.amichne.kast.appserver.DaemonOperationFailure
import io.github.amichne.kast.appserver.DaemonOperationResult
import io.github.amichne.kast.appserver.ide.ExistingIdeClient
import io.github.amichne.kast.appserver.ide.ExistingIdeFailure
import io.github.amichne.kast.cli.command.CliRequestDocumentInput
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscoverer
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ChangeApplyRequest
import io.github.amichne.kast.protocol.contract.ProtocolText
import java.nio.file.Path
import java.util.Base64
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HostedChangeCliInputTest {
    private val identity = "plan:${"a".repeat(64)}"
    private val assertion =
        Base64.getUrlEncoder().withoutPadding().encodeToString("{}".toByteArray()) +
            "." +
            Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(64))

    @Test
    fun `canonical apply and recovery retain exact request identity`() {
        for (verb in listOf("apply", "recover")) {
            val root = canonicalRootFixture(Path.of("/workspace"))
            var calls = 0
            executeExistingIdeCli(
                argv = listOf("change", verb, "--stdin"),
                start = root.path,
                roots = CanonicalRootDiscoverer { CanonicalRootDiscovery.Discovered(root) },
                client =
                    ExistingIdeClient { _, operation ->
                        error("Change reached direct IDE: $operation")
                    },
                requestInput =
                    CliRequestDocumentInput.Provided(
                        Json.encodeToString(
                            ChangeApplyRequest.serializer(),
                            ChangeApplyRequest((ProtocolText.parse(identity) as Refinement.Refined).value),
                        )
                    ),
                read =
                    DaemonOperationClient { admittedRoot, call ->
                        assertEquals(root, admittedRoot)
                        val action = (call as DaemonOperationCall.Change).action
                        val actualIdentity =
                            when (action) {
                                is DaemonChangeAction.Apply -> {
                                    assertEquals("apply", verb)
                                    action.request.planIdentity.value
                                }
                                is DaemonChangeAction.Recover -> {
                                    assertEquals("recover", verb)
                                    action.request.planIdentity.value
                                }
                                else -> error("Unexpected change stage: $action")
                            }
                        assertEquals(identity, actualIdentity)
                        calls++
                        DaemonOperationResult.Rejected(
                            DaemonOperationClientRejection.Server(
                                DaemonOperationFailure.Host(ExistingIdeFailure.HOST_UNAVAILABLE)
                            )
                        )
                    },
            )
            assertEquals(1, calls)
        }
    }

    @Test
    fun `private flags and malformed envelopes fail before host effects`() {
        val malformed =
            listOf(
                """{"arguments":{"plan_identity":"$identity"},"approval":"$assertion","extra":1}""",
                """{"arguments":{"plan_identity":"$identity","plan_identity":"$identity"},"approval":"$assertion"}""",
                """{"arguments":{"plan_identity":"$identity"},"approval":"$assertion"} {}""",
                """{"arguments":{"plan_identity":"$identity"},"approval":"true"}""",
                """{"arguments":{"plan_identity":"invalid"},"approval":"$assertion"}""",
            )
        for (document in malformed) assertTrue(
            admitHostedCliInput(
                listOf("change", "apply", "--hosted-approved-invocation"),
                CliRequestDocumentInput.Provided(document),
            )
                is Refinement.Rejected
        )
        for (args in
            listOf(
                listOf("change", "plan", "--hosted-approval-prepare"),
                listOf("change", "apply", "--hosted-approved-invocation", "--hosted-approval-prepare"),
                listOf("ide", "status", "--hosted-approval-prepare"),
            )) {
            assertTrue(
                admitHostedCliInput(args, CliRequestDocumentInput.Deferred { error("must not read") })
                    is Refinement.Rejected
            )
        }
    }

    @Test
    fun `help does not consume stdin`() {
        assertTrue(
            admitHostedCliInput(
                listOf("change", "apply", "--help"),
                CliRequestDocumentInput.Deferred { error("must not read") },
            )
                is Refinement.Refined
        )
    }

    @Test
    fun `plan duplicate properties are rejected before canonical projection`() {
        assertTrue(
            admitHostedCliInput(
                listOf("change", "plan"),
                CliRequestDocumentInput.Provided("""{"intent":{},"intent":{}}"""),
            )
                is Refinement.Rejected
        )
    }
}
