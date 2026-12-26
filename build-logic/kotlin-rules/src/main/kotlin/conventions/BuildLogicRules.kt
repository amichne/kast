package conventions

import dev.detekt.gradle.Detekt
import dev.detekt.gradle.DetektCreateBaselineTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

/** Applies the Kotlin rules to a project of the `build-logic` build, and makes each compiler warning an error. */
class BuildLogicRules : Plugin<Project> {
    override fun apply(target: Project): Unit =
        with(target) {
            val repositoryRoot = isolated.rootProject.projectDirectory.dir("..")
            enforceKotlinRules(repositoryRoot, module = "build-logic${path.replace(':', '/')}".removeSuffix("/"))
            rejectCompilerWarnings()
            skipGeneratedSource()
        }

    private fun Project.rejectCompilerWarnings() {
        plugins.withId("org.jetbrains.kotlin.jvm") {
            configure<KotlinJvmProjectExtension> {
                compilerOptions {
                    allWarningsAsErrors.set(true)
                    // Gradle writes a redundant `public` into each plugin class that it generates for a script plugin.
                    freeCompilerArgs.add("-Xwarning-level=REDUNDANT_VISIBILITY_MODIFIER:disabled")
                }
            }
        }
    }

    // Gradle generates accessors and plugin classes into the main source set. Nobody can repair them.
    private fun Project.skipGeneratedSource() {
        val generated = layout.buildDirectory.get().asFile.toPath()
        tasks.withType<Detekt>().configureEach { exclude { it.file.toPath().startsWith(generated) } }
        tasks.withType<DetektCreateBaselineTask>().configureEach {
            exclude { it.file.toPath().startsWith(generated) }
        }
    }
}
