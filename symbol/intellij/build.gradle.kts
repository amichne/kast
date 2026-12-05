import org.gradle.api.artifacts.VersionCatalogsExtension
import support.tasks.nativefixtures.NativeFixtureJvmArguments
import support.tasks.nativefixtures.SharedNativeFixtureIdea

plugins {
    id("kast.kotlin-library")
    id("kast.role.intellij-read")
}

group = "${providers.gradleProperty("GROUP").get()}.symbol"

base {
    archivesName.set("symbol-intellij")
}

private val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")
private val ideaPlatformBuild = catalog.findVersion("idea-platform-build").get().requiredVersion

val symbolIdeaDistribution =
    configurations.create("symbolIdeaDistribution") {
        isCanBeConsumed = false
        isCanBeResolved = true
    }

private val kotlinPluginLibs: FileCollection = ideaLibraries(symbolIdeaDistribution, IdeaLibraryFamily.KOTLIN)

private val javaPluginLibs: FileCollection = ideaLibraries(symbolIdeaDistribution, IdeaLibraryFamily.JAVA)

dependencies {
    implementation(project(":symbol:contract"))
    implementation(project(":workspace:contract"))
    implementation(project(":workspace:intellij-read"))

    symbolIdeaDistribution("com.jetbrains.intellij.idea:ideaIC:$ideaPlatformBuild@zip") {
        isTransitive = false
    }

    compileOnly("com.jetbrains.intellij.platform:core:$ideaPlatformBuild")
    compileOnly("com.jetbrains.intellij.platform:core-impl:$ideaPlatformBuild")
    compileOnly("com.jetbrains.intellij.platform:analysis:$ideaPlatformBuild")
    compileOnly("com.jetbrains.intellij.platform:indexing:$ideaPlatformBuild")
    compileOnly("com.jetbrains.intellij.platform:lang:$ideaPlatformBuild")
    compileOnly("com.jetbrains.intellij.platform:lang-impl:$ideaPlatformBuild")
    compileOnly("com.jetbrains.intellij.platform:project-model:$ideaPlatformBuild")
    compileOnly("com.jetbrains.intellij.platform:util:$ideaPlatformBuild")
    compileOnly("com.jetbrains.intellij.platform:util-class-loader:$ideaPlatformBuild")
    compileOnly("com.jetbrains.intellij.platform:util-text-matching:$ideaPlatformBuild")
    compileOnly(kotlinPluginLibs)
    compileOnly(javaPluginLibs)

    testImplementation("com.jetbrains.intellij.platform:core:$ideaPlatformBuild")
    testImplementation("com.jetbrains.intellij.platform:boot:$ideaPlatformBuild")
    testImplementation("com.jetbrains.intellij.platform:util-class-loader:$ideaPlatformBuild")
    testImplementation("com.jetbrains.intellij.platform:core-impl:$ideaPlatformBuild")
    testImplementation("com.jetbrains.intellij.platform:syntax-psi:$ideaPlatformBuild")
    testImplementation("com.jetbrains.intellij.platform:analysis:$ideaPlatformBuild")
    testImplementation("com.jetbrains.intellij.platform:indexing:$ideaPlatformBuild")
    testImplementation("com.jetbrains.intellij.platform:lang:$ideaPlatformBuild")
    testImplementation("com.jetbrains.intellij.platform:lang-impl:$ideaPlatformBuild")
    testImplementation("com.jetbrains.intellij.platform:project-model:$ideaPlatformBuild")
    testImplementation("com.jetbrains.intellij.platform:util:$ideaPlatformBuild")
    testImplementation("com.jetbrains.intellij.platform:util-text-matching:$ideaPlatformBuild")
    testImplementation(javaPluginLibs)
    testImplementation(kotlinPluginLibs)
    testRuntimeOnly(catalog.findLibrary("idea-kotlin-compiler-fe10").get()) { isTransitive = false }
}

// Indexed Platform fixtures own a separate process and task; parser/pure tests stay fast.
val nativeTest = sourceSets.create("nativeTest")

configurations[nativeTest.implementationConfigurationName].extendsFrom(configurations.implementation.get())

nativeTest.compileClasspath += sourceSets.main.get().output

nativeTest.runtimeClasspath += sourceSets.main.get().output

kotlin.target.compilations.getByName("nativeTest").associateWith(kotlin.target.compilations.getByName("main"))

val nativeFixtureIdea = SharedNativeFixtureIdea.select(project, ideaPlatformBuild)
val nativeIdeaHome = nativeFixtureIdea.home
val nativeIdeaLibraries =
    nativeFixtureIdea.jars(
        includes =
            listOf(
                "lib/**/*.jar",
                "plugins/java/lib/**/*.jar",
                "plugins/platform-structuralSearch-plugin/lib/**/*.jar",
                "plugins/platform-structureView-plugin/lib/**/*.jar",
                "plugins/platform-testRunner-plugin/lib/**/*.jar",
                "plugins/platform-todo-plugin/lib/**/*.jar",
                "plugins/xml-plugin/lib/**/*.jar",
                "plugins/Kotlin/lib/**/*.jar",
                "plugins/toml/lib/**/*.jar",
            ),
        excludes = listOf("plugins/Kotlin/lib/jps/**", "plugins/Kotlin/lib/kotlinc/**"),
    )

dependencies {
    add(nativeTest.implementationConfigurationName, nativeIdeaLibraries)
    add(nativeTest.implementationConfigurationName, "com.jetbrains.intellij.platform:test-framework:$ideaPlatformBuild")
    add(
        nativeTest.implementationConfigurationName,
        "com.jetbrains.intellij.java:java-test-framework:$ideaPlatformBuild",
    )
    add(
        nativeTest.implementationConfigurationName,
        "com.jetbrains.intellij.kotlin:kotlin-base-test-framework:$ideaPlatformBuild",
    )
    add(
        nativeTest.runtimeOnlyConfigurationName,
        "org.junit.vintage:junit-vintage-engine:${catalog.findVersion("junit").get().requiredVersion}",
    )
}

fun registerSymbolNativeFixtures(taskName: String, selectedClasses: List<String>) =
    tasks.register<Test>(taskName) {
        description = "Runs headless indexed Kotlin fixtures in the pinned IntelliJ Platform."
        group = "verification"
        testClassesDirs = nativeTest.output.classesDirs
        classpath = nativeTest.runtimeClasspath
        dependsOn("detektNativeTest")
        dependsOn(nativeFixtureIdea.contents)
        if (selectedClasses.isNotEmpty()) {
            dependsOn(":verifyKotlinSemanticInputs")
            filter { selectedClasses.forEach(::includeTestsMatching) }
        }
        maxParallelForks = 1
        jvmArgumentProviders.add(
            objects.newInstance<NativeFixtureJvmArguments>().apply {
                productInfo.set(nativeIdeaHome.map { it.file("product-info.json") })
                pinnedBuild.set(ideaPlatformBuild)
                osName.set(providers.systemProperty("os.name"))
            }
        )
        systemProperty("java.awt.headless", "true")
        systemProperty("idea.home.path", nativeIdeaHome.get().asFile.absolutePath)
        // Each suite owns its IDE directories; the configuration cache may run suites of one project together.
        val ideaRoot = layout.buildDirectory.dir("native-test/$taskName").get().asFile
        systemProperty("idea.config.path", ideaRoot.resolve("config").absolutePath)
        systemProperty("idea.system.path", ideaRoot.resolve("system").absolutePath)
        systemProperty("idea.log.path", ideaRoot.resolve("log").absolutePath)
        systemProperty("idea.plugins.path", nativeIdeaHome.get().dir("plugins").asFile.absolutePath)
        systemProperty("idea.load.plugins.id", "com.intellij.java,org.jetbrains.kotlin,org.toml.lang")
        systemProperty("idea.is.unit.test", "true")
        systemProperty("idea.force.use.core.classloader", "true")
        systemProperty("kotlin.plugin.mode", "K2")
    }

val nativeFixtureTest = registerSymbolNativeFixtures("nativeFixtureTest", emptyList())

tasks.named("check") { dependsOn(nativeFixtureTest) }

// This module owns a reviewed fixture carrier; report a changed carrier in the module loop, not in ship.
tasks.named("scopedCheck") { dependsOn(nativeFixtureTest, ":verifyKotlinSemanticInputs") }

registerSymbolNativeFixtures("semanticCoverageFixtureTest", listOf("*LocalDeclarationOwnerNativeTest"))
