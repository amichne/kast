plugins {
    id("kast.kotlin-library")
    id("kast.role.gradle-model")
}

private val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")
private val ideHostBuild = catalog.findVersion("idea-platform-build").get().requiredVersion

base { archivesName.set("workspace-gradle-android") }

val androidModelIdeaDistribution =
    configurations.create("androidModelIdeaDistribution") {
        isCanBeConsumed = false
        isCanBeResolved = true
    }

private val gradlePluginLibraries: FileCollection =
    ideaLibraries(androidModelIdeaDistribution, IdeaLibraryFamily.GRADLE)

// The library declares Java 17 for its version 1 interfaces. The version 2 interfaces, which alone are used here, are
// Java 8 classes, so a daemon on an older Java can load them.
listOf(configurations.compileClasspath, configurations.runtimeClasspath, configurations.testCompileClasspath)
    .plus(configurations.testRuntimeClasspath)
    .forEach { classpath ->
        classpath { attributes.attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 17) }
    }

dependencies {
    // The Android Gradle plugin serves these interfaces to a Tooling API client. The Host needs no Android plugin.
    implementation(libs.android.builder.model) { isTransitive = false }
    androidModelIdeaDistribution("com.jetbrains.intellij.idea:ideaIC:$ideHostBuild@zip") { isTransitive = false }
    compileOnly(gradlePluginLibraries)
}
