package support.architecture.layout

import org.gradle.api.Plugin
import org.gradle.api.initialization.ProjectDescriptor
import org.gradle.api.initialization.Settings

/** Apply one mapping, then inspect the final descriptors for late additions and remaps. */
class KastProjectLayout : Plugin<Settings> {
    override fun apply(settings: Settings) {
        val inventory = settings.layout.settingsDirectory.file("gradle/projects.tsv")
        val projects = ProjectInventory.parse(settings.providers.fileContents(inventory).asText.get())
        settings.include(*projects.directories.keys.toTypedArray())
        for ((id, directory) in projects.directories) {
            settings.project(id).projectDir = settings.rootDir.resolve(directory)
        }
        settings.gradle.settingsEvaluated {
            val root = rootDir.canonicalFile
            val modules = projects.modules.mapTo(mutableSetOf()) { module -> module.id }
            val seen = mutableSetOf<String>()
            for (descriptor in rootProject.descendants()) {
                val id = descriptor.path
                val location = descriptor.projectDir.canonicalFile
                val directory = location.relativeTo(root).invariantSeparatorsPath
                ProjectInventory.checkReservedSegments(id, directory)
                require(id in projects.directories && seen.add(id)) { "Unmapped project $id" }
                require(directory == projects.directories.getValue(id)) { "Inventory directory mismatch for $id" }
                if (id in modules) {
                    require(descriptor.buildFileName == "build.gradle.kts" && descriptor.buildFile.isFile) {
                        "Missing build.gradle.kts for $id at $directory"
                    }
                } else {
                    require(!descriptor.buildFile.exists() && !location.resolve("src").exists() &&
                        !location.resolve("build.gradle").exists() && !location.resolve("build.gradle.kts").exists()
                    ) { "Grouping project $id must be free of sources and build scripts" }
                }
            }
            require(seen == projects.directories.keys) { "Missing projects ${projects.directories.keys - seen}" }
        }
    }

    private fun ProjectDescriptor.descendants(): Sequence<ProjectDescriptor> =
        children.asSequence().flatMap { child -> sequenceOf(child) + child.descendants() }
}
