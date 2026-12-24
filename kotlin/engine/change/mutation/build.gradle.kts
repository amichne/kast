plugins {
    `java-test-fixtures`
    id("kast.kotlin-serialization")
    id("kast.role.contract")
}

group = "${providers.gradleProperty("GROUP").get()}.change"

base {
    archivesName.set("change-mutation")
}

dependencies {
    api(project(":change:contract"))
    api(project(":evidence:contract"))
    implementation(libs.serialization.json)
    testFixturesImplementation(project(":change:plan"))
    testFixturesImplementation(testFixtures(project(":evidence:read")))
    testFixturesImplementation(testFixtures(project(":workspace:contract")))
    testImplementation(testFixtures(project(":evidence:read")))
    testImplementation(testFixtures(project(":workspace:contract")))
}
