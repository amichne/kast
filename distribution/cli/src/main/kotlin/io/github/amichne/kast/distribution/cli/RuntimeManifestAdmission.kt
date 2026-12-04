package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path

/**
 * Builds of qualified, published runtimes. Composition pins the line a new product is built on; a container recorded on
 * 262 stays readable so an upgrade can stop and retire it.
 */
internal val recordedPlatformBuild = Regex("(?:262|263)\\.[0-9]+(?:\\.[0-9]+)*")
private const val MAXIMUM_RUNTIME_BYTES = 8_589_934_592L

/** Admits a runtime manifest's identity and inventory before any of its bytes are extracted or launched. */
internal fun admitRuntimeManifest(
    manifest: RuntimeArchiveManifest,
    version: String,
    platform: ContainerPlatform,
): Refinement<Unit, ContainerFailure> {
    if (!runtimeIdentityMatches(manifest, version, platform))
        return Refinement.Rejected(ContainerFailure.RUNTIME_MISMATCH)
    val files = manifest.files
    if (files.isEmpty() || files.size > MAXIMUM_RUNTIME_ENTRIES || files.map { it.path }.toSet().size != files.size)
        return Refinement.Rejected(ContainerFailure.INVALID_ARCHIVE)
    val names = files.mapTo(hashSetOf()) { it.path }
    if (files.any { !safeRuntimeEntry(it, names) }) return Refinement.Rejected(ContainerFailure.INVALID_ARCHIVE)
    val regular = files.filterIsInstance<RuntimeArchiveEntry.File>()
    val bootstrap = regular.singleOrNull {
        it.path == "${platform.host}/third-party-plugins/kast-managed-headless/lib/kast-managed-headless.jar"
    }
    val bootstrapMatches = bootstrap?.sha256 == manifest.bootstrapSha256
    val hostPresent = regular.any { it.path.startsWith("components/plugins/kast-ide-hosted/lib/") }
    return if (regular.sumOf { it.bytes } <= MAXIMUM_RUNTIME_BYTES && bootstrapMatches && hostPresent)
        Refinement.Refined(Unit)
    else Refinement.Rejected(ContainerFailure.INVALID_ARCHIVE)
}

private fun runtimeIdentityMatches(
    manifest: RuntimeArchiveManifest,
    version: String,
    platform: ContainerPlatform,
): Boolean {
    val schema = manifest.schemaVersion == 1 && manifest.kind == "KAST_RUNTIME_V1"
    val target = manifest.version == version && manifest.platform == platform
    val syntax =
        Regex("[0-9]+\\.[0-9]+\\.[0-9]+").matches(version) && recordedPlatformBuild.matches(manifest.platformBuild)
    val digests = runtimeDigest.matches(manifest.distributionSha256) && runtimeDigest.matches(manifest.bootstrapSha256)
    return schema && target && syntax && digests
}

private fun safeRuntimeEntry(entry: RuntimeArchiveEntry, names: Set<String>): Boolean {
    if (!safeRuntimePath(entry.path)) return false
    if (!(entry.path.startsWith("host/") || entry.path.startsWith("components/plugins/"))) return false
    // Ancestor membership is checked before extraction, without an O(n²) descendant scan.
    var ancestor = Path.of(entry.path).parent
    while (ancestor != null) {
        if (ancestor.toString() in names) return false
        ancestor = ancestor.parent
    }
    return when (entry) {
        is RuntimeArchiveEntry.File -> entry.bytes in 0..MAXIMUM_RUNTIME_BYTES && runtimeDigest.matches(entry.sha256)
        is RuntimeArchiveEntry.Link -> {
            val target = Path.of(entry.target)
            val location = Path.of(entry.path).parent.resolve(target).normalize()
            !target.isAbsolute && location.startsWith("host") && entry.target.none { it in "\u0000\r\n\\:" }
        }
    }
}

private fun safeRuntimePath(raw: String): Boolean =
    raw.isNotEmpty() &&
        raw.none { it in "\u0000\r\n\\:" } &&
        raw.split('/').all { it.isNotEmpty() && it != "." && it != ".." }
