package io.github.amichne.kast.workspace.gradle.android

import com.android.builder.model.v2.ide.ArtifactDependencies
import com.android.builder.model.v2.ide.GraphItem
import com.android.builder.model.v2.ide.Library
import com.android.builder.model.v2.ide.LibraryInfo
import com.android.builder.model.v2.ide.LibraryType
import com.android.builder.model.v2.ide.ProjectInfo
import java.io.File
import java.util.ArrayDeque

/** A dependency as the plugin resolved it. A project here has no component yet, because it may not be selected yet. */
internal sealed interface ResolvedDependency {
    class External(val dependency: AndroidDependency) : ResolvedDependency

    class Project(
        val identity: GradleIdentityPath,
        val qualifiers: Set<VariantQualifier>,
        val part: JvmProjectPart,
        val artifacts: List<File>,
    ) : ResolvedDependency
}

/** Read the whole compile classpath in breadth-first order, each library once. */
internal fun ArtifactDependencies.resolved(libraries: Map<String, Library>): List<ResolvedDependency> =
    compileKeys().flatMap { key -> libraries[key]?.resolved().orEmpty() } +
        unresolvedDependencies.map {
            ResolvedDependency.External(AndroidDependency.Unresolved(it.name, it.cause.orEmpty()))
        }

/** An item can repeat a key without its dependencies, so a key is complete only once an item has listed them. */
private fun ArtifactDependencies.compileKeys(): Set<String> {
    val keys = LinkedHashSet<String>()
    val expanded = HashSet<String>()
    val queue = ArrayDeque<GraphItem>(compileDependencies)
    while (queue.isNotEmpty()) {
        val item = queue.remove()
        keys += item.key
        val dependencies = item.dependencies
        if (dependencies.isNotEmpty() && expanded.add(item.key)) queue.addAll(dependencies)
    }
    return keys
}

private fun Library.resolved(): List<ResolvedDependency> =
    when (type) {
        LibraryType.PROJECT -> projectInfo?.let { listOf(it.resolved(listOfNotNull(artifact))) }.orEmpty()
        LibraryType.ANDROID_LIBRARY -> external(androidLibraryData?.compileJarFiles.orEmpty())
        LibraryType.JAVA_LIBRARY -> external(listOfNotNull(artifact))
        LibraryType.RELOCATED,
        LibraryType.NO_ARTIFACT_FILE -> emptyList()
    }

private fun ProjectInfo.resolved(artifacts: List<File>): ResolvedDependency =
    ResolvedDependency.Project(
        identity = GradleIdentityPath.of(buildId, projectPath),
        qualifiers = (listOfNotNull(buildType) + productFlavors.values).map(::VariantQualifier).toSet(),
        part = if (isTestFixtures) JvmProjectPart.TEST_FIXTURES else JvmProjectPart.MAIN,
        artifacts = artifacts,
    )

private fun Library.external(classes: List<File>): List<ResolvedDependency> {
    if (classes.isEmpty()) return emptyList()
    val files = classes.toList()
    val coordinates = libraryInfo?.takeUnless(LibraryInfo::isLocalFile)
    val dependency =
        if (coordinates == null) AndroidDependency.Files(files)
        else
            AndroidDependency.Library(
                group = coordinates.group,
                name = coordinates.name,
                version = coordinates.version,
                classes = files,
            )
    return listOf(ResolvedDependency.External(dependency))
}

/** The plugin gives a local archive a made-up group such as `__local_aars__`. */
private fun LibraryInfo.isLocalFile(): Boolean = group.startsWith("__")
