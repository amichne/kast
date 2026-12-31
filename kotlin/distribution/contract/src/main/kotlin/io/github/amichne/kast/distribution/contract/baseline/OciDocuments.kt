package io.github.amichne.kast.distribution.contract.baseline

import kotlinx.serialization.Serializable

// The parts of the OCI image and distribution formats that a baseline uses. Go reads and writes them; the types are
// here because generated Go types are the only JSON shapes that Go declares. A reader ignores other fields.

/** The media type and annotation names of a baseline artifact. */
object BaselineMedia {
    const val ARTIFACT = "application/vnd.kast.baseline.v1"
    const val MANIFEST = "application/vnd.kast.baseline.manifest.v1+json"
    const val GRADLE = "application/vnd.kast.baseline.gradle.v1.tar+gzip"
    const val INDEX = "application/vnd.kast.baseline.index.v1.zip"
}

@Serializable
data class OciDescriptor(
    val mediaType: String,
    val digest: String,
    val size: Long,
    val annotations: Map<String, String>? = null,
)

@Serializable
data class OciManifest(
    val schemaVersion: Int,
    val mediaType: String,
    val artifactType: String,
    val config: OciDescriptor,
    val layers: List<OciDescriptor>,
)

@Serializable
data class OciIndex(
    val schemaVersion: Int,
    val mediaType: String,
    val manifests: List<OciDescriptor>,
)

/** The marker file `oci-layout` of a local layout. */
@Serializable data class OciLayout(val imageLayoutVersion: String)

/** A registry's answer to a token request. */
@Serializable data class RegistryToken(val token: String)
