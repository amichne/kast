package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.HostedServiceStatus
import io.github.amichne.kast.distribution.contract.InstalledBuildIdentity
import io.github.amichne.kast.distribution.contract.ManagementRoot
import io.github.amichne.kast.distribution.contract.UpdatePolicy
import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ManagementStatusTextTest {
    @Test
    fun `a pinned shutdown uses the installed producer to recommend a supported recovery`(@TempDir temporary: Path) {
        val fixture = productFixture(temporary)
        val root = fixture.installation.parent
        val layout = ManagementRoot.of(root).management
        val record = fixture.installation.resolve("share/kast/build-record.json")
        val published = containerJson.decodeFromString<ProductBuildRecord>(Files.readString(record))
        val executable = Files.createDirectories(fixture.installation.resolve("bin")).resolve("kast")
        Files.writeString(executable, "fixture Control")
        Files.writeString(layout.shutdownFence, "held")

        fun transaction(): String {
            val reference =
                fixture.reference.copy(buildRecordSha256 = sha256(record), policy = ProductSelectionPolicy.PinnedBuild)
            writeProductReference(fixture.installation, reference)
            writeProductManagement(fixture.installation, executable, reference)
            val status = readStatus(root, executable.toString())
            assertTrue(status.updatePolicy.value is UpdatePolicy.PinnedBuild)
            val pending = checkNotNull(status.unresolvedTransaction.value)
            assertEquals(setOf("records"), managementJson.encodeToJsonElement(pending).jsonObject.keys)
            assertEquals("held", Files.readString(layout.shutdownFence))
            return status.asText().lines().single { it.startsWith("Unresolved transaction:") }
        }

        assertTrue("`kast upgrade --repair`" in transaction())
        Files.writeString(record, containerJson.encodeToString(localProductRecord(published, fixture.reference.target)))
        assertEquals(
            "Unresolved transaction: shutdown fence; run `kast install --local-artifact DIR` to finish it",
            transaction(),
        )
        Files.createDirectories(layout.replacementRecovery)
        assertTrue("`kast upgrade`" in transaction())
    }

    @Test
    fun `running coordinator and Host read as plain lines`() {
        val host =
            LoadedApplicationHost(
                ApplicationRuntimeIdentity("/ide", "/profile", 42, 100, "host", ApplicationHostBuild("1.2.3", "", "")),
                ApplicationHostCompatibility("", "", "1.2.3", ApplicationHostedContract("", "", "", "", emptyList())),
            )
        assertEquals(
            """
            Command: /bin/kast
            Installation: /installation
            Control installed: 1.2.3
            Coordinator: running, version 1.2.3
            Installed build: developer-v1.2.3, commit $REVISION on main
            Update policy: follows the preview channel
            Unresolved transaction: none
            One-shot requests in flight: 0
            Workspace: /workspace
            Workspace runtime: runtime
            Workspace Host: running, version 1.2.3 (PID 42)
            Workspace dependencies: SHARED; Gradle home: /gradle
            Saved dependency configuration: matches creation
            Workspace seed: no eligible donor
            """
                .trimIndent(),
            status(Observation.verified("1.2.3"), RuntimeObservationFailure.NOT_OBSERVED_BY_COORDINATOR)
                .copy(workspaces = Observation.verified(listOf(workspace(Observation.verified(host)))))
                .asText(),
        )
    }

    @Test
    fun `stopped coordinator and Host read as not running`() {
        val stopped = RuntimeObservationFailure.COORDINATOR_NOT_RUNNING
        val absent = Observation.unavailable<LoadedApplicationHost>(ApplicationHostFailure.DESCRIPTOR_ABSENT.name)
        val status = status(Observation.unavailable(stopped.name), stopped)
        assertEquals(
            """
            Command: /bin/kast
            Installation: /installation
            Control installed: 1.2.3
            Coordinator: not running
            Installed build: developer-v1.2.3, commit $REVISION on main
            Update policy: follows the preview channel
            Unresolved transaction: none
            One-shot requests in flight: 0
            Workspace: none prepared in this scope
            """
                .trimIndent(),
            status.asText(),
        )
        val recorded = status.copy(workspaces = Observation.verified(listOf(workspace(absent)))).asText()
        assertTrue("Workspace Host: not running" in recorded.lines(), recorded)
    }

    @Test
    fun `a remaining workspace lock explains why stop requires ownership proof`() {
        val host = Observation.unavailable<LoadedApplicationHost>(ApplicationHostFailure.PROFILE_LOCK_PRESENT.name)
        val status =
            status(Observation.verified("1.2.3"), RuntimeObservationFailure.NOT_OBSERVED_BY_COORDINATOR)
                .copy(workspaces = Observation.verified(listOf(workspace(host))))
        val text = status.asText()
        assertTrue("Workspace Host: no endpoint advertised. A profile lock remains." in text, text)
        assertTrue("kast stop --workspace PATH" in text, text)
    }

    @Test
    fun `unknown coordinator state names its reason`() {
        val expected =
            mapOf(
                RuntimeObservationFailure.COORDINATOR_STARTING to "starting",
                RuntimeObservationFailure.COORDINATOR_SOCKET_REMAINS to
                    "recorded process exited. A query checks the remaining socket before startup.",
                RuntimeObservationFailure.COORDINATOR_SOCKET_MISMATCH to
                    "startup blocked. The socket differs from the exited coordinator’s socket. " +
                        "Run `kast reset` to preview recovery.",
                RuntimeObservationFailure.COORDINATOR_SOCKET_UNRECORDED to
                    "startup blocked. No coordinator record identifies the socket. " +
                        "Run `kast reset` to preview recovery.",
                RuntimeObservationFailure.COORDINATOR_SOCKET_UNVERIFIED to
                    "startup blocked. Socket ownership could not be verified. " +
                        "Run `kast reset` to preview recovery.",
                RuntimeObservationFailure.COORDINATOR_STARTUP_REJECTED to "not running; its last startup failed",
                RuntimeObservationFailure.EXCHANGE_UNAVAILABLE to "could not tell (no answer on its socket)",
                RuntimeObservationFailure.RESPONSE_REJECTED to "could not tell (response rejected)",
            )
        for ((failure, text) in expected) {
            val lines = status(Observation.unavailable(failure.name), failure).asText().lines()
            assertTrue("Coordinator: $text" in lines, lines.toString())
        }
    }

    @Test
    fun `an unresolved transaction names the command that finishes it`() {
        val fence = PendingInstallationRecord.SHUTDOWN_FENCE
        val receipt = PendingInstallationRecord.REPLACEMENT_RECEIPT
        val pinned = UpdatePolicy.PinnedBuild(InstalledBuildIdentity("v1.2.3", "1.2.3", REVISION, REVISION))
        val expected =
            listOf(
                Triple(
                    listOf(fence, receipt),
                    UpdatePolicy.TrackStable,
                    "shutdown fence, replacement receipt; run `kast upgrade` to finish it",
                ),
                Triple(listOf(fence), UpdatePolicy.TrackMain, "shutdown fence; run `kast upgrade` to finish it"),
                // A pin rejects an unqualified upgrade, so a held shutdown reinstalls the installed build.
                Triple(listOf(fence), pinned, "shutdown fence; run `kast upgrade --repair` to finish it"),
                // A journal finishes whatever an upgrade selects.
                Triple(
                    listOf(fence, receipt),
                    pinned,
                    "shutdown fence, replacement receipt; run `kast upgrade` to finish it",
                ),
            )
        for ((records, policy, text) in expected) {
            val lines =
                status(Observation.verified("1.2.3"), RuntimeObservationFailure.NOT_OBSERVED_BY_COORDINATOR)
                    .copy(
                        updatePolicy = Observation.verified(policy),
                        unresolvedTransaction = Observation.verified(PendingInstallationRecords(records)),
                    )
                    .asText()
                    .lines()
            assertTrue("Unresolved transaction: $text" in lines, lines.toString())
        }
    }

    @Test
    fun `coordinator observation keeps its workspaces and connections`() {
        val lines =
            status(Observation.verified("1.2.3"), RuntimeObservationFailure.NOT_OBSERVED_BY_COORDINATOR)
                .copy(
                    activeWorkspaces = Observation.verified(listOf("/one", "/two")),
                    liveConnections = Observation.verified(2),
                )
                .asText()
                .lines()
        assertTrue("Active workspaces: /one, /two" in lines, lines.toString())
        assertTrue("Live connections: 2" in lines, lines.toString())
    }

    private fun status(loaded: Observation<String>, failure: RuntimeObservationFailure) =
        InstallationStatus(
            commandPath = "/bin/kast",
            resolvedInstallationPath = Observation.verified("/installation"),
            installedVersion = Observation.verified("1.2.3"),
            loadedVersion = loaded,
            activeWorkspaces = Observation.unavailable(failure.name),
            liveConnections = Observation.unavailable(failure.name),
            oneShotRequestsInFlight = Observation.verified(0),
            hostedServices = Observation.unavailable<List<HostedServiceStatus>>(failure.name),
            installedBuild =
                Observation.verified(
                    InstalledBuildIdentity("developer-v1.2.3", "1.2.3", REVISION, "b".repeat(40), REVISION)
                ),
            updatePolicy = Observation.verified(UpdatePolicy.TrackMain),
            unresolvedTransaction = Observation.verified(PendingInstallationRecords(emptyList())),
            workspaces = Observation.unavailable(ContainerFailure.NOT_FOUND.name),
        )

    @Test
    fun `a workspace line names each unfinished edit and the command that ends it`() {
        val host = Observation.unavailable<LoadedApplicationHost>(ApplicationHostFailure.DESCRIPTOR_ABSENT.name)
        fun editLines(edits: Observation<List<UnfinishedEditStatus>>) =
            status(Observation.verified("1.2.3"), RuntimeObservationFailure.NOT_OBSERVED_BY_COORDINATOR)
                .copy(workspaces = Observation.verified(listOf(workspace(host, edits))))
                .asText()
                .lines()
                .filter { it.startsWith("Unfinished edit") }
        val edit =
            UnfinishedEditStatus(
                edit = "plan:${"a".repeat(64)}",
                file = "/workspace/src/Main.kt",
                command = "kast edit restore --workspace /workspace",
            )
        assertEquals(emptyList<String>(), editLines(Observation.verified(emptyList())))
        assertEquals(
            listOf(
                "Unfinished edit: /workspace/src/Main.kt. If no edit runs now, end it with: " +
                    "kast edit restore --workspace /workspace"
            ),
            editLines(Observation.verified(listOf(edit))),
        )
        assertEquals(
            listOf("Unfinished edits: could not tell (record rejected)"),
            editLines(Observation.unavailable("RECORD_REJECTED")),
        )
    }

    private fun workspace(
        host: Observation<LoadedApplicationHost>,
        unfinishedEdits: Observation<List<UnfinishedEditStatus>> = Observation.verified(emptyList()),
    ) =
        ManagedWorkspaceStatus.Recorded(
            id = "id",
            workspace = "/workspace",
            runtimeArchiveSha256 = Observation.verified("runtime"),
            host = host,
            dependencySharing = WorkspaceDependencySharing.SHARED,
            gradleHome = "/gradle",
            savedDependencyConfiguration = Observation.verified(WorkspaceDependencyMatch.MATCHES_CREATION),
            seed = Observation.verified(WorkspaceSeedRecord(WorkspaceSeedResult.NoEligibleDonor)),
            hostStages = PassiveHostStages.at(PassiveHostStep.COMPLETE),
            progress = Observation.unavailable(WorkspaceProgressFailure.HOST_NOT_OBSERVED.name),
            unfinishedEdits = unfinishedEdits,
        )
}

private val REVISION = "a".repeat(40)
