package conventions

import dev.detekt.gradle.Detekt
import dev.detekt.gradle.DetektCreateBaselineTask
import dev.detekt.gradle.extensions.DetektExtension
import dev.detekt.gradle.plugin.DetektPlugin
import org.gradle.api.Project
import org.gradle.api.file.Directory
import org.gradle.kotlin.dsl.apply
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.named
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

/**
 * Turns on the compiler and Detekt rules that each Kotlin module of this repository obeys.
 *
 * [module] names the directory below `config/detekt/baselines` that records the existing findings of the module.
 */
internal fun Project.enforceKotlinRules(repositoryRoot: Directory, module: String) {
    enforceDetektRules(repositoryRoot, module)
    enforceCompilerRules()
}

private fun Project.enforceDetektRules(repositoryRoot: Directory, module: String) {
    val baselines = repositoryRoot.dir("config/detekt/baselines/$module")
    apply<DetektPlugin>()
    configure<DetektExtension> {
        config.setFrom(repositoryRoot.file("config/detekt/detekt.yml"))
        baseline.set(baselines.file("baseline.xml"))
        buildUponDefaultConfig.set(true)
        // The Kotlin Analysis API caches classes in a map that is not thread-safe (KT-88461). With parallel analysis
        // a task then fails at random with an ArrayIndexOutOfBoundsException.
        parallel.set(false)
    }

    // The plugin's base path convention is the absolute root directory, a task input, so every checkout
    // computed its own cache key. Clearing the convention drops the input. A passing analysis reports no
    // finding, so its reports name no path.
    tasks.withType<Detekt>().configureEach { basePath.unsetConvention() }
    tasks.withType<DetektCreateBaselineTask>().configureEach { basePath.unsetConvention() }

    // The plugin gives a classpath, and so type resolution, to its one task per compilation only. Without a
    // classpath Detekt skips each type-aware rule and still passes. So `detekt` reads no source itself; it
    // requires the typed task of every compilation, including those of source sets added later.
    val typedDetekt = tasks.withType<Detekt>().matching { it.name != "detekt" && !it.name.endsWith("SourceSet") }

    tasks.named<Detekt>("detekt") {
        setSource(files())
        dependsOn(typedDetekt)
    }
    rejectStaleFindings(baselines)
}

// The compiler decides reachability, unused outcomes and unchecked casts. Detekt's own reachability rule reports
// reachable code, so it stays off. Kotlin reports UNREACHABLE_CODE and UNUSED_VARIABLE only with extra warnings.
// Without them, the error level has no effect. A call can drop its result only through `val _ =`, which
// verifyClosedFlow counts in product source.
private fun Project.enforceCompilerRules() {
    plugins.withId("org.jetbrains.kotlin.jvm") {
        configure<KotlinJvmProjectExtension> {
            compilerOptions {
                extraWarnings.set(true)
                freeCompilerArgs.add("-Xreturn-value-checker=full")
                freeCompilerArgs.addAll(
                    listOf("UNREACHABLE_CODE", "RETURN_VALUE_NOT_USED", "UNUSED_VARIABLE", "UNCHECKED_CAST").map {
                        "-Xwarning-level=$it:error"
                    }
                )
            }
        }
    }
}
