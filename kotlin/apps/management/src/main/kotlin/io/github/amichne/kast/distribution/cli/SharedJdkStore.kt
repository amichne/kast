package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.HexFormat
import java.util.UUID
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/**
 * Each Kast build unpacks its runtime, JBR included, under a path named by its archive digest. Gradle starts a new
 * daemon for each new JBR path, and the IDE indexes each as a new JDK. One copy per JBR content, at a path that only
 * that content names, keeps both across Kast builds.
 */
internal class SharedJdkStore(store: ContainerStore) {
    private val root: Path = store.root.resolve("shared/jdks")

    /**
     * The shared Java home that this store already holds for this runtime's JBR, or null when it holds none. It
     * publishes nothing, so a command that only reads can ask.
     */
    fun published(runtime: AdmittedContainerRuntime): Path? {
        val platform = runtime.manifest.platform
        val prefix = "${platform.host}/jbr/"
        val entries = runtime.manifest.files.filter { it.path.startsWith(prefix) }.sortedBy { it.path }
        if (entries.isEmpty()) return null
        val key = contentKey(prefix, entries)
        if (!complete(root.resolve(key), key)) return null
        return root.resolve(key).resolve(platform.javaHome.removePrefix(prefix.dropLast(1)).removePrefix("/"))
    }

    /**
     * The Java home for a Gradle build that Kast starts. Gradle starts one daemon for each Java home, and the Host
     * gives its Gradle import the shared copy. Before the first Host, the store has only the runtime's own Java.
     */
    fun gradleJavaHome(runtime: AdmittedContainerRuntime): Path =
        published(runtime) ?: runtime.root.resolve(runtime.manifest.platform.javaHome)

    /** The shared Java home for this runtime's JBR, or null when it could not be published. */
    fun javaHome(runtime: AdmittedContainerRuntime): Path? {
        val platform = runtime.manifest.platform
        val prefix = "${platform.host}/jbr/"
        val entries = runtime.manifest.files.filter { it.path.startsWith(prefix) }.sortedBy { it.path }
        val outcome =
            if (entries.isEmpty()) SharedJdkOutcome.NO_JBR
            else
                when (val published = containerFiles { publish(runtime.root, prefix, entries) }) {
                    is Refinement.Rejected -> SharedJdkOutcome.PUBLICATION_FAILED
                    is Refinement.Refined -> published.value
                }
        System.err.println(containerJson.encodeToString(SharedJdkProgress(outcome)))
        return when (outcome) {
            SharedJdkOutcome.REUSED,
            // The copy holds the contents of `jbr/`; a macOS bundle keeps its Java home below that.
            SharedJdkOutcome.PUBLISHED ->
                root
                    .resolve(contentKey(prefix, entries))
                    .resolve(platform.javaHome.removePrefix(prefix.dropLast(1)).removePrefix("/"))
            SharedJdkOutcome.NO_JBR,
            SharedJdkOutcome.CONTENT_MISMATCH,
            SharedJdkOutcome.PUBLICATION_FAILED -> null
        }
    }

    private fun publish(
        runtime: Path,
        prefix: String,
        entries: List<RuntimeArchiveEntry>,
    ): Refinement<SharedJdkOutcome, ContainerFailure> {
        when (val owned = privateContainerDirectory(root)) {
            is Refinement.Rejected -> return owned
            is Refinement.Refined -> Unit
        }
        val key = contentKey(prefix, entries)
        val published = root.resolve(key)
        if (complete(published, key)) return Refinement.Refined(SharedJdkOutcome.REUSED)
        val staging = root.resolve(".staging-$key-${UUID.randomUUID()}")
        try {
            Files.createDirectory(staging, PosixFilePermissions.asFileAttribute(containerDirectoryMode))
            for (entry in entries) {
                if (!copyEntry(runtime, staging, prefix, entry))
                    return Refinement.Refined(SharedJdkOutcome.CONTENT_MISMATCH)
            }
            // The marker is written last, so a directory without it never held a complete copy.
            writeContainerRecord(staging.resolve(MARKER), SharedJdkRecord(key))
            try {
                Files.move(staging, published, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: FileSystemException) {
                // Another creation published the same content first.
                if (!complete(published, key)) throw java.io.IOException("shared JDK $key is incomplete")
                return Refinement.Refined(SharedJdkOutcome.REUSED)
            }
            return Refinement.Refined(SharedJdkOutcome.PUBLISHED)
        } finally {
            discard(staging)
        }
    }

    /** Copies one admitted runtime entry and checks it against the runtime manifest. */
    private fun copyEntry(runtime: Path, staging: Path, prefix: String, entry: RuntimeArchiveEntry): Boolean {
        val target = staging.resolve(entry.path.removePrefix(prefix))
        if (!target.normalize().startsWith(staging)) return false
        Files.createDirectories(target.parent, PosixFilePermissions.asFileAttribute(containerDirectoryMode))
        return when (entry) {
            is RuntimeArchiveEntry.Link -> {
                if (!target.parent.resolve(entry.target).normalize().startsWith(staging)) return false
                Files.createSymbolicLink(target, Path.of(entry.target))
                true
            }
            is RuntimeArchiveEntry.File -> {
                val source = runtime.resolve(entry.path)
                if (!Files.isRegularFile(source, NOFOLLOW_LINKS)) return false
                Files.copy(source, target, NOFOLLOW_LINKS)
                Files.setLastModifiedTime(target, CONTENT_TIME)
                Files.setPosixFilePermissions(
                    target,
                    PosixFilePermissions.fromString(if (entry.executable) "r-xr-xr-x" else "r--r--r--"),
                )
                Files.size(target) == entry.bytes && fileSha256(target) == entry.sha256
            }
        }
    }

    private fun complete(published: Path, key: String): Boolean =
        Files.isDirectory(published, NOFOLLOW_LINKS) &&
            admitPrivateContainerDirectory(published) is Refinement.Refined &&
            when (val record = readContainerRecord<SharedJdkRecord>(published.resolve(MARKER))) {
                is Refinement.Rejected -> false
                is Refinement.Refined -> record.value == SharedJdkRecord(key)
            }

    private fun discard(directory: Path) {
        if (Files.notExists(directory, NOFOLLOW_LINKS)) return
        Files.walk(directory).use { paths ->
            for (path in paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path)
        }
    }

    private companion object {
        const val MARKER = "kast-jdk.json"

        /** The manifest already binds every JBR byte; its entries name the content without reading it. */
        fun contentKey(prefix: String, entries: List<RuntimeArchiveEntry>): String =
            sha256Text(
                (listOf("kast-shared-jdk-v1") +
                        entries.map { entry ->
                            val path = entry.path.removePrefix(prefix)
                            when (entry) {
                                is RuntimeArchiveEntry.File -> "FILE\t$path\t${entry.sha256}\t${entry.executable}"
                                is RuntimeArchiveEntry.Link -> "SYMLINK\t$path\t${entry.target}"
                            }
                        })
                    .joinToString("\n")
            )

        fun fileSha256(path: Path): String {
            val digest = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(path, NOFOLLOW_LINKS).use { input ->
                val buffer = ByteArray(65_536)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            return HexFormat.of().formatHex(digest.digest())
        }
    }
}

@Serializable
internal enum class SharedJdkOutcome {
    REUSED,
    PUBLISHED,
    NO_JBR,
    CONTENT_MISMATCH,
    PUBLICATION_FAILED,
}

@Serializable private data class SharedJdkRecord(val key: String, @Required val schemaVersion: Int = 1)

@Serializable
private data class SharedJdkProgress(val result: SharedJdkOutcome, @Required val event: String = "kast_shared_jdk")
