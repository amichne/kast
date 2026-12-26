plugins {
    id("kast.runtime-app")
    kotlin("plugin.serialization")
}

private val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")

dependencies {
    configurations.implementation(catalog.findLibrary("serialization.json").get())
}
