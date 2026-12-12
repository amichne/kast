import org.gradle.api.artifacts.VersionCatalogsExtension

plugins {
    `java-test-fixtures`
    id("kast.kotlin-library")
    id("kast.role.contract")
}

group = "${providers.gradleProperty("GROUP").get()}.workspace"

base {
    archivesName.set("workspace-contract")
}

private val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")
private val kotlinVersion = catalog.findVersion("kotlin").get().requiredVersion

dependencies {
    api(project(":kernel"))
    api(project(":evidence:read"))
    testImplementation("org.jetbrains.kotlin:kotlin-compiler-embeddable:$kotlinVersion")
    testImplementation(testFixtures(project(":evidence:read")))
}
