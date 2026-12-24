package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.KastControlMain
import io.github.amichne.kast.coordinator.CoordinatorOperationalLimits
import io.github.amichne.kast.coordinator.PublicInvocationProtocol
import io.github.amichne.kast.distribution.cli.controlJavaHomes
import io.github.amichne.kast.distribution.cli.managementRootHelp
import io.github.amichne.kast.distribution.cli.publicQueryNamespaceNames
import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.distribution.contract.NativeControlEntry
import io.github.amichne.kast.distribution.managed.endpoint.InstalledEndpointAliases
import io.github.amichne.kast.distribution.managed.endpoint.MAXIMUM_UNIX_SOCKET_PATH_BYTES
import io.github.amichne.kast.kernel.Refinement
import java.io.InputStream
import java.nio.file.Path
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Build-time projection of the metadata a thin frontend reads locally, beside the installed coordinator.
 *
 * Help documents are produced by the public shell's own preparation and presentation, so the Control executable prints
 * the bytes the coordinator would print, without a running server. It forwards every other public query vector
 * unchanged, and runs the JVM entry for everything else.
 */
object PublicFrontendCatalog {
    /** [arguments] are the installation's JVM class path entries in load order, relative to the installation. */
    @JvmStatic
    fun main(arguments: Array<String>) {
        check(arguments.isNotEmpty())
        print(
            frontendCatalogJson.encodeToString(PublicFrontendCatalogDocument.serializer(), document(arguments.toList()))
        )
    }

    internal fun document(classPath: List<String>): PublicFrontendCatalogDocument =
        PublicFrontendCatalogDocument(
            schemaVersion = FRONTEND_CATALOG_SCHEMA_VERSION,
            invocationProtocol = PublicInvocationProtocol.version,
            socket = InstallationLayout.Owned.COORDINATOR_SOCKET.value,
            socketAlias =
                PublicFrontendSocketAlias(
                    MAXIMUM_UNIX_SOCKET_PATH_BYTES,
                    InstalledEndpointAliases.DIRECTORY,
                    InstalledEndpointAliases.PREFIX,
                    InstalledEndpointAliases.DIGEST_CHARACTERS,
                ),
            handshakeMilliseconds = Milliseconds(CoordinatorOperationalLimits.workerControlHandshake.value),
            publicNamespaces = publicQueryNamespaceNames(),
            control =
                PublicFrontendControl(
                    KastControlMain::class.java.name,
                    classPath.onEach { check(it.startsWith("lib/") && it.endsWith(".jar")) },
                    controlJavaHomes(),
                    CONTROL_SHARED_ARCHIVE,
                    CONTROL_ARCHIVE_TRAINING,
                    managementRootHelp(),
                ),
            exits = PublicShellExit.entries.associate { it.name to it.code },
            help = helpCandidates().mapNotNull(::helpEntry),
        )
}

/**
 * The metadata document, `share/kast/frontend.json`. `generateGoContracts` projects the Go types from this serializer,
 * so do not declare another shape for the same file.
 */
@Serializable
internal data class PublicFrontendCatalogDocument(
    val schemaVersion: Int,
    /** The [PublicInvocationProtocol.version] this coordinator serves. */
    val invocationProtocol: Int,
    /** The coordinator socket, relative to the coordinator root. */
    val socket: String,
    val socketAlias: PublicFrontendSocketAlias,
    /** Bounds the connection handshake. Expiry precedes the request, so the coordinator counts as unreachable. */
    val handshakeMilliseconds: Milliseconds,
    /** Namespaces the coordinator serves; every other invocation runs the JVM entry. */
    val publicNamespaces: List<String>,
    val control: PublicFrontendControl,
    /** The published shell statuses, including those the frontend emits before any coordinator reply. */
    val exits: Map<String, Int>,
    val help: List<PublicFrontendHelp>,
)

/** The unit is part of the type, so a Go reader cannot take the value for another unit. */
@JvmInline @Serializable internal value class Milliseconds(val value: Long)

/**
 * The single JVM entry behind the Control executable. [classPath] is relative to the installation and ordered;
 * [javaHomes] maps each platform to the Host Java home relative to the runtime root.
 *
 * The installer creates [sharedArchive] with the installed runtime by running the entry with [archiveTraining], so the
 * archive is digested with the rest of the installation. The Control executable uses it only when it exists; a runtime
 * that rejects it starts without it.
 */
@Serializable
internal data class PublicFrontendControl(
    val mainClass: String,
    val classPath: List<String>,
    val javaHomes: Map<String, String>,
    val sharedArchive: String,
    val archiveTraining: List<String>,
    /** Bare management flags, separate from the public query entry's help. */
    val rootHelp: Map<String, String>,
)

/** Installation-relative class-data archive for the JVM entry. */
internal const val CONTROL_SHARED_ARCHIVE = "lib/control.jsa"

/** The installer trains both management and query classes without a workspace or a running coordinator. */
internal val CONTROL_ARCHIVE_TRAINING = listOf("--internal-entrypoint=${NativeControlEntry.ARCHIVE_TRAINING.selector}")

/**
 * A socket path longer than [maximumPathBytes] is reached through the coordinator's alias: a link named [prefix] plus
 * the first [digestCharacters] hexadecimal SHA-256 characters of the socket directory, inside [directory].
 */
@Serializable
internal data class PublicFrontendSocketAlias(
    val maximumPathBytes: Int,
    val directory: String,
    val prefix: String,
    val digestCharacters: Int,
)

/** An exact argument vector and the document the public shell presents for it. */
@Serializable internal data class PublicFrontendHelp(val arguments: List<String>, val text: String)

private fun helpCandidates(): List<List<String>> =
    (PublicCliCommandId.entries.map { it.argv } + PublicCliNamespace.entries.map { listOf(it.word) })
        .distinct()
        .flatMap { path -> listOf(path + "--help", path + "-h") }

/** Only vectors the parser lowers to help qualify; the presented document is then taken verbatim. */
private fun helpEntry(arguments: List<String>): PublicFrontendHelp? {
    val parsed = parsePublicCliArguments(arguments)
    val command = (parsed as? Refinement.Refined)?.value ?: return null
    if (command !is PublicCliCommand.Help && command !is PublicCliCommand.NamespaceHelp) return null
    val prepared =
        preparePublicCli(
            arguments,
            InputStream.nullInputStream(),
            Path.of("/"),
            session = { _ -> error("help reached a session") },
        )
    check(prepared.content == PublicOutputContent.HELP && prepared.exit == PublicShellExit.COMPLETE)
    return PublicFrontendHelp(arguments, presentPublicOutput(prepared).text)
}

private val frontendCatalogJson = Json { encodeDefaults = true }

internal const val FRONTEND_CATALOG_SCHEMA_VERSION = 2
