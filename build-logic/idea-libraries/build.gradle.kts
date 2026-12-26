plugins {
    `kotlin-dsl`
    id("kast.build-logic-rules")
}

group = "kast.build"

dependencies {
    testImplementation(gradleTestKit())
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test { useJUnitPlatform() }
