import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins { id("org.jetbrains.kotlin.jvm") }

// The import runs no task, so a checkout without this directory has no Generated.kt until `generate` runs.
val generate = tasks.register("generate") {
    val template = rootProject.layout.projectDirectory.file("generator/template.txt")
    val output = layout.buildDirectory.dir("generated/fixture")
    inputs.file(template)
    outputs.dir(output)
    doLast {
        output.get().file("demo/Generated.kt").asFile.apply { parentFile.mkdirs() }.writeText(template.asFile.readText())
    }
}
extensions.configure<KotlinJvmProjectExtension> { sourceSets.named("main") { kotlin.srcDir(generate); kotlin.srcDirs(conventionalSources) } }

// The configuration reads a file that no Gradle naming rule covers.
val extraSources = providers.fileContents(layout.projectDirectory.file("extra-sources.txt")).asText.orNull
if (extraSources != null) {
    extensions.configure<KotlinJvmProjectExtension> { sourceSets.named("main") { kotlin.srcDir(extraSources.trim()) } }
}
