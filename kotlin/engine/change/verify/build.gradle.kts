plugins {
    id("kast.kotlin-library")
    id("kast.role.service")
}

group = "${providers.gradleProperty("GROUP").get()}.change"

base {
    archivesName.set("change-verify")
}

dependencies {
    implementation(project(":change:contract"))
    implementation(project(":change:mutation"))
    implementation(project(":evidence:contract"))
    implementation(project(":diagnostic:contract"))
    implementation(project(":relation:contract"))
    implementation(project(":workspace:contract"))

    testImplementation(testFixtures(project(":evidence:read")))
    testImplementation(testFixtures(project(":workspace:contract")))
}
