package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.managed.ManagedHeadlessAssemblyRecord
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.HexFormat
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/** A published runtime generation in the layout that the installer writes. It holds no executable Host. */
internal fun containerRuntimeFixture(
    store: ContainerStore,
    hostPayload: String = "fixture-not-a-plugin",
    version: String = "1.2.3",
    distribution: String = "a".repeat(64),
    jbr: Map<String, String> = emptyMap(),
    launcher: ByteArray = "fixture-not-a-host".toByteArray(),
): AdmittedContainerRuntime {
    Files.createDirectories(
        store.root,
        PosixFilePermissions.asFileAttribute(containerDirectoryMode),
    )
    val platform = store.platform
    val cpu = if (platform.publicName.endsWith("aarch64")) "aarch64" else "amd64"
    val mac = platform.publicName.startsWith("macos")
    val home = platform.host
    val product =
        containerJson.encodeToString(
            Product(
                "263.8311.190",
                "KastTest2026.2",
                listOf(Launch(if (mac) "macOS" else "Linux", cpu, if (mac) "../MacOS/idea" else "bin/idea")),
            )
        )
    val payload =
        linkedMapOf(
            "$home/${if (mac) "Resources/" else ""}product-info.json" to product.toByteArray(),
            "$home/${if (mac) "MacOS/idea" else "bin/idea"}" to launcher,
            "$home/third-party-plugins/kast-managed-headless/lib/kast-managed-headless.jar" to
                "bootstrap".toByteArray(),
            "components/plugins/kast-ide-hosted/lib/kast-ide-hosted.jar" to hostPayload.toByteArray(),
        )
    payload.putAll(jbr.entries.associate { (path, content) -> "$home/jbr/$path" to content.toByteArray() })
    val records = payload.map { (path, bytes) ->
        RuntimeArchiveEntry.File(path, bytes.size.toLong(), digest(bytes), path.endsWith("/idea"))
    }
    val manifest =
        containerRuntimeManifestFixture(platform, records).copy(version = version, distributionSha256 = distribution)
    val root = store.publishedRuntime(manifest, payload)
    return when (val read = AdmittedContainerRuntime.read(root, platform)) {
        is Refinement.Refined -> read.value
        is Refinement.Rejected -> error("Runtime fixture rejected: ${read.failure}")
    }
}

/** The generation that holds exactly [manifest]. The same manifest always names the same generation. */
private fun ContainerStore.publishedRuntime(manifest: RuntimeArchiveManifest, payload: Map<String, ByteArray>): Path {
    val encoded = containerJson.encodeToString(manifest).toByteArray()
    val key = digest(encoded)
    val root = runtimes.resolve(key)
    if (Files.exists(root)) return root
    Files.createDirectories(runtimes, PosixFilePermissions.asFileAttribute(containerDirectoryMode))
    Files.createDirectory(root, PosixFilePermissions.asFileAttribute(containerDirectoryMode))
    for ((path, bytes) in payload) root.resolve(path).publish(bytes, executable = path.endsWith("/idea"))
    root.resolve("manifest.json").publish(encoded)
    val home = root.resolve(manifest.platform.host)
    val assembly =
        ManagedHeadlessAssemblyRecord(
            schemaVersion = 1,
            installation = home.toString(),
            distributionSha256 = manifest.distributionSha256,
            bootstrapSha256 = manifest.bootstrapSha256,
            platformBuild = manifest.platformBuild,
            kotlinPluginBuild = manifest.platformBuild + "-IJ",
        )
    home.resolve("kast-headless.json").publish(containerJson.encodeToString(assembly).toByteArray())
    val receipt = ContainerRuntimeReceipt(key, digest(encoded))
    root.resolve("runtime.json").publish(containerJson.encodeToString(receipt).toByteArray())
    val directories = Files.walk(root).use { paths -> paths.filter { it != root && Files.isDirectory(it) }.toList() }
    for (directory in directories) Files.setPosixFilePermissions(
        directory,
        PosixFilePermissions.fromString("r-x------"),
    )
    return root
}

private fun Path.publish(bytes: ByteArray, executable: Boolean = false) {
    Files.createDirectories(parent)
    Files.write(this, bytes)
    Files.setPosixFilePermissions(
        this,
        PosixFilePermissions.fromString(if (executable) "r-x------" else "r--------"),
    )
}

internal fun containerRuntimeManifestFixture(
    platform: ContainerPlatform,
    files: List<RuntimeArchiveEntry>,
): RuntimeArchiveManifest =
    RuntimeArchiveManifest(
        "1.2.3",
        platform,
        "263.8311.190",
        "a".repeat(64),
        digest("bootstrap".toByteArray()),
        files,
    )

private fun digest(bytes: ByteArray): String =
    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

@Serializable
private data class Product(val buildNumber: String, val dataDirectoryName: String, val launch: List<Launch>)

@Serializable private data class Launch(val os: String, val arch: String, val launcherPath: String)

/** The workspace at [root] with its runtime generation. */
internal fun ContainerStore.admitted(root: Path): Refinement<AdmittedContainer, ContainerFailure> =
    when (val owned = workspace(root)) {
        is Refinement.Rejected -> owned
        is Refinement.Refined -> admitGeneration(owned.value)
    }
