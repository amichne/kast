rootProject.name = "project-shapes"

dependencyResolutionManagement { repositories { mavenCentral() } }

include("core", "languages", "lombok", "plugins", "shared")

includeBuild("tools")
includeBuild(".")
