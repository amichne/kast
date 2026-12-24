package io.github.amichne.kast.distribution.contract

import kotlinx.serialization.Required
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One physical installation payload under the stable managed root. */
const val INSTALLATION_MANIFEST_SCHEMA_VERSION: Int = 3

/**
 * The payload manifest, `installation.json`. The Go Control executable writes it, and the JVM processes and that
 * executable read it.
 *
 * This is its only declaration. `generateGoContracts` projects the Go types from this serializer, so do not declare
 * another shape for the same file, not even one with fewer fields.
 */
@Serializable
data class InstallationManifest(
    @Required val schemaVersion: Int = INSTALLATION_MANIFEST_SCHEMA_VERSION,
    val semanticVersion: String,
    val installationRoot: String,
    val payloadIdentity: String,
    val controlSha256: String,
    val hostedPluginSha256: String? = null,
    val codexHome: String,
    val configuration: String,
    val workspaceRegistry: String,
    val stateRoot: String,
    val externalAnchors: List<ExternalAnchor>,
    val payloadFiles: List<PayloadFile>,
    val retention: Retention = Retention(),
)

@Serializable
data class ExternalAnchor(
    val kind: String,
    val path: String,
    val expectedLinkTarget: String? = null,
    val requiresCurrentTarget: String? = null,
    val expectedExecutable: String? = null,
    val expectedLabel: String? = null,
    val identityReceipt: String? = null,
    val expectedPhysicalDirectory: String? = null,
    val ownership: String = "declared-not-observed",
)

/** [path] is relative to the installation, and [mode] holds the POSIX permission bits. */
@Serializable data class PayloadFile(val path: String, val sha256: String, val mode: Int)

@Serializable
data class Retention(
    val payload: String = "until-successful-upgrade-or-explicit-uninstall",
    val config: String = "until-successful-upgrade-or-explicit-uninstall",
    val state: String = "after-exact-process-retirement",
    val externalAnchors: String = "after-live-identity-match",
)

/** Admits a manifest of this build only. */
val installationManifestJson: Json = Json {
    encodeDefaults = true
    explicitNulls = false
    ignoreUnknownKeys = false
}

/** Admits a manifest that a later build wrote with additional fields. The reader checks the schema version. */
val additiveInstallationManifestJson: Json = Json(installationManifestJson) { ignoreUnknownKeys = true }
