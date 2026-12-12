plugins {
    id("kast.kotlin-library")
    id("kast.role.contract")
}

group = "${providers.gradleProperty("GROUP").get()}.platform"

base {
    archivesName.set("platform-root-syntax")
}

dependencies {
    api(project(":evidence:read"))
}
