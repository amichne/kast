package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir

class ManagedRetirementReportTest {
    @Test
    @Timeout(10)
    fun `a Host that does not stop is named with the failure its service child reported`(@TempDir temporary: Path) {
        val (store, workspace) = storeWithOneWorkspace(temporary)
        // The service child writes progress, then its failure document on standard error, as KastServiceMain does.
        val child =
            listOf(
                "/bin/sh",
                "-c",
                "printf 'progress\\n'; printf '%s\\n' " +
                    "'{\"type\":\"MANAGED_HEADLESS_SHUTDOWN_REJECTED\",\"failure\":\"HOST_NOT_SETTLED\"}' >&2; exit 64",
            )

        val result =
            retireAdmittedProduct(
                store,
                fence = { Refinement.Refined(Unit) },
                retireCoordinator = { error("a rejected Host must stop retirement before the coordinator") },
            ) { _, diagnostics ->
                val process = ProcessBuilder(child).redirectErrorStream(true).start()
                val _ = diagnostics.forward(process)
                assertEquals(64, process.waitFor())
                Refinement.Rejected(ContainerFailure.SHUTDOWN_FAILED)
            }

        val rejection = (result as Refinement.Rejected).failure
        assertEquals(
            ManagedRetirementRejection.Host(
                workspace.toString(),
                ContainerFailure.SHUTDOWN_FAILED,
                ServiceFailureCode("HOST_NOT_SETTLED"),
            ),
            rejection,
        )
        assertEquals(
            mapOf(
                "type" to "HOST_REJECTED",
                "workspace" to workspace.toString(),
                "failure" to "SHUTDOWN_FAILED",
                "reported" to "HOST_NOT_SETTLED",
            ),
            encodedFields(rejection),
        )
    }

    @Test
    fun `a Host that reports no document is named without a reported code`(@TempDir temporary: Path) {
        val (store, workspace) = storeWithOneWorkspace(temporary)

        val result =
            retireAdmittedProduct(store, { Refinement.Refined(Unit) }, { error("unexpected coordinator") }) { _, _ ->
                Refinement.Rejected(ContainerFailure.CANCELLED_TERMINATE)
            }

        // The absent report is an explicit null, so a reader can tell it from a missing field.
        assertEquals(
            mapOf(
                "type" to "HOST_REJECTED",
                "workspace" to workspace.toString(),
                "failure" to "CANCELLED_TERMINATE",
                "reported" to null,
            ),
            encodedFields((result as Refinement.Rejected).failure),
        )
    }

    /** The fence refuses each new request, so an edit found after the fence could never be restored. */
    @Test
    fun `an unfinished edit stops retirement before the fence`(@TempDir temporary: Path) {
        val (store, workspace) = storeWithOneWorkspace(temporary)

        val result =
            retireAdmittedProduct(
                store,
                fence = { error("the fence would refuse the restore") },
                retireCoordinator = { error("unexpected coordinator") },
                keepsHost = { true },
            ) { _, _ ->
                error("no Host is asked to stop")
            }

        assertEquals(
            mapOf(
                "type" to "HOST_REJECTED",
                "workspace" to workspace.toString(),
                "failure" to "EDIT_UNFINISHED",
                "reported" to null,
            ),
            encodedFields((result as Refinement.Rejected).failure),
        )
    }

    @Test
    fun `a coordinator that does not stop is named with its own failure code`(@TempDir temporary: Path) {
        val (store, _) = storeWithOneWorkspace(temporary)

        val result =
            retireAdmittedProduct(
                store,
                fence = { Refinement.Refined(Unit) },
                retireCoordinator = {
                    LifecycleEffect.Rejected(LifecycleFailure.CHILD_REJECTED, ServiceFailureCode("EXIT_UNOBSERVED"))
                },
            ) { _, _ ->
                Refinement.Refined(Unit)
            }

        assertEquals(
            mapOf("type" to "COORDINATOR_REJECTED", "failure" to "CHILD_REJECTED", "reported" to "EXIT_UNOBSERVED"),
            encodedFields((result as Refinement.Rejected).failure),
        )
    }

    @Test
    fun `a rejected fence names the workspaces and asks no Host to stop`(@TempDir temporary: Path) {
        val (store, _) = storeWithOneWorkspace(temporary)

        val result =
            retireAdmittedProduct(
                store,
                fence = { Refinement.Rejected(ContainerFailure.FENCE_REJECTED) },
                retireCoordinator = { error("unexpected coordinator") },
            ) { _, _ ->
                error("unexpected Host")
            }

        assertEquals(
            mapOf("type" to "WORKSPACES_REJECTED", "failure" to "FENCE_REJECTED"),
            encodedFields((result as Refinement.Rejected).failure),
        )
    }

    @Test
    fun `only an admitted service document is a report`() {
        val admitted =
            serviceJson.encodeToString(
                ServiceRejection.serializer(),
                ServiceRejection.Host(ServiceFailureCode("HOST_NOT_SETTLED")),
            )
        assertEquals(ServiceRejection.Host(ServiceFailureCode("HOST_NOT_SETTLED")), admitServiceRejection(admitted))
        for (line in
            listOf(
                null,
                "kast: managed-retirement: SHUTDOWN_FAILED",
                // Another variant of the service document, a code that is not a code, and an unknown field.
                admitted.replace("MANAGED_HEADLESS_SHUTDOWN_REJECTED", "management"),
                admitted.replace("HOST_NOT_SETTLED", "host not settled"),
                admitted.removeSuffix("}") + ",\"extra\":1}",
            )) assertNull(admitServiceRejection(line), line)
    }

    private val serviceJson = kotlinx.serialization.json.Json

    /** Each encoded field's text, with an encoded null kept as null. */
    private fun encodedFields(rejection: ManagedRetirementRejection): Map<String, String?> =
        kotlinx.serialization.json.Json.parseToJsonElement(rejection.asJson()).jsonObject.mapValues {
            it.value.jsonPrimitive.contentOrNull
        }

    @Test
    @Timeout(10)
    fun `a service child that exits non-zero carries its failure document`(@TempDir root: Path) {
        val result =
            NativeLifecycleChildExecutor.executeBounded(
                command =
                    listOf(
                        "/bin/sh",
                        "-c",
                        "printf 'noise\\n' >&2; printf '%s\\n' " +
                            "'{\"type\":\"semantic_coordinator\",\"failure\":\"EXIT_UNOBSERVED\"}' >&2; exit 64",
                        "retire-semantic",
                    ),
                directory = root,
                environment = emptyMap(),
                purpose = LifecycleChildPurpose.SERVICE,
                observe = {},
            )

        assertEquals(
            LifecycleChildObservation.Exited(64, ServiceRejection.Coordinator(ServiceFailureCode("EXIT_UNOBSERVED"))),
            result,
        )
    }

    private fun storeWithOneWorkspace(temporary: Path): Pair<ContainerStore, Path> {
        val store =
            ContainerStore(
                temporary.toRealPath().resolve("manager"),
                (ContainerPlatform.current() as Refinement.Refined).value,
            )
        val workspace = Files.createDirectory(temporary.resolve("workspace")).toRealPath()
        val created =
            store.create(
                ContainerCommand.Create("backend", null, null, false),
                workspace,
                containerRuntimeFixture(store),
            )
        check(created is Refinement.Refined)
        return store to workspace
    }
}
