import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.tasks.testing.Test
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import support.consumeProjectOutput

plugins {
    `java-test-fixtures`
    id("kast.kotlin-library")
    kotlin("plugin.serialization")
    id("kast.role.ide-read-only")
}

val repositoryRoot = project.isolated.rootProject.projectDirectory

group = "${providers.gradleProperty("GROUP").get()}.workspace"

base {
    archivesName.set("workspace-intellij-read")
}

private val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")
private val ideHostBuild = catalog.findVersion("idea-platform-build").get().requiredVersion

val workspaceReadIdeaDistribution =
    configurations.create("workspaceReadIdeaDistribution") {
        isCanBeConsumed = false
        isCanBeResolved = true
    }

private fun ideaFamily(family: IdeaLibraryFamily): FileCollection = ideaLibraries(workspaceReadIdeaDistribution, family)

private val ideaLibraries: FileCollection = ideaFamily(IdeaLibraryFamily.PLATFORM)

private val kotlinPluginLibraries: FileCollection = ideaFamily(IdeaLibraryFamily.KOTLIN)

private val javaPluginLibraries: FileCollection = ideaFamily(IdeaLibraryFamily.JAVA)

private val gradlePluginLibraries: FileCollection = ideaFamily(IdeaLibraryFamily.GRADLE)

dependencies {
    implementation(project(":protocol:contract"))
    implementation(project(":workspace:contract"))
    implementation(project(":symbol:contract"))
    compileOnly(catalog.findLibrary("serialization-json").get())

    workspaceReadIdeaDistribution("com.jetbrains.intellij.idea:ideaIC:$ideHostBuild@zip") {
        isTransitive = false
    }
    compileOnly(ideaLibraries)
    compileOnly(kotlinPluginLibraries)
    compileOnly(javaPluginLibraries)
    compileOnly(gradlePluginLibraries)
    testImplementation(gradlePluginLibraries)
    testImplementation(ideaLibraries)
    testImplementation(kotlinPluginLibraries)
    testImplementation(catalog.findLibrary("serialization-json").get())
    testImplementation(testFixtures(project(":workspace:contract")))
    testFixturesApi(project(":workspace:contract"))
    testFixturesApi(project(":protocol:contract"))
    testFixturesApi(catalog.findLibrary("coroutines-core").get())
    testFixturesImplementation(project(":symbol:contract"))
    testFixturesImplementation(testFixtures(project(":workspace:contract")))
    testImplementation(testFixtures(project(":evidence:read")))
}

private val workspaceContractClasses =
    consumeProjectOutput("workspaceContractClasses", ":workspace:contract", "kastProductionClasses")

// Friend paths are internal to the task key: the contract classes already enter it as classpath.
tasks.withType<KotlinCompile>().configureEach {
    dependsOn(workspaceContractClasses)
    friendPaths.from(workspaceContractClasses)
}

tasks.withType<Test>().configureEach {
    exclude("**/EpochSignalApiContract.class")
}

// The actual encoder is compared with the exact bytes also validated by CLI schema tests.
tasks.named("test") {
    inputs
        .file(repositoryRoot.file("kotlin/apps/control/src/test/resources/hosted-read-failure-encodings.json"))
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
