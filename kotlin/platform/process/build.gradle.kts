plugins {
    id("kast.kotlin-library")
    id("kast.role.process")
}

group = "${providers.gradleProperty("GROUP").get()}.platform"

base {
    archivesName.set("platform-process")
}

dependencies {
    implementation(project(":distribution:contract"))
    implementation(project(":distribution:managed"))
    implementation(project(":headless:launch"))
    implementation(project(":platform:filesystem"))
    testImplementation(testFixtures(project(":distribution:managed")))
}
