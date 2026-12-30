package io.github.amichne.kast.cli.wire

import io.github.amichne.kast.cli.publicshell.FRONTEND_CATALOG_SCHEMA_VERSION
import io.github.amichne.kast.cli.publicshell.PublicFrontendCatalogDocument
import io.github.amichne.kast.coordinator.PublicInvocationProtocol
import io.github.amichne.kast.distribution.contract.INSTALLATION_MANIFEST_SCHEMA_VERSION
import io.github.amichne.kast.distribution.contract.InstallationManifest

/**
 * Writes the Go types of each JSON file that Go and the JVM share. A changed Kotlin declaration then changes a Go type,
 * and the Go build rejects each consumer that does not agree.
 */
object GoContracts {
    internal fun render(): String =
        emitGo(
            versions =
                listOf(
                    GoVersion("PublicFrontendCatalogSchemaVersion", FRONTEND_CATALOG_SCHEMA_VERSION),
                    GoVersion("PublicInvocationProtocolVersion", PublicInvocationProtocol.version),
                    GoVersion("InstallationManifestSchemaVersion", INSTALLATION_MANIFEST_SCHEMA_VERSION),
                ),
            contracts =
                listOf(
                    GoContract.JvmWrites(
                        PublicFrontendCatalogDocument.serializer().descriptor,
                        views =
                            listOf(
                                // Go admits both versions before it trusts any other field.
                                GoView(
                                    "Versions",
                                    setOf(
                                        PublicFrontendCatalogDocument::schemaVersion.name,
                                        PublicFrontendCatalogDocument::invocationProtocol.name,
                                    ),
                                ),
                                // An upgrade creates the class-data archive of a later build.
                                GoView("Entry", setOf(PublicFrontendCatalogDocument::control.name)),
                            ),
                    ),
                    GoContract.GoWrites(
                        InstallationManifest.serializer().descriptor,
                        views =
                            listOf(
                                // An upgrade verifies the files of an earlier build.
                                GoView(
                                    "Payload",
                                    setOf(
                                        InstallationManifest::schemaVersion.name,
                                        InstallationManifest::installationRoot.name,
                                        InstallationManifest::payloadFiles.name,
                                    ),
                                )
                            ),
                    ),
                    GoContract.GoWrites(CommandRecord.serializer().descriptor, views = emptyList()),
                ),
        )

    @JvmStatic
    fun main(arguments: Array<String>) {
        check(arguments.isEmpty())
        print(render())
    }
}
