package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.protocol.contract.CanonicalOperation
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class PassiveApplicationHostTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `recorded passive identities are admitted while unrecorded and mixed lines reject`() {
        val fixture = fixture()
        val original =
            managementJson.decodeFromString<Advertisement<LoadedApplicationHost>>(Files.readString(fixture.descriptor))
        // A workspace on the pinned baseline's runtime keeps reporting its running Host.
        val recorded = listOf("262.7307.200", "263.7307.200", pinnedBaselinePlatformBuild())
        for (build in recorded + listOf("261.7307.200", "264.7307.200", "263.7307")) {
            val loaded =
                fixture.loaded.copy(
                    compatibility = fixture.loaded.compatibility.copy(ideBuild = build, kotlinPluginBuild = "$build-IJ")
                )
            Files.writeString(fixture.descriptor, managementJson.encodeToString(original.copy(application = loaded)))
            val actual = readApplicationHost(fixture.root, fixture.home) { fixture.process }
            if (build in recorded) assertEquals(Observation.verified(loaded), actual, build)
            else assertEquals(ObservationState.UNAVAILABLE, actual.state, build)
        }
        val mixed =
            fixture.loaded.copy(
                compatibility =
                    fixture.loaded.compatibility.copy(ideBuild = "263.7307.200", kotlinPluginBuild = "262.7307.200-IJ")
            )
        Files.writeString(fixture.descriptor, managementJson.encodeToString(original.copy(application = mixed)))
        assertEquals(
            ObservationState.UNAVAILABLE,
            readApplicationHost(fixture.root, fixture.home) { fixture.process }.state,
        )
    }

    @Test
    fun `a Host that advertises every canonical operation is loaded`() {
        val fixture = fixture()
        val loaded = fixture.loadedWith(CanonicalOperation.entries.map { it.id.value })
        fixture.advertise(loaded)
        val actual = readApplicationHost(fixture.root, fixture.home) { fixture.process }
        assertEquals(Observation.verified(loaded), actual)
    }

    @Test
    fun `an unknown, repeated or absent capability rejects before process inspection`() {
        val fixture = fixture()
        for (capabilities in listOf(listOf("query.run", "query.unknown"), listOf("query.run", "query.run"), listOf())) {
            fixture.advertise(fixture.loadedWith(capabilities))
            val rejected =
                inspectApplicationHost(fixture.root, fixture.home) {
                    error("capability admission precedes process inspection")
                }
            assertEquals(
                Observation.unavailable<LoadedApplicationHost>("DESCRIPTOR_REJECTED"),
                rejected.observation,
                capabilities.toString(),
            )
            assertEquals(PassiveHostStep.DESCRIPTOR_ADMISSION, rejected.stage, capabilities.toString())
        }
    }

    @Test
    fun `passive status keeps managed ownership and rejects retired desktop members`() {
        val fixture = fixture()
        val original =
            managementJson.decodeFromString<Advertisement<LoadedApplicationHost>>(Files.readString(fixture.descriptor))
        val encoded = managementJson.encodeToString(original.copy(application = fixture.loaded))
        Files.writeString(fixture.descriptor, encoded)
        val actual = readApplicationHost(fixture.root, fixture.home) { fixture.process }
        assertEquals(Observation.verified(fixture.loaded), actual)
        // A Host identity has no mode or automatic plugin reload switch; each retired member rejects at decoding.
        for (retired in listOf("\"autoReload\":\"ENABLED\"", "\"autoReload\":\"DISABLED\"", "\"mode\":\"DESKTOP\"")) {
            val unknown = encoded.replace("\"runtimeIdentity\":{", "\"runtimeIdentity\":{$retired,")
            assertTrue(unknown != encoded)
            Files.writeString(fixture.descriptor, unknown)
            val rejected =
                inspectApplicationHost(fixture.root, fixture.home) {
                    error("unknown ownership precedes process inspection")
                }
            assertTrue(rejected is PassiveHostInspection.Rejected, retired)
            assertEquals(
                Observation.unavailable<LoadedApplicationHost>("DESCRIPTOR_REJECTED"),
                rejected.observation,
                retired,
            )
            assertEquals(PassiveHostStep.DESCRIPTOR_DECODE, rejected.stage, retired)
        }
    }

    @Test
    fun `passive application identity works without a project or coordinator`() {
        val fixture = fixture()
        val before = Files.readAllBytes(fixture.descriptor)
        val status =
            readApplicationHost(fixture.root, fixture.home) { pid ->
                assertEquals(42, pid)
                fixture.process
            }
        assertEquals(Observation.verified(fixture.loaded), status)
        assertEquals("9.8.7", status.value?.runtimeIdentity?.buildIdentity?.version)
        assertTrue(before.contentEquals(Files.readAllBytes(fixture.descriptor)))
        assertTrue(Files.notExists(fixture.root.resolve("installation/state/epoch.json")))
    }

    @Test
    fun `a stale PID start or foreign launcher cannot qualify loaded identity`() {
        val fixture = fixture()
        for (process in
            listOf(
                fixture.process.copy(processStartEpochMillis = 999),
                fixture.process.copy(executable = "/foreign/idea"),
            )) {
            val status = readApplicationHost(fixture.root, fixture.home) { process }
            assertEquals(ObservationState.UNAVAILABLE, status.state)
            assertEquals("PROCESS_IDENTITY_MISMATCH", status.reason)
        }
    }

    @Test
    fun `a symlink advertisement cannot redirect passive reads`() {
        val fixture = fixture()
        val protected = temporary.resolve("protected.json")
        Files.writeString(protected, "preserve this file")
        Files.delete(fixture.descriptor)
        Files.createSymbolicLink(fixture.descriptor, protected)
        val status =
            readApplicationHost(fixture.root, fixture.home) { error("symlink rejection precedes process inspection") }
        assertEquals("DESCRIPTOR_UNAVAILABLE", status.reason)
        assertEquals("preserve this file", Files.readString(protected))
    }

    @Test
    fun `an absent advertisement stays distinct from one that cannot be read`() {
        val fixture = fixture()
        Files.delete(fixture.descriptor)
        val status = readApplicationHost(fixture.root, fixture.home) { error("absence precedes process inspection") }
        assertEquals("DESCRIPTOR_ABSENT", status.reason)
    }

    @Test
    fun `a different profile or lifetime rejects before process inspection`() {
        val fixture = fixture()
        val original =
            managementJson.decodeFromString<Advertisement<LoadedApplicationHost>>(Files.readString(fixture.descriptor))
        for (document in
            listOf(
                original.copy(host = UUID(0, 99).toString()),
                original.copy(
                    application =
                        fixture.loaded.copy(
                            runtimeIdentity = fixture.loaded.runtimeIdentity.copy(profile = "/foreign/profile")
                        )
                ),
            )) {
            Files.writeString(fixture.descriptor, managementJson.encodeToString(document))
            val status =
                readApplicationHost(fixture.root, fixture.home) {
                    error("identity mismatch precedes process inspection")
                }
            assertEquals(ObservationState.UNAVAILABLE, status.state)
            assertEquals("DESCRIPTOR_REJECTED", status.reason)
        }
    }

    @Test
    fun `managed Host advertisement with Gradle identity admits the exact process`() {
        val fixture = fixture()
        val descriptor =
            managementJson.decodeFromString<
                Advertisement<io.github.amichne.kast.protocol.contract.IdeHostApplicationAdvertisement>
            >(
                Files.readString(fixture.descriptor)
            )
        val application = descriptor.application.copy(gradleImportEnvironmentIdentity = "e".repeat(64))
        Files.writeString(fixture.descriptor, managementJson.encodeToString(descriptor.copy(application = application)))
        val admitted = inspectApplicationHost(fixture.root, fixture.home) { fixture.process }
        assertEquals(ObservationState.VERIFIED, admitted.observation.state)
        val stages = PassiveHostStages.at(admitted.stage)
        assertEquals(PassiveDescriptorState.ADMITTED, stages.descriptor)
        assertEquals(PassiveProcessState.MATCHED, stages.process)
        assertEquals(PassiveProbeState.UNEXAMINED, stages.semanticReadiness)
        assertEquals(PassiveProbeState.UNEXAMINED, stages.transport)
        Files.writeString(
            fixture.descriptor,
            managementJson.encodeToString(
                descriptor.copy(application = application.copy(gradleImportEnvironmentIdentity = "invalid"))
            ),
        )
        val rejected =
            inspectApplicationHost(fixture.root, fixture.home) { error("Unadmitted descriptor supplied a PID") }
        assertEquals(PassiveHostStep.DESCRIPTOR_DECODE, rejected.stage)
        assertEquals(PassiveProcessState.UNEXAMINED, PassiveHostStages.at(rejected.stage).process)
    }

    private fun fixture(): Fixture {
        val fixture = createLifecycleFixture(temporary)
        val idea = temporary.toRealPath().resolve("IDE.app/Contents")
        Files.writeString(
            idea.resolve("Resources/product-info.json"),
            managementJson.encodeToString(
                Product("263.1.1", listOf(Launch("macOS", "aarch64", "../MacOS/idea")), "IntelliJIdea2026.3")
            ),
        )
        val profile =
            Files.createDirectories(fixture.home.resolve("Library/Application Support/JetBrains/IntelliJIdea2026.3"))
        val host = UUID(0, 1).toString()
        val loaded = loadedHost(idea, profile, host)
        val hash =
            MessageDigest.getInstance("SHA-256").digest(idea.toString().toByteArray()).take(16).joinToString("") {
                "%02x".format(it)
            }
        val directory =
            Files.createDirectories(
                io.github.amichne.kast.distribution.contract.HostedEndpointPaths.family(
                        fixture.home,
                        io.github.amichne.kast.distribution.contract.HostedEndpointPaths.Family.LIFECYCLE,
                    )
                    .resolve(hash)
            )
        val descriptor = directory.resolve("endpoint.json")
        Files.writeString(
            descriptor,
            managementJson.encodeToString(
                Advertisement(
                    "KAST_IDE_ENDPOINT",
                    3,
                    idea.toString(),
                    directory.resolve("host.sock").toString(),
                    42,
                    host,
                    "kast.workspace.lifecycle.v2",
                    listOf("WORKSPACE_LIFECYCLE"),
                    loaded,
                )
            ),
        )
        val process = ApplicationProcessObservation.Present(42, 100, idea.resolve("MacOS/idea").toString())
        return Fixture(fixture.root, fixture.home, descriptor, loaded, process)
    }

    private fun loadedHost(idea: Path, profile: Path, host: String): LoadedApplicationHost =
        LoadedApplicationHost(
            ApplicationRuntimeIdentity(
                idea.toString(),
                profile.toString(),
                42,
                100,
                host,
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
        )

    private data class Fixture(
        val root: Path,
        val home: Path,
        val descriptor: Path,
        val loaded: LoadedApplicationHost,
        val process: ApplicationProcessObservation.Present,
    ) {
        fun loadedWith(capabilities: List<String>): LoadedApplicationHost {
            val compatibility = loaded.compatibility
            val contract = compatibility.hostedContract.copy(capabilities = capabilities)
            return loaded.copy(compatibility = compatibility.copy(hostedContract = contract))
        }

        fun advertise(application: LoadedApplicationHost) {
            val original =
                managementJson.decodeFromString<Advertisement<LoadedApplicationHost>>(Files.readString(descriptor))
            Files.writeString(descriptor, managementJson.encodeToString(original.copy(application = application)))
        }
    }

    @Serializable
    private data class Product(val buildNumber: String, val launch: List<Launch>, val dataDirectoryName: String)

    @Serializable private data class Launch(val os: String, val arch: String, val launcherPath: String)

    @Serializable
    private data class Advertisement<T>(
        val type: String,
        val protocol: Int,
        val root: String,
        val socket: String,
        val hostPid: Long,
        val host: String,
        val querySchema: String,
        val operations: List<String>,
        val application: T,
    )
}
