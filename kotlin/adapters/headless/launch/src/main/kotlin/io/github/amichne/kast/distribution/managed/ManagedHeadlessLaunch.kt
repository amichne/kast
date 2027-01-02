package io.github.amichne.kast.distribution.managed

import io.github.amichne.kast.distribution.contract.NativePathLocale
import io.github.amichne.kast.distribution.contract.configuration.HostHeapPolicy
import io.github.amichne.kast.distribution.contract.configuration.HostIdleShutdown
import io.github.amichne.kast.distribution.contract.configuration.HostMaxHeap
import io.github.amichne.kast.distribution.contract.gradle.GradleImportEnvironment
import io.github.amichne.kast.distribution.contract.gradle.SharedGradleJdk
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.platform.filesystem.FontConfiguration
import io.github.amichne.kast.platform.filesystem.HostLaunchFiles
import io.github.amichne.kast.platform.filesystem.HostProcessMarker
import io.github.amichne.kast.platform.filesystem.LaunchReadFailure
import io.github.amichne.kast.platform.filesystem.LaunchWrite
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
    internal val files = HostLaunchFiles(installation.state)

    val arguments: List<String>
        get() = listOf(installation.launch.executable, "kast-headless")

    val launcherLog: Path
        get() = files.launcherLog

    val environment: Map<String, String>
        get() {
            val runtime = installation
            val state = runtime.state
            val java = runtime.launch.bundledJavaHome
            val dependencies =
                when (val cache = runtime.dependencyCache) {
                    ManagedDependencyCache.Absent -> emptyMap()
                    is ManagedDependencyCache.Shared -> mapOf("GRADLE_RO_DEP_CACHE" to cache.directory.toString())
                }
            return dependencies +
                gradleEnvironment.processVariables() +
                NativePathLocale.environment +
                mapOf(
                    "PATH" to executablePath.value,
                    "HOME" to runtime.userHome.toString(),
                    "JAVA_HOME" to java.toString(),
                    "IDEA_JDK" to java.toString(),
                    "IDEA_VM_OPTIONS" to files.options.toString(),
                    "GRADLE_USER_HOME" to runtime.gradleHome.toString(),
                    "XDG_RUNTIME_DIR" to state.resolve("tmp").toString(),
                    "TMPDIR" to state.resolve("tmp").toString(),
                )
        }

    companion object {

        fun prepare(
            runtime: ManagedHeadlessInstallation,
            executablePath: String?,
            idleShutdown: HostIdleShutdown,
            maxHeap: HostHeapPolicy,
            readLimits: ReadLimits,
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
                    when (val selected = vendorOptions(runtime)) {
                        is Refinement.Rejected -> return selected
                        is Refinement.Refined -> selected.value
                    }
                val vendor =
                    when (val read = HostLaunchFiles.options(path).forLaunch()) {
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
                when (val options = renderOptions(runtime, vendor, heap, idleShutdown, readLimits, gradleEnvironment)) {
                    is Refinement.Rejected -> options
                    is Refinement.Refined ->
                        Refinement.Refined(
                            ManagedHeadlessLaunch(runtime, options.value, heap, search, gradleEnvironment)
                        )
                }
            } catch (_: SecurityException) {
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
            readLimits: ReadLimits,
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
                    readLimitOptions(readLimits) +
                    environmentOptions +
                    jdkOptions
            return if (lines.any { it.contains('\n') || it.contains('\r') })
                Refinement.Rejected(ManagedHeadlessLaunchFailure.INVALID_METADATA)
            else Refinement.Refined(lines.joinToString("\n", postfix = "\n"))
        }

        /**
         * The Host starts with a cleared environment, so these options are its only source of configured read limits.
         * An omitted limit has its default.
         */
        private fun readLimitOptions(limits: ReadLimits): List<String> =
            limits.values
                .filter { it.value != it.parameter.defaultValue }
                .map { "-D${it.parameter.propertyKey}=${it.value}" }

        private fun vendorOptions(
            runtime: ManagedHeadlessInstallation
        ): Refinement<Path, ManagedHeadlessLaunchFailure> {
            val target = runtime.launch
            val home = runtime.state.fileSystem.getPath(target.home)
            val metadata =
                when (val read = HostLaunchFiles.product(home.resolve(target.layout.metadata)).forLaunch()) {
                    is Refinement.Rejected -> return read
                    is Refinement.Refined -> read.value
                }
            val product = Json { ignoreUnknownKeys = true }.decodeFromString<Product>(metadata)
            val root = if (target.layout == SelectedIdeLayout.MACOS_BUNDLE) home.resolve("Resources") else home
            val selected =
                product.launch.singleOrNull {
                    root.resolve(it.launcherPath).normalize().toString() == target.executable
                } ?: return Refinement.Rejected(ManagedHeadlessLaunchFailure.INVALID_METADATA)
            val path = root.resolve(selected.vmOptionsFilePath).normalize()
            return if (path.startsWith(home)) Refinement.Refined(path)
            else Refinement.Rejected(ManagedHeadlessLaunchFailure.INVALID_METADATA)
        }

        private fun <T> Refinement<T, LaunchReadFailure>.forLaunch(): Refinement<T, ManagedHeadlessLaunchFailure> =
            when (this) {
                is Refinement.Refined -> this
                is Refinement.Rejected ->
                    Refinement.Rejected(
                        when (failure) {
                            LaunchReadFailure.INVALID -> ManagedHeadlessLaunchFailure.INVALID_METADATA
                            LaunchReadFailure.UNAVAILABLE -> ManagedHeadlessLaunchFailure.METADATA_UNAVAILABLE
                        }
                    )
            }

        private fun readPrivateOptions(
            runtime: ManagedHeadlessInstallation,
            vendorOptions: Path,
            policy: HostHeapPolicy,
        ): Refinement<List<String>, ManagedHeadlessLaunchFailure> {
            val path = runtime.config.resolve(vendorOptions.fileName)
            return when (policy) {
                is HostHeapPolicy.Explicit -> Refinement.Refined(emptyList())
                HostHeapPolicy.Inherit -> HostLaunchFiles.privateOptions(path).forLaunch()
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
            ) +
                gradleImportOptions(runtime.gradleHomeOwnership) +
                SDK_OPTIONS +
                VENDOR_DOWNLOAD_OPTIONS +
                INDEXING_RECORD_OPTIONS +
                linuxHeadlessOptions(runtime.launch.layout)

        /**
         * The Host serves no read before the complete model settles. Publish that model once, without the partial phase
         * models that restart scans during Gradle resolution, and without one event per download chunk.
         */
        private val GRADLE_IMPORT_OPTIONS =
            listOf("-Dgradle.phased.sync.enabled=false", "-Dgradle.output.sync.progress.events=false")

        /**
         * IDEA passes this lifetime to GradleConnector.daemonMaxIdleTime when starting a daemon. Gradle owns the idle
         * check. Three minutes keeps a daemon warm through a short build-script edit. We never send a stop command or
         * scan a registry here. Leave the connector default for a developer's Gradle home.
         */
        private fun gradleImportOptions(ownership: GradleHomeOwnership): List<String> =
            when (ownership) {
                GradleHomeOwnership.KAST ->
                    GRADLE_IMPORT_OPTIONS + "-Dexternal.system.remote.process.idle.ttl.ms=180000"
                GradleHomeOwnership.EXTERNAL -> GRADLE_IMPORT_OPTIONS
            }

        /**
         * A project SDK name that no longer resolves stays unresolved until the Host assigns the managed JBR. The IDE
         * would otherwise bind that name to whichever JDK on this machine matches first, and index it.
         */
        private val SDK_OPTIONS = listOf("-Dunknown.sdk.auto=false")

        /**
         * The IDE has two reasons to contact JetBrains while the Host works, and Kast needs neither.
         *
         * Once a day, at a project start, it refreshes the list of compatible Gradle and Java versions. Zero turns that
         * refresh off, so the Host uses the list in its runtime.
         *
         * When the IDE logs an error in a plugin that JetBrains did not make, which the Kast Host plugin is, it asks
         * Marketplace whether it lists that plugin. It asks only while Marketplace is the plugin repository, so a
         * different repository stops the question. `.invalid` never resolves (RFC 6761).
         */
        private val VENDOR_DOWNLOAD_OPTIONS =
            listOf(
                "-Dgradle.compatibility.update.interval=0",
                "-Didea.plugins.host=https://plugins.invalid",
            )

        /**
         * The IDE's own record of a scan then names the roots of each library. `kast baseline verify` needs them to
         * tell a library that the import wrote into the checkout from one that a baseline should have supplied.
         */
        private val INDEXING_RECORD_OPTIONS =
            listOf("-Dintellij.indexes.diagnostics.should.dump.provider.root.paths=true")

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
    fun write(
        specification: ManagedHeadlessLaunch,
        fonts: FontConfiguration = FontConfiguration.Absent,
    ): Refinement<Unit, ManagedHeadlessLaunchFailure> {
        val heap = specification.heap
        val line = "heap_source=${heap.source.name} heap_mib=${heap.value.mebibytes}\n"
        return specification.files.write(specification.options, fonts, line).admitted()
    }

    /** The caller observed [marker] in the profile of this launch, and no Host of this launch runs yet. */
    fun settle(
        specification: ManagedHeadlessLaunch,
        marker: HostProcessMarker,
    ): Refinement<Unit, ManagedHeadlessLaunchFailure> =
        specification.files.settle(marker, specification.installation.config).admitted()

    private fun LaunchWrite.admitted(): Refinement<Unit, ManagedHeadlessLaunchFailure> =
        when (this) {
            LaunchWrite.READY -> Refinement.Refined(Unit)
            LaunchWrite.FAILED -> Refinement.Rejected(ManagedHeadlessLaunchFailure.WRITE_FAILED)
        }
}
