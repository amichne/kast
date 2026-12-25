rootProject.name = "project-shapes"

dependencyResolutionManagement { repositories { mavenCentral() } }

include("core", "lombok", "plugins", "shared")

includeBuild("tools")
includeBuild(".")
