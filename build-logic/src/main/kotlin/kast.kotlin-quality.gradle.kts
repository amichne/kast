import conventions.KotlinFileLengthTask
import dev.detekt.gradle.Detekt
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    id("com.diffplug.spotless")
    id("dev.detekt")
}

val repositoryRoot = project.isolated.rootProject.projectDirectory

spotless {
    kotlin {
        target("src/**/*.kt")
        // The schema generator owns these bytes; verifyPublicQueryGeneration enforces parity.
        targetExclude(
            "src/main/kotlin/io/github/amichne/kast/coordinator/query/PublicToolDocuments.kt",
            "src/main/kotlin/io/github/amichne/kast/coordinator/query/PublicToolDiscoveryDocuments.kt",
            "src/main/kotlin/io/github/amichne/kast/coordinator/query/PublicToolTrace.kt",
            "src/main/kotlin/io/github/amichne/kast/protocol/registry/PublicToolIdentity.kt",
        )
        ktfmt("0.64").kotlinlangStyle().configure {
            it.setMaxWidth(120)
        }
    }
    kotlinGradle {
        target("*.gradle.kts")
        ktfmt("0.64").kotlinlangStyle().configure {
            it.setMaxWidth(120)
        }
    }
}

detekt {
    toolVersion = "2.0.0-alpha.6"
    config.setFrom(File(repositoryRoot.asFile, "config/detekt/detekt.yml"))
    baseline.set(
        File(repositoryRoot.asFile, "config/detekt/baselines/${project.path.removePrefix(":").replace(':', '/')}/baseline.xml")
    )
    buildUponDefaultConfig = true
    parallel = true
}

// The plugin's base path convention is the absolute root directory, a task input, so every checkout
// computed its own cache key. Clearing the convention drops the input. A passing analysis reports no
// finding, so its reports name no path.
tasks.withType<Detekt>().configureEach {
    basePath.convention(null as String?)
}

// The plugin gives a classpath, and so type resolution, to its one task per compilation only. Without a
// classpath Detekt skips each type-aware rule and still passes. So `detekt` reads no source itself; it
// requires the typed task of every compilation, including those of source sets added later.
val typedDetekt = tasks.withType<Detekt>().matching { it.name != "detekt" && !it.name.endsWith("SourceSet") }

tasks.named<Detekt>("detekt") {
    setSource(files())
    dependsOn(typedDetekt)
}

// The compiler decides reachability, unused outcomes and unchecked casts. Detekt's own reachability rule reports
// reachable code, so it stays off. Kotlin reports UNREACHABLE_CODE and UNUSED_VARIABLE only with extra warnings.
// Without them, the error level has no effect. A call can drop its result only through `val _ =`, which
// verifyClosedFlow counts in product source.
plugins.withId("org.jetbrains.kotlin.jvm") {
    extensions.configure<KotlinJvmProjectExtension> {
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

val checkMainKotlinFileLength = tasks.register<KotlinFileLengthTask>("checkMainKotlinFileLength") {
        group = "verification"
        description = "Rejects production Kotlin files larger than the structural reading budget."
        sourceFiles.from(fileTree("src/main") { include("**/*.kt") })
        maximumLines = 400
        baselineFile.set(repositoryRoot.file("config/kotlin/file-length-baseline.tsv"))
    }

val checkTestKotlinFileLength = tasks.register<KotlinFileLengthTask>("checkTestKotlinFileLength") {
        group = "verification"
        description = "Rejects test Kotlin files larger than the test reading budget."
        sourceFiles.from(fileTree("src/test") { include("**/*.kt") })
        maximumLines = 600
        baselineFile.set(repositoryRoot.file("config/kotlin/file-length-baseline.tsv"))
    }

tasks.named("check") {
    dependsOn(
        "spotlessCheck",
        "detekt",
        checkMainKotlinFileLength,
        checkTestKotlinFileLength,
    )
}

tasks.register("scopedCheck") {
    group = "verification"
    description = "Examines this module's format, structure, Detekt findings and unit tests without product assembly."
    dependsOn("spotlessCheck", checkMainKotlinFileLength, checkTestKotlinFileLength, "detekt", "test")
}
