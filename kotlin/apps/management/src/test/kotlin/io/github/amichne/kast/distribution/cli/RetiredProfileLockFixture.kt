package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.HostedEndpointPaths
import io.github.amichne.kast.distribution.managed.SelectedIdeInstallation
import io.github.amichne.kast.distribution.managed.SelectedIdeLaunch
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.HostIndexProgress
import io.github.amichne.kast.protocol.contract.HostModelActivity
import io.github.amichne.kast.protocol.contract.HostPreparationProgress
import io.github.amichne.kast.protocol.contract.HostProgressRecord
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.io.TempDir

internal abstract class RetiredProfileLockFixture {
    @TempDir lateinit var temporary: Path
    protected lateinit var store: ContainerStore
    protected lateinit var host: AdmittedContainer
    protected lateinit var lock: Path
    protected lateinit var namespace: Path
    protected lateinit var lifecycle: Path
    protected lateinit var semantic: Path
    protected val refused = Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)

    @BeforeEach
    fun privateWorkspace() {
        store =
            ContainerStore(
                temporary.toRealPath().resolve("store"),
                (ContainerPlatform.current() as Refinement.Refined).value,
            )
        host =
            (store.create(
                    ContainerCommand.Create("workspace", null, null, false),
                    Files.createDirectory(temporary.resolve("workspace")),
                    containerRuntimeFixture(store, launcher = fixtureLauncher()),
                ) as Refinement.Refined)
                .value
        Files.writeString(host.workspace.resolve("settings.gradle.kts"), "")
        preparePrivateEndpoints()
    }

    protected fun preparePrivateEndpoints() {
        val plugins = (selectedContainerPlugins(host) as Refinement.Refined).value
        lock = plugins.parent.resolve(".lock")
        val privateDirectory = PosixFilePermissions.asFileAttribute(containerDirectoryMode)
        namespace = Files.createDirectory(HostedEndpointPaths.root(host.home), privateDirectory)
        lifecycle =
            HostedEndpointPaths.directory(host.home, HostedEndpointPaths.Family.LIFECYCLE, host.runtime.home.toString())
        semantic =
            HostedEndpointPaths.directory(host.home, HostedEndpointPaths.Family.SEMANTIC, host.workspace.toString())
        for (endpoint in listOf(lifecycle, semantic)) {
            Files.createDirectories(endpoint, privateDirectory)
            Files.createFile(endpoint.resolve("owner.lock"))
        }
    }

    @AfterEach
    fun removePrivateEndpoints() {
        if (::namespace.isInitialized) assertTrue(namespace.toFile().deleteRecursively())
    }

    protected fun stop(retire: (AdmittedContainer) -> Refinement<Unit, ContainerFailure>) =
        workspaceStopOutcome(
            stopManagedWorkspaces(store = store, scope = WorkspaceScope.All, directory = temporary, retire = retire)
        )

    protected fun success() = WorkspaceStopOutcome.Stopped(listOf(host.workspace.toString()))

    protected fun rejected() =
        WorkspaceStopOutcome.Incomplete(
            ContainerFailure.PROFILE_LOCK_UNPROVEN,
            listOf(WorkspaceHostStop.Rejected(host.workspace.toString(), ContainerFailure.PROFILE_LOCK_UNPROVEN)),
        )

    protected fun exitedPid(): Long {
        val child = ProcessBuilder("true").start()
        assertEquals(0, child.waitFor())
        return child.pid()
    }

    protected fun restore(owner: RetiredHostIdentity) {
        Files.writeString(lock, owner.pid.toString())
        writeContainerRecord(host.state.resolve(HostProgressRecord.FILE_NAME), progress(owner))
    }

    protected fun progress(owner: RetiredHostIdentity) =
        HostProgressRecord(
            owner.lifetime,
            owner.pid,
            HostPreparationProgress.Ready,
            HostModelActivity.IDLE,
            HostIndexProgress.NoProject,
            1,
        )

    protected fun hostProofPath(): Path = host.hostRetirement((retirementIdentity(host) as Refinement.Refined).value)

    protected fun recordedHost(): HostRetirementReceipt {
        assertEquals(Refinement.Refined(Unit), admitContainerRetirement(host))
        val receipt = (readRetiredHost(host) as Refinement.Refined).value
        assertEquals(retirementBinding(host), receipt.generation)
        assertEquals(1, receipt.schemaVersion)
        return receipt
    }

    protected fun restoreRetiredMarker(): RetiredHostIdentity =
        cleanStop().also { Files.writeString(lock, it.pid.toString()) }

    /**
     * Ubuntu's multicall cat rejects the launcher name "idea". The shell accepts an explicit program. On macOS, /bin/sh
     * re-executes another shell, so the live command would not be the launcher, and the system kills a relocated copy
     * of an Apple-signed binary. There the launcher is /bin/dash with a local ad hoc signature.
     */
    protected fun fixtureLauncher(): ByteArray {
        val platform = (ContainerPlatform.current() as Refinement.Refined).value
        if (!platform.publicName.startsWith("macos")) return Files.readAllBytes(Path.of("/bin/sh"))
        val copy = Files.copy(Path.of("/bin/dash"), Files.createTempDirectory(temporary, "launcher").resolve("idea"))
        val signing =
            ProcessBuilder("codesign", "--force", "--sign", "-", copy.toString()).redirectErrorStream(true).start()
        val output = signing.inputStream.readAllBytes().decodeToString()
        assertEquals(0, signing.waitFor(), "codesign could not sign the fixture launcher: $output")
        return Files.readAllBytes(copy)
    }

    /** The fixture launcher signals readiness and waits for EOF before its controlled exit. */
    protected fun cleanStop(): RetiredHostIdentity {
        val launch = SelectedIdeInstallation.resolve(host.runtime.home) as SelectedIdeLaunch.Resolved
        val child =
            ProcessBuilder(launch.executable, "-c", "printf R; read -r line || exit 0")
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start()
        try {
            assertEquals('R'.code, child.inputStream.read())
            val owner = RetiredHostIdentity(child.pid(), UUID.randomUUID().toString())
            restore(owner)
            val descriptor = lifecycle.resolve("endpoint.json")
            writeContainerRecord(descriptor, advertisement(owner, child.info().startInstant().get().toEpochMilli()))
            val result =
                stopManagedWorkspaces(store, WorkspaceScope.Explicit(host.workspace), temporary) {
                    assertEquals(host.id, it.id)
                    child.outputStream.close()
                    assertEquals(0, child.waitFor())
                    Files.delete(descriptor)
                    Files.delete(lock)
                    Refinement.Refined(Unit)
                }
            assertEquals(success(), workspaceStopOutcome(result))
            assertEquals(owner, recordedHost().retiredHost)
            return owner
        } finally {
            child.outputStream.close()
            child.waitFor()
        }
    }

    private fun advertisement(owner: RetiredHostIdentity, started: Long) =
        ApplicationEndpointDocument(
            "KAST_IDE_ENDPOINT",
            3,
            host.runtime.home.toString(),
            lifecycle.resolve("host.sock").toString(),
            owner.pid,
            owner.lifetime,
            "kast.workspace.lifecycle.v2",
            listOf("WORKSPACE_LIFECYCLE"),
            LoadedApplicationHost(
                ApplicationRuntimeIdentity(
                    host.runtime.home.toString(),
                    lock.parent.toString(),
                    owner.pid,
                    started,
                    owner.lifetime,
                    ApplicationHostBuild("9.8.7", "a".repeat(40), "b".repeat(40)),
                ),
                ApplicationHostCompatibility(
                    "263.1.1",
                    "263.1.1-IJ",
                    "9.8.7",
                    ApplicationHostedContract(
                        "HOSTED_CONTRACT",
                        "kast.ide-hosted.runtime.v1",
                        "sha256:" + "c".repeat(64),
                        "sha256:" + "d".repeat(64),
                        listOf("query.run"),
                    ),
                ),
            ),
        )
}
