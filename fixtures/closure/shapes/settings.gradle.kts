rootProject.name = "project-shapes"

dependencyResolutionManagement { repositories { mavenCentral() } }

include("core", "languages", "lombok", "plugins", "shared", "targets")

includeBuild("tools")
includeBuild(".")
