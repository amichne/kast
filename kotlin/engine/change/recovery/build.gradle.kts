plugins {
    id("kast.kotlin-library")
    id("kast.role.service")
}

group = "${providers.gradleProperty("GROUP").get()}.change"

base {
    archivesName.set("change-recovery")
}

dependencies {
    testImplementation(testFixtures(project(":change:mutation")))
    implementation(project(":change:contract"))
    implementation(project(":change:mutation"))
    implementation(project(":evidence:contract"))
}
