plugins {
    id("kast.kotlin-serialization")
    id("kast.role.sqlite")
}

group = "${providers.gradleProperty("GROUP").get()}.evidence"

base {
    archivesName.set("evidence-sqlite")
}

dependencies {
    implementation(project(":change:contract"))
    implementation(project(":change:mutation"))
    implementation(project(":evidence:contract"))
    implementation(project(":relation:contract"))
    implementation(project(":workspace:contract"))
    implementation(project(":symbol:contract"))
    implementation(libs.sqlite.jdbc)
    testImplementation(testFixtures(project(":workspace:contract")))
}
