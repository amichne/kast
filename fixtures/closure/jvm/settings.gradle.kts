rootProject.name = "closure-fixture"

dependencyResolutionManagement {
    repositories { mavenCentral() }
}

include("legacy", "retired", "app")
