import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.tasks.SourceSetContainer
import support.architecture.ArchitectureObservationParser
import support.architecture.ModuleRoleConvention
import support.architecture.gradle.CollectModuleBuildFacts
import support.architecture.gradle.GeneratedSourceRoots
import support.architecture.gradle.ModuleBuildFacts
import support.architecture.gradle.VerifyRuntimeLibraries

plugins {
    java
}

val modulePath = path
val repositoryDirectory = isolated.rootProject.projectDirectory.asFile.toPath()
val moduleDirectory = repositoryDirectory.relativize(layout.projectDirectory.asFile.toPath()).joinToString("/")
val generatedSources = extensions.create<GeneratedSourceRoots>("kastGeneratedSources")
val moduleSourceSets = extensions.getByType<SourceSetContainer>()

// Only a selected consumer needs the dependency inventory. Ordinary tasks do not realize it.
val collectModuleBuildFacts = tasks.register<CollectModuleBuildFacts>("collectModuleBuildFacts") {
    val edges = configurations.associate { configuration ->
        configuration.name to configuration.dependencies.withType(ProjectDependency::class.java)
            .filter { it.path != modulePath }
            .map { "$modulePath${ArchitectureObservationParser.EDGE_SEPARATOR}${it.path}" }
    }
    val output = layout.buildDirectory.get().asFile.toPath().normalize()
    val generated = generatedSources.verified(output)
    facts.set(ModuleBuildFacts(
        projectPath = modulePath,
        moduleDirectory = moduleDirectory,
        outputRoot = repositoryDirectory.relativize(output).joinToString("/"),
        productionDependencies = edges.filterKeys {
            !it.contains("test", ignoreCase = true) && !it.contains("fixture", ignoreCase = true)
        }.values.flatten().distinct().sorted(),
        verificationDependencies = edges.values.flatten().distinct().sorted(),
        exportedDependencies = edges["api"].orEmpty().distinct().sorted(),
        roleConventions = ModuleRoleConvention.entries.filter { pluginManager.hasPlugin(it.pluginId) }
            .map { "$modulePath${ArchitectureObservationParser.ROLE_SEPARATOR}${it.pluginId}" },
        classDirectoryOwners = moduleSourceSets.filter { it.name == "main" || it.name == "gradleTooling" }
            .flatMap { it.output.classesDirs.files }.map {
                "$modulePath|${repositoryDirectory.relativize(it.toPath()).joinToString("/")}"
            }.sorted(),
        sourceRoots = moduleSourceSets.flatMap { it.allSource.srcDirs }
            .map { it.toPath().normalize() }
            .filter { it !in generated }
            .map { "$modulePath|${repositoryDirectory.relativize(it).joinToString("/")}" }
            .distinct().sorted(),
    ))
    reportFile.set(layout.buildDirectory.file("reports/module-facts/module.json"))
}

configurations.consumable("kastModuleFacts") {
    outgoing.artifact(collectModuleBuildFacts.flatMap { it.reportFile })
}

// Do not resolve production classpaths for graph generation, help or ordinary source compilation.
val verifyRuntimeLibraries = tasks.register<VerifyRuntimeLibraries>("verifyRuntimeLibraries") {
    owner.set(modulePath)
    moduleSourceSets.filter { it.name == "main" || it.name == "gradleTooling" }.forEach { sourceSet ->
        val runtime = configurations.getByName(sourceSet.runtimeClasspathConfigurationName)
        libraries.from(runtime.incoming.artifactView {
            componentFilter { it !is ProjectComponentIdentifier }
        }.files)
    }
    receipt.set(layout.buildDirectory.file("reports/module-facts/runtime.txt"))
}

val productionClasses = configurations.consumable("kastProductionClasses")
val productionSources = configurations.consumable("kastProductionSources")
moduleSourceSets.matching { it.name == "main" || it.name == "gradleTooling" }.configureEach {
    val sourceSet = this
    productionClasses.configure {
        outgoing.artifacts(provider { sourceSet.output.classesDirs.files.toList() }) {
            builtBy(sourceSet.output.classesDirs, verifyRuntimeLibraries)
        }
    }
    productionSources.configure {
        outgoing.artifacts(provider { sourceSet.allSource.sourceDirectories.files.toList() }) {
            builtBy(sourceSet.allSource.sourceDirectories)
        }
    }
}
