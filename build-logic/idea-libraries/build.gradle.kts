import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.Internal
import org.gradle.process.CommandLineArgumentProvider

abstract class IsolatedGradleHomes : CommandLineArgumentProvider {
    @get:Internal abstract val directory: DirectoryProperty

    override fun asArguments(): Iterable<String> =
        listOf("-Dkast.isolatedGradleHomes=${directory.get().asFile.absolutePath}")
}

plugins {
    `kotlin-dsl`
    id("kast.build-logic-rules")
}

group = "kast.build"

dependencies {
    testImplementation(gradleTestKit())
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    jvmArgumentProviders.add(
        objects.newInstance<IsolatedGradleHomes>().apply {
            directory = layout.buildDirectory.dir("isolated-gradle-homes")
        },
    )
}
