package io.github.amichne.kast.distribution.managed

import io.github.amichne.kast.distribution.contract.HostExitRecord
import io.github.amichne.kast.distribution.contract.configuration.HostHeapPolicy
import io.github.amichne.kast.distribution.contract.configuration.HostIdleShutdown
import io.github.amichne.kast.distribution.contract.configuration.HostMaxHeap
import io.github.amichne.kast.distribution.contract.gradle.GradleImportEnvironment
import io.github.amichne.kast.distribution.contract.gradle.SharedGradleJdk
import io.github.amichne.kast.kernel.Refinement
import java.io.StringReader
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Process input carries an admitted installation; it grants no workspace readiness. */
class ManagedHeadlessLaunch
private constructor(
    val installation: ManagedHeadlessInstallation,
    val options: String,
    internal val heap: ManagedHeadlessHeap,
    private val executablePath: ManagedHeadlessExecutablePath,
    private val gradleEnvironment: GradleImportEnvironment,
) {
    internal val linuxSupport: ManagedLinuxSupport = ManagedLinuxSupport.select(installation)

    val arguments: List<String>
        get() = listOf(installation.launch.executable, "kast-headless")

    val launcherLog: Path
        get() = installation.state.resolve("launcher.log")

    val environment: Map<String, String>
        get() {
            val runtime = installation
            val state = runtime.state
            val java = runtime.launch.bundledJavaHome
            val dependencies = when (val cache = runtime.dependencyCache) {
                ManagedDependencyCache.Absent -> emptyMap()
                is ManagedDependencyCache.Shared -> mapOf("GRADLE_RO_DEP_CACHE" to cache.directory.toString())
            }
            return dependencies +
                gradleEnvironment.processVariables() +
                mapOf(
                    "PATH" to executablePath.value,
                    "HOME" to runtime.userHome.toString(),
                    "JAVA_HOME" to java.toString(),
                    "IDEA_JDK" to java.toString(),
                    "IDEA_VM_OPTIONS" to runtime.options.toString(),
                    "GRADLE_USER_HOME" to runtime.gradleHome.toString(),
                    "XDG_RUNTIME_DIR" to state.resolve("tmp").toString(),
                    "TMPDIR" to state.resolve("tmp").toString(),
                ) +
                when (val support = linuxSupport) {
                    ManagedLinuxSupport.Absent -> emptyMap()
                    is ManagedLinuxSupport.Bundled ->
                        mapOf(
                            "LD_LIBRARY_PATH" to support.libraries.toString(),
                            "FONTCONFIG_FILE" to support.fontConfiguration.toString(),
                            "XDG_CACHE_HOME" to runtime.userHome.resolve(".cache").toString(),
                        )
                }
        }

    companion object {
        private const val MAXIMUM_OPTIONS_BYTES = 65_536
        private const val MAXIMUM_PRODUCT_BYTES = 1_048_576

        fun prepare(
            runtime: ManagedHeadlessInstallation,
            executablePath: String?,
            idleShutdown: HostIdleShutdown,
            maxHeap: HostHeapPolicy,
            gradleEnvironment: GradleImportEnvironment = GradleImportEnvironment.Empty,
        ): Refinement<ManagedHeadlessLaunch, ManagedHeadlessLaunchFailure> {
            val search =
                when (
                    val admitted =
                        ManagedHeadlessExecutablePath.parse(
                            runtime.launch.bundledJavaHome,
                            (gradleEnvironment.executableDirectories.map { it.path.toString() } +
                                    (executablePath ?: "/usr/bin:/bin"))
                                .joinToString(":"),
                        )
                ) {
                    is Refinement.Rejected -> return admitted
                    is Refinement.Refined -> admitted.value
                }
            return try {
                val path =
                    vendorOptions(runtime) ?: return Refinement.Rejected(ManagedHeadlessLaunchFailure.INVALID_METADATA)
                val vendor =
                    when (val read = readOptions(path)) {
                        is Refinement.Rejected -> return read
                        is Refinement.Refined -> read.value
                    }
                val custom =
                    when (val read = readPrivateOptions(runtime, path, maxHeap)) {
                        is Refinement.Rejected -> return read
                        is Refinement.Refined -> read.value
                    }
                val heap =
                    when (val selected = ManagedHeadlessHeap.select(maxHeap, custom, vendor)) {
                        is Refinement.Rejected -> return selected
                        is Refinement.Refined -> selected.value
                    }
                when (val options = renderOptions(runtime, vendor, heap, idleShutdown, gradleEnvironment)) {
                    is Refinement.Rejected -> options
                    is Refinement.Refined ->
                        Refinement.Refined(
                            ManagedHeadlessLaunch(runtime, options.value, heap, search, gradleEnvironment)
                        )
                }
            } catch (_: java.io.IOException) {
                Refinement.Rejected(ManagedHeadlessLaunchFailure.METADATA_UNAVAILABLE)
            } catch (_: kotlinx.serialization.SerializationException) {
                Refinement.Rejected(ManagedHeadlessLaunchFailure.INVALID_METADATA)
            } catch (_: IllegalArgumentException) {
                Refinement.Rejected(ManagedHeadlessLaunchFailure.INVALID_METADATA)
            }
        }

        private fun renderOptions(
            runtime: ManagedHeadlessInstallation,
            vendor: List<String>,
            heap: ManagedHeadlessHeap,
            idleShutdown: HostIdleShutdown,
            gradleEnvironment: GradleImportEnvironment,
        ): Refinement<String, ManagedHeadlessLaunchFailure> {
            val flags = vendor.filterNot { it.trimStart().startsWith("-Xmx") || it.trimStart().startsWith("-Xms") }
            val environmentOptions =
                if (gradleEnvironment.identity == GradleImportEnvironment.Empty.identity) emptyList()
                else listOf("-D${GradleImportEnvironment.HOST_IDENTITY_PROPERTY}=${gradleEnvironment.identity.value}")
            val jdkOptions = listOfNotNull(runtime.gradleJavaHome?.let { "-D${SharedGradleJdk.HOST_PROPERTY}=$it" })
            val lines =
                flags +
                    overrides(runtime, heap.value) +
                    HostIdleShutdown.jvmOptions(idleShutdown) +
                    environmentOptions +
                    jdkOptions
            return if (lines.any { it.contains('\n') || it.contains('\r') })
                Refinement.Rejected(ManagedHeadlessLaunchFailure.INVALID_METADATA)
            else Refinement.Refined(lines.joinToString("\n", postfix = "\n"))
        }

        private fun vendorOptions(runtime: ManagedHeadlessInstallation): Path? {
            val target = runtime.launch
            val home = Path.of(target.home)
            val bytes =
                Files.newInputStream(home.resolve(target.layout.metadata)).use {
                    it.readNBytes(MAXIMUM_PRODUCT_BYTES + 1)
                }
            if (bytes.size > MAXIMUM_PRODUCT_BYTES) return null
            val product = Json { ignoreUnknownKeys = true }.decodeFromString<Product>(bytes.decodeToString())
            val root = if (target.layout == SelectedIdeLayout.MACOS_BUNDLE) home.resolve("Resources") else home
            val specs =
                product.launch.filter { root.resolve(it.launcherPath).normalize().toString() == target.executable }
            if (specs.size != 1) return null
            val path = root.resolve(specs.single().vmOptionsFilePath).normalize()
            return path.takeIf { it.startsWith(home) }
        }

        private fun readOptions(path: Path): Refinement<List<String>, ManagedHeadlessLaunchFailure> {
            if (path.toRealPath() != path || !Files.isRegularFile(path, NOFOLLOW_LINKS))
                return Refinement.Rejected(ManagedHeadlessLaunchFailure.INVALID_METADATA)
            val bytes = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readNBytes(MAXIMUM_OPTIONS_BYTES + 1) }
            if (bytes.size > MAXIMUM_OPTIONS_BYTES)
                return Refinement.Rejected(ManagedHeadlessLaunchFailure.INVALID_METADATA)
            val lines = StringReader(bytes.decodeToString(throwOnInvalidSequence = true)).buffered().readLines()
            return Refinement.Refined(lines)
        }

        private fun readPrivateOptions(
            runtime: ManagedHeadlessInstallation,
            vendorOptions: Path,
            policy: HostHeapPolicy,
        ): Refinement<List<String>, ManagedHeadlessLaunchFailure> {
            val path = runtime.config.resolve(vendorOptions.fileName)
            return when (policy) {
                is HostHeapPolicy.Explicit -> Refinement.Refined(emptyList())
                HostHeapPolicy.Inherit ->
                    if (Files.notExists(path, NOFOLLOW_LINKS)) Refinement.Refined(emptyList()) else readOptions(path)
            }
        }

        private fun overrides(runtime: ManagedHeadlessInstallation, maxHeap: HostMaxHeap): List<String> =
            listOf(
                maxHeap.jvmOption,
                "-Djava.awt.headless=true",
                "-Didea.trust.headless.disabled=false",
                "-Didea.trust.disabled=false",
                "-Didea.trust.all.projects=false",
                "-Didea.auto.reload.plugins=false",
                "-Duser.home=${runtime.userHome}",
                "-Djava.io.tmpdir=${runtime.state}/tmp",
                "-Didea.config.path=${runtime.config}",
                "-Didea.system.path=${runtime.state}/system",
                "-Didea.log.path=${runtime.state}/log",
                "-Didea.plugins.path=${runtime.plugins}",
            ) + GRADLE_IMPORT_OPTIONS + SDK_OPTIONS + linuxHeadlessOptions(runtime.launch.layout)

        /**
         * The Host serves no read before the complete model settles. Publish that model once, without the partial phase
         * models that restart scans during Gradle resolution, and without one event per download chunk.
         */
        private val GRADLE_IMPORT_OPTIONS =
            listOf("-Dgradle.phased.sync.enabled=false", "-Dgradle.output.sync.progress.events=false")

        /**
         * A project SDK name that no longer resolves stays unresolved until the Host assigns the managed JBR. The IDE
         * would otherwise bind that name to whichever JDK on this machine matches first, and index it.
         */
        private val SDK_OPTIONS = listOf("-Dunknown.sdk.auto=false")

        private fun linuxHeadlessOptions(layout: SelectedIdeLayout): List<String> =
            if (layout == SelectedIdeLayout.LINUX_DIRECTORY) {
                // The private headless Host does not observe the desktop theme or use its D-Bus session.
                listOf("-Djbr.dbus.enabled=false")
            } else {
                emptyList()
            }
    }

    @Serializable private data class Product(val launch: List<Launch>)

    @Serializable private data class Launch(val launcherPath: String, val vmOptionsFilePath: String)
}

enum class ManagedHeadlessLaunchFailure {
    METADATA_UNAVAILABLE,
    INVALID_METADATA,
    INVALID_EXECUTABLE_PATH,
    WRITE_FAILED,
}

/**
 * The filesystem owner writes the private launch input and diagnostic. It also deletes the previous Host's exit record,
 * so a record that survives belongs to the launch it follows; a record that cannot be deleted blocks the launch.
 */
object ManagedHeadlessLaunchFiles {
    fun write(specification: ManagedHeadlessLaunch): Refinement<Unit, ManagedHeadlessLaunchFailure> =
        try {
            Files.writeString(
                specification.installation.options,
                specification.options,
                java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.WRITE,
                java.nio.file.StandardOpenOption.TRUNCATE_EXISTING,
                java.nio.file.LinkOption.NOFOLLOW_LINKS,
            )
            when (val support = specification.linuxSupport) {
                ManagedLinuxSupport.Absent -> Unit
                is ManagedLinuxSupport.Bundled ->
                    Files.writeString(
                        support.fontConfiguration,
                        support.fontConfigurationContent,
                        java.nio.file.StandardOpenOption.CREATE,
                        java.nio.file.StandardOpenOption.WRITE,
                        java.nio.file.StandardOpenOption.TRUNCATE_EXISTING,
                        NOFOLLOW_LINKS,
                    )
            }
            Files.deleteIfExists(HostExitRecord.path(specification.installation.state))
            Files.writeString(
                specification.launcherLog,
                "heap_source=${specification.heap.source.name} heap_mib=${specification.heap.value.mebibytes}\n",
                java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.APPEND,
                NOFOLLOW_LINKS,
            )
            Refinement.Refined(Unit)
        } catch (_: java.io.IOException) {
            Refinement.Rejected(ManagedHeadlessLaunchFailure.WRITE_FAILED)
        }
}
