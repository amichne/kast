plugins {
    id("kast.kotlin-library")
    id("kast.role.filesystem-write")
}

group = "${providers.gradleProperty("GROUP").get()}.platform"

base {
    archivesName.set("platform-filesystem")
}

dependencies {
    implementation(project(":distribution:contract"))
}
