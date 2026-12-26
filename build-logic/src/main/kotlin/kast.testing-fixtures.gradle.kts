plugins {
    id("kast.kotlin-library")
}

private val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")

dependencies {
    configurations.api(catalog.findLibrary("coroutines-core").get())
    configurations.api(catalog.findLibrary("serialization-json").get())
}
