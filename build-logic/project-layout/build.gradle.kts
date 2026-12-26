plugins {
    `kotlin-dsl`
    id("kast.build-logic-rules")
}

// Settings must not put the project's Kotlin Gradle plugin on its parent classpath.
gradlePlugin {
    plugins.create("projectLayout") {
        id = "kast.project-layout"
        implementationClass = "support.architecture.layout.KastProjectLayout"
    }
}

dependencies {
    testImplementation(gradleTestKit())
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test { useJUnitPlatform() }
