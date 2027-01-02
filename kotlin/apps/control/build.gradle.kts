import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.testing.Test
import support.ControlLibraryLayout
import support.copyControlLibraries
import support.notices.RenderThirdPartyNoticesTask
import support.notices.shippedLibraries

plugins {
    id("kast.runtime-serialization-app")
    id("kast.role.cli")
}

val repositoryRoot = project.isolated.rootProject.projectDirectory
val jqEngineMetadata =
    tasks.register<WriteProperties>("jqEngineMetadata") {
        destinationFile.set(layout.buildDirectory.file("generated/jq/jq-engine.properties"))
        property("version", libs.versions.jackson.jq.get())
    }

tasks.named<ProcessResources>("processResources") {
    from(jqEngineMetadata)
}

val toolResultSchemaDirectory = layout.buildDirectory.dir("generated/tool-result-schemas")
val toolResultSchemas =
    tasks.register<support.tasks.WriteJavaProcessOutputTask>("generateToolResultSchemas") {
        group = "build"
        // The generator consumes compiled owners and ordinary resources, never its own generated output.
        classpath.from(sourceSets.main.get().output.classesDirs)
        classpath.from(tasks.named<ProcessResources>("processResources").map { it.destinationDir })
        classpath.from(configurations.runtimeClasspath)
        mainClass.set("io.github.amichne.kast.cli.rpc.ToolResultSchemas")
        outputFile.set(layout.buildDirectory.file("generated/tool-result-schema-archive/tool-result-schemas.zip"))
    }
val toolResultSchemaResources =
    tasks.register<Sync>("unpackToolResultSchemas") {
        from(zipTree(toolResultSchemas.flatMap { it.outputFile }))
        into(toolResultSchemaDirectory)
    }

sourceSets.main {
    output.dir(mapOf("builtBy" to toolResultSchemaResources), toolResultSchemaDirectory)
}

application {
    applicationName = "kast"
    mainClass = "io.github.amichne.kast.cli.KastCliMainKt"
}

dependencies {
    implementation(platform(libs.jackson2.bom))
    implementation(libs.jackson.jq)
    testImplementation(libs.ktor.client.cio)
    testImplementation(libs.ktor.client.websockets)
    implementation(project(":distribution:cli"))
    implementation(project(":distribution:output"))
    implementation(project(":distribution:version"))
    testImplementation(testFixtures(project(":coordinator")))
    testImplementation(testFixtures(project(":distribution:managed")))
    testImplementation(testFixtures(project(":protocol:wire")))
    testImplementation(project(":query:protocol"))
    testImplementation(testFixtures(project(":query:protocol")))
    implementation(libs.json.schema.validator)
    // Preserve the version previously selected by the coordinator's direct Ktor dependency.
    constraints {
        implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    }
    implementation(project(":coordinator"))
    implementation(libs.coroutines.core)
    implementation(libs.logback.classic)
    implementation(project(":distribution:contract"))
    implementation(project(":distribution:managed"))
    implementation(project(":platform:process"))
    implementation(project(":kernel"))
    implementation(project(":protocol:contract"))
    implementation(project(":protocol:registry"))
    implementation(project(":protocol:wire"))
    testImplementation(testFixtures(project(":evidence:read")))
}

tasks.named<Test>("test") {
    // PublicJqLibraryTest runs the shipped rejection guard with the embedded jq engine.
    // PublicSkillCommandDriftTest parses every command that the bundled guidance teaches.
    // DeclaredEffectSetSchemasTest compares the published schemas with their serializers.
    inputs
        .files(
            File(repositoryRoot.asFile, "agent-tools/skills/kast/scripts/kast-recipe"),
            File(repositoryRoot.asFile, "agent-tools/skills/kast/SKILL.md"),
            File(repositoryRoot.asFile, "agent-tools/skills/kast/recipes.md"),
            File(repositoryRoot.asFile, "agent-tools/skills/kast/public-cli.md"),
            File(repositoryRoot.asFile, "docs/public/answers.mdx"),
            File(repositoryRoot.asFile, "docs/public/commands.mdx"),
            File(repositoryRoot.asFile, "docs/public/evidence.mdx"),
            File(repositoryRoot.asFile, "docs/public/fix-problems.mdx"),
            File(repositoryRoot.asFile, "docs/public/index.mdx"),
            File(repositoryRoot.asFile, "docs/public/schemas/declared-effect-set.schema.json"),
            File(repositoryRoot.asFile, "docs/public/schemas/declared-effect-manifest.schema.json"),
        )
        .withPathSensitivity(PathSensitivity.RELATIVE)
    useJUnitPlatform {
        excludeTags("native")
        excludeTags("public-launcher")
    }
}

val udsTest =
    tasks.register<Test>("udsTest") {
        description = "Runs native UDS CLI boundary tests on the JVM."
        group = "verification"
        testClassesDirs = sourceSets.test.get().output.classesDirs
        classpath = sourceSets.test.get().runtimeClasspath
        useJUnitPlatform {
            includeTags("native")
        }
    }

tasks.named("check") {
    dependsOn(udsTest)
}

// Product integration consumes test outputs without introducing a production module dependency.
val publicLauncherTestOutputs = sourceSets.test.get()

configurations.consumable("publicLauncherTestClassesElements") {
    outgoing.artifacts(provider { publicLauncherTestOutputs.output.classesDirs.files.toList() }) {
        builtBy(publicLauncherTestOutputs.output.classesDirs)
    }
}

configurations.consumable("publicLauncherTestRuntimeElements") {
    outgoing.artifacts(provider { publicLauncherTestOutputs.runtimeClasspath.files.toList() }) {
        builtBy(publicLauncherTestOutputs.runtimeClasspath)
    }
}

val daemonStartScripts =
    tasks.register<CreateStartScripts>("daemonStartScripts") {
        applicationName = "kast-daemon"
        optsEnvironmentVar = "KAST_OPTS"
        executableDir = "share/kast/libexec"
        mainClass = "io.github.amichne.kast.cli.KastDaemonMain"
        outputDir = layout.buildDirectory.dir("daemon-scripts").get().asFile
        classpath = tasks.named<CreateStartScripts>("startScripts").get().classpath
        dependsOn(tasks.named("jar"))
    }

val serviceStartScripts =
    tasks.register<CreateStartScripts>("serviceStartScripts") {
        applicationName = "kast-service"
        optsEnvironmentVar = "KAST_OPTS"
        executableDir = "share/kast/libexec"
        mainClass = "io.github.amichne.kast.cli.KastServiceMain"
        outputDir = layout.buildDirectory.dir("service-scripts").get().asFile
        classpath = tasks.named<CreateStartScripts>("startScripts").get().classpath
        dependsOn(tasks.named("jar"))
    }

distributions.main {
    contents {
        from(serviceStartScripts) {
            into("share/kast/libexec")
            exclude("*.bat")
            filePermissions { unix("755") }
        }
        from(daemonStartScripts) {
            into("share/kast/libexec")
            exclude("*.bat")
            filePermissions { unix("755") }
        }
    }
}

// Final pure projection assembles declarations with values from protocol and coordinator owners.
tasks.register<support.tasks.WriteJavaProcessOutputTask>("generateConfigurationCatalogue") {
    group = "build"
    description = "Generates the installed configuration schema from typed owner declarations."
    dependsOn(tasks.named("classes"))
    classpath.from(sourceSets.main.get().runtimeClasspath)
    mainClass.set("io.github.amichne.kast.cli.InstalledConfigurationSchema")
    outputFile.set(layout.buildDirectory.file("generated/configuration/configuration-schema.json"))
}

// Published declared effect set schemas; `mise run generated --write declared-effect-schemas` refreshes the copies.
val declaredEffectSetSchemaTasks =
    listOf("SET" to "declared-effect-set.schema.json", "MANIFEST" to "declared-effect-manifest.schema.json").map {
        (schema, file) ->
        tasks.register<support.tasks.WriteJavaProcessOutputTask>(
            "generateCallbackEffect${schema.lowercase().replaceFirstChar(Char::uppercase)}Schema"
        ) {
            group = "build"
            description = "Writes the published $file from the declared effect set serializers."
            dependsOn(tasks.named("classes"))
            classpath.from(sourceSets.main.get().runtimeClasspath)
            mainClass.set("io.github.amichne.kast.cli.effects.DeclaredEffectSetSchemas")
            arguments.set(listOf(schema))
            outputFile.set(repositoryRoot.file("docs/public/schemas/$file"))
        }
    }

tasks.register("generateDeclaredEffectSetSchemas") {
    group = "build"
    description = "Writes both published declared effect set schemas."
    dependsOn(declaredEffectSetSchemaTasks)
}

// The Control JVM entry's libraries. The catalog lists them in this order, relative to the installation.
val controlLibraries =
    tasks.named<Jar>("jar").flatMap { jar ->
        jar.archiveFile.zip(configurations.runtimeClasspath.flatMap { it.elements }) { entry, runtime ->
            listOf(entry.asFile) + runtime.map { it.asFile }
        }
    }

// Control executable metadata, projected by the public shell owner. Never starts a coordinator.
val generateFrontendCatalog =
    tasks.register<support.tasks.WriteJavaProcessOutputTask>("generateFrontendCatalog") {
        group = "build"
        dependsOn(tasks.named("classes"))
        classpath.from(sourceSets.main.get().runtimeClasspath)
        mainClass.set("io.github.amichne.kast.cli.publicshell.PublicFrontendCatalog")
        arguments.set(controlLibraries.map { files -> files.map { "lib/${it.name}" } })
        outputFile.set(layout.buildDirectory.file("generated/frontend/frontend.json"))
    }

// The Go types of each JSON file that Go and the JVM share. The Go gate rejects a checked-in copy that differs, and
// `mise run generated --write go-contracts` refreshes it.
val generateGoContracts =
    tasks.register<support.tasks.WriteJavaProcessOutputTask>("generateGoContracts") {
        group = "build"
        description = "Projects the Go types of the shared JSON files from their Kotlin serializers."
        dependsOn(tasks.named("classes"))
        classpath.from(sourceSets.main.get().runtimeClasspath)
        mainClass.set("io.github.amichne.kast.cli.wire.GoContracts")
        outputFile.set(layout.buildDirectory.file("generated/go/contracts.go"))
    }

tasks.register<Copy>("writeGoContracts") {
    group = "build"
    description = "Refreshes the checked-in Go types of the shared JSON files."
    from(generateGoContracts)
    into(repositoryRoot.dir("control-go/internal/wire"))
}

configurations.consumable("goContractElements") {
    outgoing.artifact(generateGoContracts.flatMap { it.outputFile })
}

val assembleControlLibraries =
    tasks.register<Sync>("assembleControlLibraries") {
        group = "build"
        description = "Assembles the Control JVM entry's libraries for the installation's lib directory."
        into(layout.buildDirectory.dir("control-libraries"))
        copyControlLibraries(files(tasks.named("jar"), configurations.runtimeClasspath), ControlLibraryLayout.LIBRARIES)
    }

configurations.consumable("controlLibraryElements") {
    outgoing.artifact(assembleControlLibraries.map { it.destinationDir })
}

val renderThirdPartyNotices =
    tasks.register<RenderThirdPartyNoticesTask>("renderThirdPartyNotices") {
        group = "distribution"
        description = "Writes the license terms of the libraries in the Control installation."
        libraries.set(configurations.runtimeClasspath.get().incoming.artifacts.shippedLibraries())
        declaration.set(repositoryRoot.file("config/third-party-notices/control.json"))
        textDirectory.set(repositoryRoot.dir("config/third-party-notices"))
        outputFile.set(layout.buildDirectory.file("third-party-notices/THIRD_PARTY_NOTICES.txt"))
    }

configurations.consumable("thirdPartyNoticesElements") {
    outgoing.artifact(renderThirdPartyNotices.flatMap { it.outputFile })
}

configurations.consumable("configurationCatalogueElements") {
    outgoing.artifact(
        tasks.named<support.tasks.WriteJavaProcessOutputTask>("generateConfigurationCatalogue").flatMap {
            it.outputFile
        }
    )
}

configurations.consumable("frontendCatalogElements") {
    outgoing.artifact(generateFrontendCatalog.flatMap { it.outputFile })
}

configurations.consumable("cliInstallationElements") {
    outgoing.artifact(tasks.named<Sync>("installDist").map { it.destinationDir })
}

val assembleControlLayout =
    tasks.register<Sync>("assembleControlLayout") {
        into(layout.buildDirectory.dir("control-layout"))
        from("src/main/control-launchers") { filePermissions { unix("755") } }
        from("jvm-control-v1") { into("share/kast") }
    }

configurations.consumable("controlLayoutElements") {
    outgoing.artifact(assembleControlLayout.map { it.destinationDir })
}
