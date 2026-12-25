package io.github.amichne.kast.workspace.gradle.android

import com.android.builder.model.v2.ide.AbstractArtifact
import com.android.builder.model.v2.ide.BasicVariant
import com.android.builder.model.v2.ide.SourceProvider
import com.android.builder.model.v2.ide.Variant
import com.android.builder.model.v2.models.BasicAndroidProject
import java.io.File

/** The sources, outputs and platform of one component, before its dependencies are known. */
internal class DeclaredComponent(
    val compilation: AndroidCompilationName,
    val kind: AndroidComponentKind,
    val providers: List<SourceProvider>,
    val artifact: AbstractArtifact,
) {
    fun imported(platform: List<File>, dependencies: List<AndroidDependency>): AndroidComponent {
        val (archives, outputs) = artifact.classesFolders.partition { it.extension == "jar" }
        return AndroidComponent(
            compilation = compilation,
            kind = kind,
            directories =
                AndroidComponentDirectories(
                    sources = providers.flatMap(SourceProvider::codeDirectories).toSet(),
                    generatedSources = artifact.generatedSourceFolders.toSet(),
                    resources = providers.flatMap { it.resourcesDirectories }.toSet(),
                ),
            classes = AndroidComponentClasses(outputs = outputs.toSet(), resourceClasses = archives.toSet()),
            platform = platform,
            dependencies = dependencies,
        )
    }
}

internal fun SourceProvider.codeDirectories(): Set<File> = (javaDirectories + kotlinDirectories).toSet()

/** Join the declared source sets of [basic] with the compiled artifacts of [compiled], which describe one variant. */
internal fun declaredComponents(
    project: BasicAndroidProject,
    basic: BasicVariant,
    compiled: Variant,
): List<DeclaredComponent> {
    val name = AndroidVariantName(basic.name)
    val containers = project.containersOf(basic).map { it.providers() }
    val declared = basic.artifacts()
    return compiled.artifacts().map { (kind, artifact) ->
        val own = declared[kind]?.providers().orEmpty()
        DeclaredComponent(
            compilation = kind.compilation(name),
            kind = kind,
            providers = containers.mapNotNull { it[kind] } + own,
            artifact = artifact,
        )
    }
}

/** Source directories that the build declares and that no component in [selected] compiles. */
internal fun unselectedSources(
    project: BasicAndroidProject,
    selected: List<DeclaredComponent>,
): List<AndroidUnselectedSource> {
    val imported = selected.flatMapTo(HashSet()) { component -> component.providers.flatMap { it.codeDirectories() } }
    val declared =
        project.containers().map { it.providers() } +
            project.variants.map { variant -> variant.artifacts().mapValues { it.value.providers() } }.flatMap(::single)
    return declared
        .flatMap { it.entries }
        .flatMap { (kind, provider) ->
            provider.codeDirectories().map { AndroidUnselectedSource(provider.name, kind.scope(), it) }
        }
        .filter { it.directory !in imported }
        .distinctBy { it.directory }
}

private fun single(
    providers: Map<AndroidComponentKind, List<SourceProvider>>
): List<Map<AndroidComponentKind, SourceProvider>> = providers.flatMap { (kind, declared) ->
    declared.map { mapOf(kind to it) }
}

internal fun AndroidComponentKind.scope(): AndroidSourceScope =
    when (this) {
        AndroidComponentKind.MAIN -> AndroidSourceScope.PRODUCTION
        AndroidComponentKind.TEST_FIXTURES,
        AndroidComponentKind.UNIT_TEST,
        AndroidComponentKind.SCREENSHOT_TEST,
        AndroidComponentKind.ANDROID_TEST -> AndroidSourceScope.TEST
    }
