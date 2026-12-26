rootProject.name = "kotlin-rules"

// The root settings explain this order: the mirror ahead of everything, Maven Central last.
pluginManagement {
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        gradlePluginPortal()
        mavenCentral()
    }

    versionCatalogs { create("libs") { from(files("../../gradle/libs.versions.toml")) } }
}
