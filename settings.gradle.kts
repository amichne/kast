// A repository that answers 429 or 5xx ends resolution, and Gradle never asks the next one. So Maven
// Central comes last, behind its mirror. The portal serves its own plugin markers, and the recorded
// checksums are those, but it redirects other artifacts to Central. So it leads only for markers.
pluginManagement {
    repositories {
        gradlePluginPortal { content { includeModuleByRegex(".*", ".*\\.gradle\\.plugin") } }
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        gradlePluginPortal()
        mavenCentral()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
    id("com.gradle.develocity") version "4.6.1"
    id("com.github.burrunan.s3-build-cache") version "1.9.5"
}

// The remote build cache is a Cloudflare R2 bucket, reached through the S3 API. The GitHub Actions
// cache cannot share entries between a pull request and its merge-queue draft, because GitHub keeps
// sibling branches apart. In CI every branch reads and writes this bucket, so a queue run reuses the
// pull request run's entries. A build without the endpoint and both keys uses the local cache only.
val remoteBuildCacheEndpoint = providers.environmentVariable("S3_BUILD_CACHE_ENDPOINT").orNull
val remoteBuildCacheKeys = listOf("S3_BUILD_CACHE_ACCESS_KEY_ID", "S3_BUILD_CACHE_SECRET_KEY")
    .all { !providers.environmentVariable(it).orNull.isNullOrBlank() }
if (!remoteBuildCacheEndpoint.isNullOrBlank() && remoteBuildCacheKeys) {
    buildCache {
        remote<com.github.burrunan.s3cache.AwsS3BuildCache> {
            region = "auto"
            bucket = "kast-gradle-cache"
            endpoint = remoteBuildCacheEndpoint
            forcePathStyle = true
            // R2 has one storage class; the plugin's default reduced-redundancy class is an S3 extension.
            isReducedRedundancy = false
            isPush = providers.environmentVariable("GITHUB_ACTIONS").orNull == "true"
        }
    }
    logger.lifecycle("build-cache: remote R2 cache enabled")
}

val semanticFixturesEnabled = providers.environmentVariable("KAST_SEMANTIC_FIXTURES").map { value ->
    when (value) {
        "true" -> true
        "false" -> false
        else -> error("KAST_SEMANTIC_FIXTURES must be true or false")
    }
}.getOrElse(false)
if (!semanticFixturesEnabled) {
    val excludedFixtures = file("config/ci/semantic-fixture-tasks.txt").readLines()
    require(excludedFixtures.isNotEmpty() && excludedFixtures.all { it.matches(Regex(":[A-Za-z][A-Za-z0-9:]*")) } &&
        excludedFixtures.distinct().size == excludedFixtures.size) { "Invalid semantic fixture task inventory" }
    gradle.startParameter.setExcludedTaskNames(gradle.startParameter.excludedTaskNames + excludedFixtures)
    logger.lifecycle("semantic-fixtures: SKIPPED; set KAST_SEMANTIC_FIXTURES=true to enable")
} else {
    logger.lifecycle("semantic-fixtures: ENABLED")
}

// Agreement to the scans.gradle.com terms decides publication: an agreeing build publishes every
// invocation (`--no-scan` skips one), and any other build publishes only on `--scan`.
// GitHub Actions agrees for the repository; elsewhere, `kastBuildScanTerms=yes` is a personal opt-in.
enum class BuildScanTerms(val answer: String) { AGREED("yes"), NOT_AGREED("no") }

val buildScanTerms = providers.gradleProperty("kastBuildScanTerms").map { value ->
    when (value) {
        "yes" -> BuildScanTerms.AGREED
        "no" -> BuildScanTerms.NOT_AGREED
        else -> error("kastBuildScanTerms must be yes or no")
    }
}.orElse(providers.environmentVariable("GITHUB_ACTIONS").map { value ->
    when (value) {
        "true" -> BuildScanTerms.AGREED
        else -> error("GITHUB_ACTIONS must be true when set")
    }
}).getOrElse(BuildScanTerms.NOT_AGREED)

develocity {
    buildScan {
        // A block-local value, so the deferred condition captures no script state.
        val publishesEveryBuild = when (buildScanTerms) {
            BuildScanTerms.AGREED -> true
            BuildScanTerms.NOT_AGREED -> false
        }
        publishing.onlyIf { publishesEveryBuild }
        termsOfUseUrl.set("https://gradle.com/help/legal-terms-of-use")
        termsOfUseAgree.set(buildScanTerms.answer)
        uploadInBackground.set(false)
        obfuscation {
            username { "redacted" }
            hostname { "redacted" }
            ipAddresses { emptyList() }
        }
        if (publishesEveryBuild || gradle.startParameter.isBuildScan) {
            tag(if (providers.environmentVariable("GITHUB_ACTIONS").isPresent) "CI" else "local")
            value("sourceRevision", providers.gradleProperty("kastSourceRevision").orElse(providers.exec {
                commandLine("git", "rev-parse", "HEAD")
                workingDir(settingsDir)
            }.standardOutput.asText.map(String::trim)).get())
            listOf("GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT", "GITHUB_JOB", "GITHUB_SHA").forEach { key ->
                providers.environmentVariable(key).orNull?.let { value(key, it) }
            }
            val actionsRun = providers.environmentVariable("GITHUB_SERVER_URL")
                .zip(providers.environmentVariable("GITHUB_REPOSITORY")) { server, repository -> "$server/$repository" }
                .zip(providers.environmentVariable("GITHUB_RUN_ID")) { repository, run -> "$repository/actions/runs/$run" }
            actionsRun.orNull?.let { link("GitHub Actions run", it) }
        }
    }
}

rootProject.name = "kast"

includeBuild("build-logic")

dependencyResolutionManagement {

    repositories {

        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        maven("https://repo.gradle.org/gradle/libs-releases")
        maven("https://packages.jetbrains.team/maven/p/ij/intellij-dependencies")
        maven("https://www.jetbrains.com/intellij-repository/releases")
        mavenCentral()

    }
}

val cleanSlateProjects = listOf(
    ":kernel",
    ":distribution:contract",
    ":distribution:cli",
    ":distribution:managed",
    ":distribution:output",
    ":protocol:contract",
    ":protocol:registry",
    ":protocol:wire",
    ":workspace:contract",
    ":workspace:intellij-read",
    ":symbol:contract",
    ":symbol:service",
    ":symbol:intellij",
    ":source:contract",
    ":source:service",
    ":source:intellij",
    ":relation:contract",
    ":relation:service",
    ":relation:intellij",
    ":traversal:contract",
    ":traversal:service",
    ":query:contract",
    ":query:service",
    ":query:protocol",
    ":diagnostic:contract",
    ":diagnostic:service",
    ":diagnostic:intellij",
    ":change:contract",
    ":change:plan",
    ":change:protocol",
    ":change:apply",
    ":change:verify",
    ":change:recovery",
    ":change:intellij",
    ":evidence:contract",
    ":evidence:sqlite",
    ":runtime:hosted",
    ":app-server",
    ":cli",
)

include(*cleanSlateProjects.toTypedArray())

run {
    val sourceGroup = providers.gradleProperty("GROUP").get()
    val gitDescribeVersion: Provider<String> = providers.exec {
        commandLine("git", "describe", "--tags", "--match", "v*", "--long", "--always")
        workingDir(settingsDir)
        isIgnoreExitValue = true
    }.standardOutput.asText.map { raw ->
        val trimmed = raw.trim()
        val regex = Regex("""^v?(\d+\.\d+\.\d+)-(\d+)-g([0-9a-f]+)$""")
        regex.matchEntire(trimmed)?.let { m ->
            val base = m.groupValues[1]
            val distance = m.groupValues[2].toInt()
            val sha = m.groupValues[3]
            if (distance == 0) base else "$base-${m.groupValues[2]}-g$sha"
        } ?: trimmed.removePrefix("v").ifEmpty { "0.0.0-unknown" }
    }
    val sourceVersion = providers.gradleProperty("version")
        .orElse(providers.gradleProperty("VERSION"))
        .orElse(gitDescribeVersion)
        .get()


    val controlIdentity = providers.gradleProperty("controlVersion").getOrElse(sourceVersion)
    val hostIdentity = providers.gradleProperty("hostedPluginVersion").getOrElse(sourceVersion)
    gradle.lifecycle.beforeProject {
        group = sourceGroup
        version = when (path) {
            ":cli", ":app-server", ":distribution:cli" -> controlIdentity
            ":runtime:hosted" -> hostIdentity
            else -> sourceVersion
        }
    }
}
