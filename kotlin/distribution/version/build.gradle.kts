plugins {
    id("kast.kotlin-library")
    id("kast.role.contract")
}

group = "${providers.gradleProperty("GROUP").get()}.distribution"

base {
    archivesName.set("distribution-version")
}

val generateVersion =
    tasks.register<Copy>("generateManagementVersion") {
        from("src/main/templates/ManagementVersion.kt.in")
        into(
            layout.buildDirectory.dir(
                "generated/sources/management-version/kotlin/io/github/amichne/kast/distribution/version"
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
