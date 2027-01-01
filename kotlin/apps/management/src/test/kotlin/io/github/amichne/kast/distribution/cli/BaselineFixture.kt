package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.baseline.BaselineBlob
import io.github.amichne.kast.distribution.contract.baseline.BaselineComponentKind
import io.github.amichne.kast.distribution.contract.baseline.BaselineSource
import java.nio.file.Path

/** One baseline and the machine that it was made on. */
internal object BaselineFixture {
    const val STORE = "/root/.local/share/kast-workspaces"
    const val URL = "https://services.gradle.org/distributions/gradle-9.9.4-bin.zip"
    val STORAGE = IndexStorage(ContainerPlatform.LINUX_X64, "263.8311.190", "a".repeat(64))
    val TARGET = IndexTarget(STORAGE, Path.of(STORE), Path.of("$STORE/shared/gradle"))
    val MANIFEST =
        WorkspaceBaselineManifest(
            producer = BaselineProducer("1.2.3", "e".repeat(40), javaVersion = "25.0.5"),
            source = BaselineSource("https://github.com/example/project", "f".repeat(40)),
            storage = STORAGE,
            indexFormat = WorkspaceBaselineManifest.INDEX_FORMAT,
            paths = BaselinePaths(STORE, "$STORE/shared/gradle"),
            gradle = BaselineGradle("9.9.4", URL),
            buildInputs = "c".repeat(64),
            blobs = (BaselineComponentKind.entries - BaselineComponentKind.GRADLE_BUILD_CACHE).map(::blob),
        )
    val WITH_BUILD_CACHE =
        MANIFEST.copy(
            blobs = BaselineComponentKind.entries.map(::blob),
            schemaVersion = WorkspaceBaselineManifest.BUILD_CACHE_VERSION,
        )

    fun blob(kind: BaselineComponentKind) =
        BaselineBlob(
            kind = kind,
            digest = "sha256:${"1".repeat(64)}",
            bytes = 10,
            expandedBytes = 20,
            entries = 3,
            content = "2".repeat(64),
        )
}
