plugins {
    id("kast.kotlin-serialization")
    id("kast.role.headless-launch")
}

group = "${providers.gradleProperty("GROUP").get()}.headless"

base {
    archivesName.set("headless-launch")
}

dependencies {
    implementation(project(":distribution:contract"))
    implementation(project(":distribution:managed"))
    implementation(project(":platform:filesystem"))
    testImplementation(testFixtures(project(":distribution:managed")))
}
