plugins {
    id("kast.kotlin-serialization")
    id("kast.role.contract")
}

dependencies {
    api(project(":kernel"))
    api(project(":evidence:read"))
    implementation(project(":symbol:contract"))
    testImplementation(testFixtures(project(":evidence:read")))
}

tasks.processResources {
    val values =
        mapOf(
            "ideBuild" to libs.versions.idea.platform.build.get(),
            "kotlinPluginBuild" to libs.versions.idea.platform.build.get() + "-IJ",
        )
    inputs.properties(values)
    filesMatching("kast-hosted-platform.properties") { expand(values) }
}
