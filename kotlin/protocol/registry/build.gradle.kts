plugins {
    id("kast.kotlin-library")
    id("kast.role.contract")
}

dependencies {
    api(project(":kernel"))
    api(project(":protocol:contract"))
    testImplementation(testFixtures(project(":evidence:read")))
}
