plugins {
    `java-test-fixtures`
    id("kast.kotlin-serialization")
    id("kast.role.contract")
}

group = "${providers.gradleProperty("GROUP").get()}.evidence"

base {
    archivesName.set("evidence-read")
}

dependencies {
    api(project(":kernel"))
    testFixturesImplementation(libs.serialization.json)
}
