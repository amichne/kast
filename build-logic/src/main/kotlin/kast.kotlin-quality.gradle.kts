import conventions.KotlinFileBudget
import conventions.KotlinFileLengthTask
import conventions.enforceKotlinRules

plugins {
    id("com.diffplug.spotless")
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

enforceKotlinRules(repositoryRoot, module = project.path.removePrefix(":").replace(':', '/'))

val checkMainKotlinFileLength = tasks.register<KotlinFileLengthTask>("checkMainKotlinFileLength") {
        group = "verification"
        description = "Rejects production Kotlin files larger than the structural reading budget."
        sourceFiles.from(fileTree("src/main") { include("**/*.kt") })
        maximumLines = KotlinFileBudget.PRODUCTION.maximumLines
        baselineFile.set(repositoryRoot.file("config/kotlin/file-length-baseline.tsv"))
    }

val checkTestKotlinFileLength = tasks.register<KotlinFileLengthTask>("checkTestKotlinFileLength") {
        group = "verification"
        description = "Rejects test Kotlin files larger than the test reading budget."
        sourceFiles.from(fileTree("src/test") { include("**/*.kt") })
        maximumLines = KotlinFileBudget.TEST.maximumLines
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
