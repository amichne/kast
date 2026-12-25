rootProject.name = "project-shapes"

dependencyResolutionManagement { repositories { mavenCentral() } }

include("core", "plugins", "shared")

includeBuild("tools")
includeBuild(".")
