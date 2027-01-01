package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.RuntimeTarget
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal enum class ContainerPlatform(val publicName: String, val host: String) {
    @SerialName("macos-aarch64") MACOS_ARM64("macos-aarch64", "host/Kast.app/Contents"),
    @SerialName("macos-x86_64") MACOS_X64("macos-x86_64", "host/Kast.app/Contents"),
    @SerialName("linux-aarch64") LINUX_ARM64("linux-aarch64", "host"),
    @SerialName("linux-x86_64") LINUX_X64("linux-x86_64", "host");

    /** The Host's bundled Java home, relative to the runtime root. Every Control process runs on this runtime. */
    val javaHome: String
        get() = if (publicName.startsWith("macos")) "$host/jbr/Contents/Home" else "$host/jbr"

    companion object {
        fun current(
            system: String = System.getProperty("os.name"),
            arch: String = System.getProperty("os.arch"),
        ): Refinement<ContainerPlatform, ContainerFailure> =
            when (val target = RuntimeTarget.select(system, arch)) {
                is Refinement.Rejected -> Refinement.Rejected(ContainerFailure.UNSUPPORTED_PLATFORM)
                is Refinement.Refined ->
                    Refinement.Refined(
                        when (target.value) {
                            RuntimeTarget.MACOS_ARM64 -> MACOS_ARM64
                            RuntimeTarget.MACOS_X64 -> MACOS_X64
                            RuntimeTarget.LINUX_ARM64 -> LINUX_ARM64
                            RuntimeTarget.LINUX_X64 -> LINUX_X64
                        }
                    )
            }
    }
}

@Serializable
internal sealed interface RuntimeArchiveEntry {
    val path: String

    @Serializable
    @SerialName("FILE")
    data class File(override val path: String, val bytes: Long, val sha256: String, val executable: Boolean) :
        RuntimeArchiveEntry

    @Serializable
    @SerialName("SYMLINK")
    data class Link(override val path: String, val target: String) : RuntimeArchiveEntry
}

@Serializable
internal data class RuntimeArchiveManifest(
    val version: String,
    val platform: ContainerPlatform,
    val platformBuild: String,
    val distributionSha256: String,
    val bootstrapSha256: String,
    val files: List<RuntimeArchiveEntry>,
    @Required val schemaVersion: Int = 1,
    @Required val kind: String = "KAST_RUNTIME_V1",
)

@Serializable
internal data class ContainerRuntimeReceipt(
    val archiveSha256: String,
    val manifestSha256: String,
    @Required val schemaVersion: Int = 1,
)

internal class AdmittedContainerRuntime
private constructor(val root: Path, val manifest: RuntimeArchiveManifest, val archiveSha256: String) {
    val key: String
        get() = root.fileName.toString()

    val home: Path
        get() = root.resolve(manifest.platform.host)

    val plugins: Path
        get() = root.resolve("components/plugins")

    companion object {
        fun read(root: Path, platform: ContainerPlatform): Refinement<AdmittedContainerRuntime, ContainerFailure> =
            containerFiles {
                readSelected(root, platform)
            }

        private fun readSelected(
            root: Path,
            platform: ContainerPlatform,
        ): Refinement<AdmittedContainerRuntime, ContainerFailure> {
            if (!Files.isDirectory(root, NOFOLLOW_LINKS) || root.toRealPath() != root)
                return Refinement.Rejected(ContainerFailure.RUNTIME_UNAVAILABLE)
            val manifest =
                when (
                    val parsed =
                        readContainerRecord<RuntimeArchiveManifest>(
                            root.resolve("manifest.json"),
                            MAXIMUM_RUNTIME_MANIFEST_BYTES,
                        )
                ) {
                    is Refinement.Rejected -> return parsed
                    is Refinement.Refined -> parsed.value
                }
            when (val valid = admitRuntimeManifest(manifest, manifest.version, platform)) {
                is Refinement.Rejected -> return valid
                is Refinement.Refined -> Unit
            }
            val receipt =
                when (val parsed = readContainerRecord<ContainerRuntimeReceipt>(root.resolve("runtime.json"))) {
                    is Refinement.Rejected -> return parsed
                    is Refinement.Refined -> parsed.value
                }
            val key = root.fileName.toString()
            val identityMatches = key == receipt.archiveSha256 && receipt.schemaVersion == 1
            val digestsMatch =
                runtimeDigest.matches(receipt.archiveSha256) &&
                    receipt.manifestSha256 == sha256(root.resolve("manifest.json"))
            return if (identityMatches && digestsMatch)
                Refinement.Refined(AdmittedContainerRuntime(root, manifest, receipt.archiveSha256))
            else Refinement.Rejected(ContainerFailure.RUNTIME_MISMATCH)
        }
    }
}

internal const val MAXIMUM_RUNTIME_MANIFEST_BYTES = 16_777_216
internal val runtimeDigest = Regex("[a-f0-9]{64}")
internal const val MAXIMUM_RUNTIME_ENTRIES = 100_000

/** A workspace profile holds its own copy of the runtime's plugins. */
internal fun AdmittedContainerRuntime.copyPlugins(destination: Path): Refinement<Unit, ContainerFailure> {
    val sources = Files.walk(plugins).use { it.toList() }
    for (source in sources) {
        val target = destination.resolve(plugins.relativize(source))
        when {
            Files.isDirectory(source, NOFOLLOW_LINKS) -> Files.createDirectories(target)
            Files.isRegularFile(source, NOFOLLOW_LINKS) -> Files.copy(source, target)
            else -> return Refinement.Rejected(ContainerFailure.INVALID_ARCHIVE)
        }
    }
    return Refinement.Refined(Unit)
}

/** Each platform's Host Java home relative to the runtime root, for the Control executable's JVM entry. */
fun controlJavaHomes(): Map<String, String> = ContainerPlatform.entries.associate { it.publicName to it.javaHome }
