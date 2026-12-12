import org.gradle.api.tasks.testing.Test

plugins {
    id("kast.runtime-serialization-app")
    id("kast.role.cli")
}

group = "${providers.gradleProperty("GROUP").get()}.distribution"

base {
    archivesName.set("distribution-cli")
}

application {
    applicationName = "kast"
    mainClass = "io.github.amichne.kast.distribution.cli.KastManagementMainKt"
}

dependencies {
    implementation(project(":distribution:contract"))
    implementation(project(":distribution:managed"))
    implementation(project(":evidence:sqlite"))
    implementation(project(":protocol:registry"))
    implementation(libs.clikt.core)
    testImplementation(libs.json.schema.validator)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.named<Test>("test") {
    useJUnitPlatform()
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    // ManagementFileLockTest runs the production Python management_lock in a child process.
    // Python writes bytecode caches beside the source while other tasks run; they are not source.
    inputs
        .files(
            fileTree(layout.projectDirectory.dir("../../../packaging/internal/installation")) {
                exclude("**/__pycache__/**")
            }
        )
        .withPropertyName("pythonInstallation")
        .withPathSensitivity(PathSensitivity.RELATIVE)
        .ignoreEmptyDirectories()
    // Recorded-line readers must admit the platform build of the pinned acceptance baseline.
    inputs
        .file(layout.projectDirectory.file("../../../config/ci/acceptance-baseline.json"))
        .withPropertyName("acceptanceBaseline")
        .withPathSensitivity(PathSensitivity.NONE)
}

val generateVersion =
    tasks.register<Copy>("generateManagementVersion") {
        from("src/main/templates/ManagementVersion.kt.in")
        into(
            layout.buildDirectory.dir(
                "generated/sources/management-version/kotlin/io/github/amichne/kast/distribution/cli"
            )
        )
        val managementVersion = project.version.toString()
        inputs.property("managementVersion", managementVersion)
        expand("version" to managementVersion)
        rename { "ManagementVersion.kt" }
    }

val versionSources =
    kastGeneratedSources.from(
        layout.buildDirectory.dir("generated/sources/management-version/kotlin"),
        generateVersion,
    )

kotlin.sourceSets.main {
    kotlin.srcDir(versionSources)
}

tasks.named("compileKotlin") { dependsOn(generateVersion) }
