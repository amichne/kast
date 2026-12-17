plugins {
    `java-test-fixtures`
    id("kast.kotlin-serialization")
    id("kast.role.filesystem-write")
}

group = "${providers.gradleProperty("GROUP").get()}.distribution"

base {
    archivesName.set("distribution-managed")
}

dependencies {
    implementation(project(":distribution:contract"))
    testFixturesImplementation(libs.serialization.json)
}

tasks.named<Test>("test") {
    // Recorded-line readers must admit the platform build of the pinned acceptance baseline.
    inputs
        .file(layout.projectDirectory.file("../../../config/ci/acceptance-baseline.json"))
        .withPropertyName("acceptanceBaseline")
        .withPathSensitivity(PathSensitivity.NONE)
}
