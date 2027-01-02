package io.github.amichne.kast.cli.wire

import io.github.amichne.kast.cli.publicshell.FRONTEND_CATALOG_SCHEMA_VERSION
import io.github.amichne.kast.cli.publicshell.PublicFrontendCatalogDocument
import io.github.amichne.kast.coordinator.PublicInvocationProtocol
import io.github.amichne.kast.distribution.contract.INSTALLATION_MANIFEST_SCHEMA_VERSION
import io.github.amichne.kast.distribution.contract.InstallationManifest
import io.github.amichne.kast.distribution.contract.LIBRARY_CONTENT_TIME_DIGITS
import io.github.amichne.kast.distribution.contract.RUNTIME_CONTENT_TIME_SECONDS
import io.github.amichne.kast.distribution.contract.baseline.BASELINE_SCHEMA_VERSION
import io.github.amichne.kast.distribution.contract.baseline.BaselineAssessment
import io.github.amichne.kast.distribution.contract.baseline.BaselineImport
import io.github.amichne.kast.distribution.contract.baseline.BaselineIndexing
import io.github.amichne.kast.distribution.contract.baseline.BaselineJournal
import io.github.amichne.kast.distribution.contract.baseline.BaselinePolicy
import io.github.amichne.kast.distribution.contract.baseline.BaselinePreparation
import io.github.amichne.kast.distribution.contract.baseline.BaselineProduced
import io.github.amichne.kast.distribution.contract.baseline.BaselineProduction
import io.github.amichne.kast.distribution.contract.baseline.BaselineRetirement
import io.github.amichne.kast.distribution.contract.baseline.BaselineVacancy
import io.github.amichne.kast.distribution.contract.baseline.BaselineWorkspace
import io.github.amichne.kast.distribution.contract.baseline.OciIndex
import io.github.amichne.kast.distribution.contract.baseline.OciLayout
import io.github.amichne.kast.distribution.contract.baseline.OciManifest
import io.github.amichne.kast.distribution.contract.baseline.RegistryToken
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationParameter
import io.github.amichne.kast.distribution.contract.configuration.ControlSetting

/**
 * Writes the Go types of each JSON file that Go and the JVM share. A changed Kotlin declaration then changes a Go type,
 * and the Go build rejects each consumer that does not agree.
 */
object GoContracts {
    internal fun render(): String =
        emitGo(
            numbers =
                listOf(
                    GoNumber("PublicFrontendCatalogSchemaVersion", FRONTEND_CATALOG_SCHEMA_VERSION),
                    GoNumber("PublicInvocationProtocolVersion", PublicInvocationProtocol.version),
                    GoNumber("InstallationManifestSchemaVersion", INSTALLATION_MANIFEST_SCHEMA_VERSION),
                    GoNumber("BaselineSchemaVersion", BASELINE_SCHEMA_VERSION),
                    GoNumber("RuntimeContentTimeSeconds", RUNTIME_CONTENT_TIME_SECONDS),
                    GoNumber("LibraryContentTimeDigits", LIBRARY_CONTENT_TIME_DIGITS),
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
                ) + baselineContracts(),
            variables =
                ControlSetting.entries.map { GoVariable("Variable" + it.name.goWords(), it.key) } +
                    ConfigurationParameter.HOST_MAX_HEAP_MIB.let { GoVariable("Variable" + it.name.goWords(), it.key) },
        )

    private fun String.goWords() = split('_').joinToString("") { it.lowercase().replaceFirstChar(Char::uppercase) }

    /** The journal holds the receipt, so the receipt needs no entry of its own. */
    private fun baselineContracts(): List<GoContract> =
        listOf(
                BaselineWorkspace.serializer(),
                BaselineAssessment.serializer(),
                BaselineImport.serializer(),
                BaselineIndexing.serializer(),
                BaselineVacancy.serializer(),
                BaselineRetirement.serializer(),
            )
            .map {
                GoContract.JvmWrites(it.descriptor, views = emptyList())
            } +
            listOf(
                    BaselineProduction.serializer(),
                    BaselineProduced.serializer(),
                    BaselinePreparation.serializer(),
                    BaselineJournal.serializer(),
                    BaselinePolicy.serializer(),
                    OciManifest.serializer(),
                    OciIndex.serializer(),
                    OciLayout.serializer(),
                    RegistryToken.serializer(),
                )
                .map { GoContract.GoWrites(it.descriptor, views = emptyList()) }

    @JvmStatic
    fun main(arguments: Array<String>) {
        check(arguments.isEmpty())
        print(render())
    }
}
