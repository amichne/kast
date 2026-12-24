plugins {
    id("kast.kotlin-library")
    id("kast.role.service")
}

group = "${providers.gradleProperty("GROUP").get()}.query"

base {
    archivesName.set("query-service")
}

dependencies {
    implementation(project(":kernel"))
    implementation(project(":query:contract"))
    implementation(project(":relation:contract"))
    implementation(project(":source:contract"))
    implementation(project(":symbol:contract"))
    implementation(project(":traversal:contract"))
    testImplementation(project(":traversal:service"))
    testImplementation(testFixtures(project(":evidence:read")))
    testImplementation(testFixtures(project(":workspace:contract")))
}
