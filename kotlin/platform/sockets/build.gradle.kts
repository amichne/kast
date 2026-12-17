plugins {
    id("kast.kotlin-library")
    id("kast.role.sockets")
}

group = "${providers.gradleProperty("GROUP").get()}.platform"

base {
    archivesName.set("platform-sockets")
}

dependencies {
    implementation(project(":kernel"))
}
