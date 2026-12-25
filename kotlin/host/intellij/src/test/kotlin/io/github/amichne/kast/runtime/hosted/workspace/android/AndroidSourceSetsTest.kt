package io.github.amichne.kast.runtime.hosted.workspace.android

import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType
import io.github.amichne.kast.workspace.gradle.android.AndroidComponent
import io.github.amichne.kast.workspace.gradle.android.AndroidComponentClasses
import io.github.amichne.kast.workspace.gradle.android.AndroidComponentDirectories
import io.github.amichne.kast.workspace.gradle.android.AndroidComponentKind
import io.github.amichne.kast.workspace.gradle.android.AndroidDependency
import io.github.amichne.kast.workspace.gradle.android.AndroidJavaLevel
import io.github.amichne.kast.workspace.gradle.android.AndroidProjectModel
import io.github.amichne.kast.workspace.gradle.android.AndroidSourceScope
import io.github.amichne.kast.workspace.gradle.android.AndroidUnselectedSource
import io.github.amichne.kast.workspace.gradle.android.AndroidVariantName
import io.github.amichne.kast.workspace.gradle.android.GradleIdentityPath
import io.github.amichne.kast.workspace.gradle.android.JvmProjectPart
import java.io.File
import org.jetbrains.plugins.gradle.model.DefaultExternalSourceSet
import org.jetbrains.plugins.gradle.model.ExternalLibraryDependency
import org.jetbrains.plugins.gradle.model.ExternalProjectDependency
import org.jetbrains.plugins.gradle.model.FileCollectionDependency
import org.jetbrains.plugins.gradle.service.project.GradleProjectResolverUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AndroidSourceSetsTest {
    private val variant = AndroidVariantName("demoDebug")
    private val app = GradleIdentityPath(":app")
    private val data = GradleIdentityPath(":core:data")
    private val names = projects(GradleIdentityPath(":") to ImportedProject("sample", MultiplatformSourceSets.NONE))

    private fun projects(vararg projects: Pair<GradleIdentityPath, ImportedProject>) =
        ImportedProjects(projects.toMap())

    private fun component(
        kind: AndroidComponentKind,
        sources: Set<File> = emptySet(),
        dependencies: List<AndroidDependency> = emptyList(),
        resourceClasses: Set<File> = emptySet(),
    ) =
        AndroidComponent(
            compilation = kind.compilation(variant),
            kind = kind,
            directories =
                AndroidComponentDirectories(
                    sources = sources,
                    generatedSources = setOf(File("build/generated/ksp/${kind.name}")),
                    resources = emptySet(),
                ),
            classes = AndroidComponentClasses(setOf(File("build/classes/${kind.name}")), resourceClasses),
            platform = listOf(File("platforms/android-36/android.jar")),
            dependencies = dependencies,
        )

    private fun selected(vararg components: AndroidComponent) =
        AndroidProjectModel.Selected(
            variant = variant,
            languageLevel = AndroidJavaLevel.Declared("11", "11"),
            components = components.toList(),
            unselected = emptyList(),
        )

    @Test
    fun `each component becomes a source set with the name of its compilation`() {
        val sourceSets =
            selected(
                    component(AndroidComponentKind.MAIN, setOf(File("src/main/kotlin"), File("src/demo/kotlin"))),
                    component(AndroidComponentKind.UNIT_TEST, setOf(File("src/test/kotlin"))),
                )
                .sourceSets(app, names)

        assertEquals(setOf("demoDebug", "demoDebugUnitTest"), sourceSets.keys)
        val main = sourceSets.getValue("demoDebug")
        assertEquals("demoDebug", main.name)
        assertEquals("11", main.sourceCompatibility)
        assertEquals(emptyList<String>(), main.compilerArguments)
        assertEquals(
            setOf(File("src/main/kotlin"), File("src/demo/kotlin")),
            main.sources.getValue(ExternalSystemSourceType.SOURCE).srcDirs,
        )
        assertEquals(
            setOf(File("build/generated/ksp/MAIN")),
            main.sources.getValue(ExternalSystemSourceType.SOURCE_GENERATED).srcDirs,
        )
        assertEquals(
            setOf(File("src/test/kotlin")),
            sourceSets.getValue("demoDebugUnitTest").sources.getValue(ExternalSystemSourceType.TEST).srcDirs,
        )
    }

    @Test
    fun `source outside the selected variant keeps the source set that declares it`() {
        fun source(sourceSet: String, scope: AndroidSourceScope, directory: String) =
            AndroidUnselectedSource(sourceSet, scope, File(directory))
        val sourceSets =
            AndroidProjectModel.Selected(
                    variant = variant,
                    languageLevel = AndroidJavaLevel.Undeclared,
                    components = emptyList(),
                    unselected =
                        listOf(
                            source("prod", AndroidSourceScope.PRODUCTION, "src/prod/java"),
                            source("prod", AndroidSourceScope.PRODUCTION, "src/prod/kotlin"),
                            source("testRelease", AndroidSourceScope.TEST, "src/testRelease/kotlin"),
                        ),
                )
                .unselectedSourceSets()

        assertEquals(
            mapOf(
                "prod" to
                    mapOf(ExternalSystemSourceType.SOURCE to setOf(File("src/prod/java"), File("src/prod/kotlin"))),
                "testRelease" to mapOf(ExternalSystemSourceType.TEST to setOf(File("src/testRelease/kotlin"))),
            ),
            sourceSets.mapValues { (_, sourceSet) -> sourceSet.sources.mapValues { it.value.srcDirs } },
        )
    }

    @Test
    fun `a directory that two components compile belongs to the first one`() {
        val shared = File("src/sharedTest/kotlin")
        val sourceSets =
            selected(
                    component(AndroidComponentKind.UNIT_TEST, setOf(shared)),
                    component(AndroidComponentKind.ANDROID_TEST, setOf(shared, File("src/androidTest/kotlin"))),
                )
                .sourceSets(app, names)

        fun sources(name: String) = sourceSets.getValue(name).sources.getValue(ExternalSystemSourceType.TEST).srcDirs
        assertEquals(setOf(shared), sources("demoDebugUnitTest"))
        assertEquals(setOf(File("src/androidTest/kotlin")), sources("demoDebugAndroidTest"))
    }

    @Test
    fun `IDEA finds the module of a project dependency by its id`() {
        val dependencies =
            listOf(
                AndroidDependency.Component(data, AndroidComponentKind.MAIN.compilation(variant)),
                AndroidDependency.JvmProject(GradleIdentityPath(":core:model"), JvmProjectPart.MAIN, emptyList()),
                AndroidDependency.JvmProject(GradleIdentityPath(":"), JvmProjectPart.TEST_FIXTURES, emptyList()),
            )
        val imported =
            selected(component(AndroidComponentKind.MAIN, dependencies = dependencies)).sourceSets(app, names)

        assertEquals(
            listOf(":core:data:demoDebug", ":core:model:main", "sample:testFixtures"),
            imported
                .getValue("demoDebug")
                .dependencies
                .filterIsInstance<ExternalProjectDependency>()
                .map(GradleProjectResolverUtil::getModuleId),
        )
    }

    @Test
    fun `projects with the same name stay separate dependencies`() {
        val compilation = AndroidComponentKind.MAIN.compilation(variant)
        val projects = listOf(":feature:search:api", ":feature:topic:api").map(::GradleIdentityPath)
        val names = ImportedProjects(projects.associateWith { ImportedProject("api", MultiplatformSourceSets.NONE) })
        val dependencies = projects.map { AndroidDependency.Component(it, compilation) }

        val imported =
            selected(component(AndroidComponentKind.MAIN, dependencies = dependencies)).sourceSets(app, names)

        val ids =
            imported.getValue("demoDebug").dependencies.filterIsInstance<ExternalProjectDependency>().map { it.id }
        assertEquals(2, ids.toSet().size)
    }

    @Test
    fun `a dependency on a multiplatform project binds to the source sets that it publishes`() {
        val shared = GradleIdentityPath(":shared")
        val layout = MultiplatformSourceSets(listOf("androidMain", "commonMain"), emptyMap())
        val dependency = AndroidDependency.JvmProject(shared, JvmProjectPart.MAIN, emptyList())

        val imported =
            selected(component(AndroidComponentKind.MAIN, dependencies = listOf(dependency)))
                .sourceSets(app, projects(shared to ImportedProject("shared", layout)))

        assertEquals(listOf(":shared:androidMain", ":shared:commonMain"), imported.moduleIds())
    }

    @Test
    fun `an Android component of a multiplatform project brings the source sets that it compiles with`() {
        val shared = GradleIdentityPath(":shared")
        val main = AndroidComponentKind.MAIN.compilation(variant)
        val projects =
            projects(
                shared to
                    ImportedProject("shared", MultiplatformSourceSets(emptyList(), mapOf(main to listOf("commonMain"))))
            )
        val dependent =
            component(AndroidComponentKind.MAIN, dependencies = listOf(AndroidDependency.Component(shared, main)))

        assertEquals(
            listOf(":shared:commonMain"),
            selected(component(AndroidComponentKind.MAIN)).sourceSets(shared, projects).moduleIds(),
        )
        assertEquals(
            listOf(":shared:demoDebug", ":shared:commonMain"),
            selected(dependent).sourceSets(app, projects).moduleIds(),
        )
    }

    private fun Map<String, DefaultExternalSourceSet>.moduleIds(): List<String> {
        val dependencies = getValue("demoDebug").dependencies.filterIsInstance<ExternalProjectDependency>()
        assertEquals(dependencies.size, dependencies.map { it.id }.toSet().size)
        return dependencies.map(GradleProjectResolverUtil::getModuleId)
    }

    @Test
    fun `the classpath keeps its order and exports only the generated resource classes`() {
        val library =
            AndroidDependency.Library(
                group = "group",
                name = "name",
                version = "1.0",
                classes = listOf(File("classes.jar"), File("extra.jar")),
            )
        val classpath =
            selected(
                    component(
                        AndroidComponentKind.MAIN,
                        dependencies = listOf(library),
                        resourceClasses = setOf(File("R.jar")),
                    )
                )
                .sourceSets(app, names)
                .getValue("demoDebug")
                .dependencies

        val files =
            classpath
                .sortedBy { it.classpathOrder }
                .flatMap { dependency ->
                    when (dependency) {
                        is ExternalLibraryDependency -> listOf(dependency.file.name)
                        is FileCollectionDependency -> dependency.files.map(File::getName)
                        else -> error("Unexpected dependency $dependency")
                    }
                }
        assertEquals(listOf("R.jar", "classes.jar", "extra.jar", "android.jar"), files)
        assertEquals(
            listOf("R.jar"),
            classpath
                .filter { it.exported }
                .filterIsInstance<FileCollectionDependency>()
                .flatMap { it.files }
                .map { it.name },
        )
    }
}
