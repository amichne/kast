package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.util.SystemInfoRt
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

/**
 * The trust store that a managed Gradle import gives Gradle. The Gradle daemon runs on Kast's runtime, whose own trust
 * store lacks the CAs that the OS adds (for example a network gateway's), and Kast does not pass the user's JVM options
 * to it. Gradle reads `javax.net.ssl.trustStore` from the build's system properties for each build, so a `-D` argument
 * reaches the daemon without a daemon JVM argument, and does not change the imported model.
 */
internal sealed interface ManagedGradleTrustStore {
    /** The OS Java trust store at [path]; the import passes it to Gradle. */
    data class System(val path: Path) : ManagedGradleTrustStore

    /** A gradle.properties file of the build or of the Gradle home already names a trust store; it stays in charge. */
    data object Declared : ManagedGradleTrustStore

    /**
     * A gradle.properties file exists but cannot be read; Kast cannot prove it names no trust store, so passes none.
     */
    data object Undetermined : ManagedGradleTrustStore

    /** No OS Java trust store; Gradle keeps the runtime's own. */
    data object Absent : ManagedGradleTrustStore
}

/** OS-maintained Java trust stores: Debian and Ubuntu, then Fedora and RHEL. */
internal val LINUX_SYSTEM_TRUST_STORES: List<Path> =
    listOf(Path.of("/etc/ssl/certs/java/cacerts"), Path.of("/etc/pki/java/cacerts"))

private const val TRUST_STORE = "javax.net.ssl.trustStore"

internal fun managedGradleTrustStore(
    propertiesFiles: List<Path>,
    candidates: List<Path>,
    isFile: (Path) -> Boolean = Files::isRegularFile,
    read: (Path) -> Properties? = ::readProperties,
): ManagedGradleTrustStore {
    val read = propertiesFiles.filter(isFile).map(read)
    if (read.any { it == null }) return ManagedGradleTrustStore.Undetermined
    val declared =
        read.filterNotNull().any { properties ->
            properties.getProperty("systemProp.$TRUST_STORE") != null ||
                properties.getProperty("org.gradle.jvmargs")?.contains("-D$TRUST_STORE=") == true
        }
    if (declared) return ManagedGradleTrustStore.Declared
    // Gradle splits the argument string on whitespace, so a path that holds whitespace cannot pass.
    return candidates
        .firstOrNull { isFile(it) && it.toString().none(Char::isWhitespace) }
        ?.let(ManagedGradleTrustStore::System) ?: ManagedGradleTrustStore.Absent
}

/** The trust store for an import of [root] by this Host; only Linux has an OS Java trust store file. */
internal fun managedGradleTrustStore(root: Path): ManagedGradleTrustStore {
    if (!SystemInfoRt.isLinux) return ManagedGradleTrustStore.Absent
    return managedGradleTrustStore(
            listOf(root.resolve("gradle.properties"), gradleHomeProperties()),
            LINUX_SYSTEM_TRUST_STORES,
        )
        .also { selected ->
            Logger.getInstance(ManagedGradleTrustStore::class.java)
                .info(
                    "kast_gradle_trust_store " +
                        when (selected) {
                            is ManagedGradleTrustStore.System -> "source=SYSTEM path=${selected.path}"
                            ManagedGradleTrustStore.Declared -> "source=DECLARED"
                            ManagedGradleTrustStore.Undetermined -> "source=UNDETERMINED"
                            ManagedGradleTrustStore.Absent -> "source=ABSENT"
                        }
                )
        }
}

/** Gradle arguments of a managed import: the fixed arguments, then the trust store when the OS has one. */
internal fun managedGradleImportArguments(trustStore: ManagedGradleTrustStore): String =
    when (trustStore) {
        is ManagedGradleTrustStore.System -> "$MANAGED_GRADLE_IMPORT_ARGUMENTS -D$TRUST_STORE=${trustStore.path}"
        ManagedGradleTrustStore.Declared,
        ManagedGradleTrustStore.Undetermined,
        ManagedGradleTrustStore.Absent -> MANAGED_GRADLE_IMPORT_ARGUMENTS
    }

/** The properties file of the Gradle home that this process gives Gradle. */
internal fun gradleHomeProperties(): Path {
    val home =
        System.getenv("GRADLE_USER_HOME")?.takeIf(String::isNotBlank)?.let(Path::of)
            ?: Path.of(System.getProperty("user.home"), ".gradle")
    return home.resolve("gradle.properties")
}

internal fun readProperties(path: Path): Properties? =
    try {
        Files.newBufferedReader(path).use { reader -> Properties().apply { load(reader) } }
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
