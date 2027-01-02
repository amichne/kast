package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class WorkspaceStopTest {
    @TempDir lateinit var temporary: Path

    private fun store() =
        ContainerStore(
            temporary.toRealPath().resolve("manager"),
            (ContainerPlatform.current() as Refinement.Refined).value,
        )

    @Test
    fun `stop all attempts every Host after one is rejected and reports each workspace`() {
        val store = store()
        val (unsettled, settled) = retirementContainers(store, temporary)
        val attempted = mutableListOf<ContainerId>()
        val result =
            stopManagedWorkspaces(store, WorkspaceScope.All, temporary) {
                attempted += it.id
                if (it.id == unsettled.id) Refinement.Rejected(ContainerFailure.SHUTDOWN_FAILED)
                else Refinement.Refined(Unit)
            }
        val hosts = (result as Refinement.Refined).value
        assertEquals(
            setOf(
                WorkspaceHostStop.Rejected(unsettled.workspace.toString(), ContainerFailure.SHUTDOWN_FAILED),
                WorkspaceHostStop.Stopped(settled.workspace.toString()),
            ),
            hosts.toSet(),
        )
        assertEquals(setOf(unsettled.id, settled.id), attempted.toSet())
        assertEquals(2, attempted.size)
        assertFalse(Files.exists(unsettled.directory.resolve("generation-retirement.json")))
        assertTrue(Files.exists(settled.directory.resolve("generation-retirement.json")))
        assertFalse(Files.exists(store.root.resolve(SHUTDOWN_FENCE)))
    }

    @Test
    fun `stop all stops the readable Hosts when one record is damaged`() {
        val store = store()
        val containers = retirementContainers(store, temporary)
        val damaged = store.containers.resolve("a".repeat(64))
        Files.createDirectory(damaged, PosixFilePermissions.asFileAttribute(containerDirectoryMode))
        val result = stopManagedWorkspaces(store, WorkspaceScope.All, temporary) { Refinement.Refined(Unit) }
        val hosts = (result as Refinement.Refined).value
        assertEquals(
            containers.map { WorkspaceHostStop.Stopped(it.workspace.toString()) }.toSet() +
                WorkspaceHostStop.Rejected(damaged.toString(), ContainerFailure.INVALID_RECORD),
            hosts.toSet(),
        )
        assertEquals(
            WorkspaceStopOutcome.Incomplete(ContainerFailure.INVALID_RECORD, hosts),
            workspaceStopOutcome(result),
        )
    }

    @Test
    fun `a cancelled Host stop ends the remaining attempts`() {
        val store = store()
        val containers = retirementContainers(store, temporary)
        val attempted = mutableListOf<AdmittedContainer>()
        val result =
            stopManagedWorkspaces(store, WorkspaceScope.All, temporary) {
                attempted += it
                Refinement.Rejected(ContainerFailure.CANCELLED_INTERRUPT)
            }
        val first = attempted.single()
        assertEquals(
            Refinement.Refined(
                listOf(WorkspaceHostStop.Rejected(first.workspace.toString(), ContainerFailure.CANCELLED_INTERRUPT))
            ),
            result,
        )
        for (container in containers) assertFalse(
            Files.exists(container.directory.resolve("generation-retirement.json"))
        )
    }

    @Test
    fun `a partial stop is one document with each attempted Host`() {
        val hosts =
            listOf(
                WorkspaceHostStop.Stopped("/work/alpha"),
                WorkspaceHostStop.Rejected("/work/beta", ContainerFailure.SHUTDOWN_FAILED),
                WorkspaceHostStop.Rejected("/work/gamma", ContainerFailure.BUSY),
            )
        val outcome = workspaceStopOutcome(Refinement.Refined(hosts))
        assertEquals(WorkspaceStopOutcome.Incomplete(ContainerFailure.SHUTDOWN_FAILED, hosts), outcome)
        val encoded = managementJson.encodeToJsonElement<WorkspaceStopOutcome>(outcome).jsonObject
        assertEquals(setOf("type", "failure", "hosts"), encoded.keys)
        assertEquals("INCOMPLETE", encoded.getValue("type").jsonPrimitive.content)
        assertEquals("SHUTDOWN_FAILED", encoded.getValue("failure").jsonPrimitive.content)
        assertEquals(
            listOf(
                mapOf("type" to "STOPPED", "workspace" to "/work/alpha"),
                mapOf("type" to "REJECTED", "workspace" to "/work/beta", "failure" to "SHUTDOWN_FAILED"),
                mapOf("type" to "REJECTED", "workspace" to "/work/gamma", "failure" to "BUSY"),
            ),
            encoded.getValue("hosts").jsonArray.map { host ->
                host.jsonObject.mapValues { it.value.jsonPrimitive.content }
            },
        )
        assertEquals(
            "Stopped 1 of 3 attempted workspace Hosts.\n" +
                "  STOPPED  /work/alpha\n" +
                "  SHUTDOWN_FAILED  /work/beta\n" +
                "  BUSY  /work/gamma",
            workspaceStopReport(outcome as WorkspaceStopOutcome.Incomplete),
        )
    }

    @Test
    fun `a stop that an unfinished edit prevents names the command that ends the edit`() {
        val hosts = listOf(WorkspaceHostStop.Rejected("/work/two words", ContainerFailure.EDIT_UNFINISHED))
        assertEquals(
            "Stopped 0 of 1 attempted workspace Hosts.\n" +
                "  EDIT_UNFINISHED  /work/two words\n" +
                "    An edit did not finish. Run: kast edit restore --workspace '/work/two words'",
            workspaceStopReport(WorkspaceStopOutcome.Incomplete(ContainerFailure.EDIT_UNFINISHED, hosts)),
        )
        assertEquals(
            "kast: stop: EDIT_UNFINISHED; an edit of that workspace did not finish, so its Host still runs. " +
                "Run kast edit restore --workspace PATH, then stop that workspace again",
            workspaceStopFailure(ContainerFailure.EDIT_UNFINISHED, WorkspaceScope.All),
        )
    }

    @Test
    fun `complete and unattempted stops keep their documents`() {
        val stopped =
            managementJson
                .encodeToJsonElement<WorkspaceStopOutcome>(
                    workspaceStopOutcome(Refinement.Refined(listOf(WorkspaceHostStop.Stopped("/work/alpha"))))
                )
                .jsonObject
        assertEquals(setOf("type", "workspaces"), stopped.keys)
        assertEquals("STOPPED", stopped.getValue("type").jsonPrimitive.content)
        assertEquals(listOf("/work/alpha"), stopped.getValue("workspaces").jsonArray.map { it.jsonPrimitive.content })
        val rejected =
            managementJson
                .encodeToJsonElement<WorkspaceStopOutcome>(
                    workspaceStopOutcome(Refinement.Rejected(ContainerFailure.INVALID_RECORD))
                )
                .jsonObject
        assertEquals(
            mapOf("type" to "REJECTED", "failure" to "INVALID_RECORD"),
            rejected.mapValues { it.value.jsonPrimitive.content },
        )
    }

    @Test
    fun `a cancellation is the reported failure of a partial stop`() {
        val hosts =
            listOf(
                WorkspaceHostStop.Rejected("/work/alpha", ContainerFailure.SHUTDOWN_FAILED),
                WorkspaceHostStop.Rejected("/work/beta", ContainerFailure.CANCELLED_TERMINATE),
            )
        assertEquals(
            WorkspaceStopOutcome.Incomplete(ContainerFailure.CANCELLED_TERMINATE, hosts),
            workspaceStopOutcome(Refinement.Refined(hosts)),
        )
    }

    @Test
    fun `stop failure hints never repeat the selection that failed`() {
        val failed = workspaceStopFailure(ContainerFailure.SHUTDOWN_FAILED, WorkspaceScope.All)
        assertEquals(
            "kast: stop: SHUTDOWN_FAILED; the Host diagnostic above names the cause; " +
                "retry that workspace with kast stop --workspace PATH",
            failed,
        )
        assertFalse(failed.contains("--all"))
        assertEquals(
            "kast: stop: INVALID_RECORD",
            workspaceStopFailure(ContainerFailure.INVALID_RECORD, WorkspaceScope.All),
        )
        assertEquals(
            "kast: stop: NOT_FOUND; select a recorded workspace with --workspace PATH, or use --all",
            workspaceStopFailure(ContainerFailure.NOT_FOUND, WorkspaceScope.Current),
        )
        assertEquals(
            "kast: stop: BUSY; a request is running in that workspace; retry after it finishes",
            workspaceStopFailure(ContainerFailure.BUSY, WorkspaceScope.All),
        )
    }
}
