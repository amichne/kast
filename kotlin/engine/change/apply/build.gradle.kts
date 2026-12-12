plugins {
    id("kast.kotlin-library")
    id("kast.role.service")
}

group = "${providers.gradleProperty("GROUP").get()}.change"

base {
    archivesName.set("change-apply")
}

dependencies {
    implementation(libs.serialization.json)
    implementation(project(":change:contract"))
    implementation(project(":change:mutation"))
    implementation(project(":change:recovery"))
    implementation(project(":evidence:contract"))
    testImplementation(testFixtures(project(":change:mutation")))
    testImplementation(testFixtures(project(":workspace:contract")))
    testImplementation("org.jetbrains.kotlin:kotlin-compiler-embeddable:${libs.versions.kotlin.get()}")
    testImplementation(testFixtures(project(":evidence:read")))
}
