rootProject.name = "android-shapes"

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

include("app", "data", "model", "search:api", "shared", "topic:api")
