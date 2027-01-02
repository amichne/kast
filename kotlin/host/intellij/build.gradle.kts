import java.security.MessageDigest
import support.consumeProjectOutput
import support.notices.RenderThirdPartyNoticesTask
import support.notices.shippedLibraries
import support.tasks.nativefixtures.DependencyFixtureArguments
import support.tasks.nativefixtures.NativeFixtureJvmArguments
import support.tasks.nativefixtures.NativeFixtureShards
import support.tasks.nativefixtures.SharedNativeFixtureIdea
import support.tasks.nativefixtures.checkSemanticDeclarations
import support.tasks.nativefixtures.publishSemanticReports

plugins {
    id("kast.kotlin-library")
    alias(libs.plugins.kotlin.serialization)
    id("kast.role.ide-host")
}

val repositoryRoot = project.isolated.rootProject.projectDirectory

base { archivesName.set("kast-ide-hosted") }

val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")
val ideBuild = catalog.findVersion("idea-platform-build").get().requiredVersion
val hostedIdeaDistribution =
    configurations.create("hostedIdeaDistribution") {
        isCanBeConsumed = false
        isCanBeResolved = true
    }
val platform: FileCollection =
    listOf(IdeaLibraryFamily.PLATFORM, IdeaLibraryFamily.GRADLE, IdeaLibraryFamily.JAVA, IdeaLibraryFamily.KOTLIN)
        .map { family -> ideaLibraries(hostedIdeaDistribution, family) }
        .reduce(FileCollection::plus)
val ideReleaseLine = ideBuild.substringBefore('.')

val hostedContractFiles = consumeProjectOutput("hostedContractFiles", ":protocol:wire", "hostedContractElements")
val hostSourceRevision =
    providers
        .gradleProperty("kastSourceRevision")
        .orElse(
            providers
                .exec {
                    workingDir(repositoryRoot.asFile)
                    commandLine("git", "rev-parse", "HEAD")
                }
                .standardOutput
                .asText
                .map(String::trim)
        )
val hostSourceTree =
    providers
        .exec {
            workingDir(repositoryRoot.asFile)
            commandLine("git", "rev-parse", "HEAD^{tree}")
        }
        .standardOutput
        .asText
        .map(String::trim)

tasks.processResources {
    val schema =
        File(repositoryRoot.asFile, "kotlin/protocol/contract/src/main/resources/ide-hosted/hosted-query.schema.json")
    val registry =
        File(
            repositoryRoot.asFile,
            "kotlin/protocol/contract/src/main/resources/ide-hosted/hosted-query.operations.json",
        )
    fun digest(file: File) =
        "sha256:" + MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
    from(hostedContractFiles)
    val values =
        mapOf(
            "ideBuild" to ideBuild,
            "ideReleaseLine" to ideReleaseLine,
            "kotlinBuild" to "$ideBuild-IJ",
            "pluginVersion" to project.version.toString(),
            "schemaDigest" to digest(schema),
            "registryDigest" to digest(registry),
            "sourceRevision" to hostSourceRevision.get(),
            "sourceTree" to hostSourceTree.get(),
        )
    inputs.properties(values)
    // Gradle reads the init script as it is.
    filesNotMatching("kast-gradle/*") { expand(values) }
}

// The packaged plugin names its commit and tree. The Host checks only that they look like Git identities, so a commit
// that changes nothing else must not change a test's cache key.
normalization {
    runtimeClasspath {
        properties("kast-hosted-query.properties") {
            ignoreProperty("sourceRevision")
            ignoreProperty("sourceTree")
        }
    }
}

dependencies {
    implementation(project(":kernel"))
    implementation(project(":distribution:contract"))
    implementation(project(":protocol:contract"))
    implementation(project(":protocol:wire"))
    implementation(project(":change:contract"))
    implementation(project(":change:mutation"))
    implementation(project(":change:plan"))
    implementation(project(":change:apply"))
    implementation(project(":change:recovery"))
    implementation(project(":change:verify"))
    implementation(project(":change:protocol"))
    implementation(project(":change:intellij"))
    implementation(project(":evidence:contract"))
    implementation(project(":evidence:read"))
    implementation(project(":evidence:sqlite"))
    implementation(project(":query:contract"))
    implementation(project(":query:protocol"))
    implementation(project(":query:service"))
    implementation(project(":symbol:contract"))
    implementation(project(":symbol:service"))
    implementation(project(":symbol:intellij"))
    implementation(project(":source:contract"))
    implementation(project(":source:service"))
    implementation(project(":source:intellij"))
    implementation(project(":relation:contract"))
    implementation(project(":relation:service"))
    implementation(project(":relation:intellij"))
    implementation(project(":diagnostic:contract"))
    implementation(project(":diagnostic:service"))
    implementation(project(":diagnostic:intellij"))
    implementation(project(":traversal:contract"))
    implementation(project(":traversal:service"))
    implementation(project(":workspace:contract"))
    implementation(project(":workspace:gradle-android"))
    implementation(project(":workspace:intellij-read"))
    hostedIdeaDistribution("com.jetbrains.intellij.idea:ideaIC:$ideBuild@zip") { isTransitive = false }
    compileOnly(platform)
    testImplementation(testFixtures(project(":query:protocol")))
    testImplementation(testFixtures(project(":workspace:contract")))
    testImplementation(testFixtures(project(":workspace:intellij-read")))
    testImplementation(platform)
    testImplementation(libs.json.schema.validator)
    testImplementation(libs.asm)
    testImplementation(testFixtures(project(":evidence:read")))
}

// The Platform supplies each other library of the runtime classpath.
val hostedLibraries =
    configurations.runtimeClasspath.get().incoming.artifactView {
        componentFilter { library ->
            library is org.gradle.api.artifacts.component.ModuleComponentIdentifier &&
                library.module in
                    setOf(
                        "builder-model",
                        "sqlite-jdbc",
                        "kotlinx-serialization-core-jvm",
                        "kotlinx-serialization-json-jvm",
                    )
        }
    }
val renderThirdPartyNotices =
    tasks.register<RenderThirdPartyNoticesTask>("renderThirdPartyNotices") {
        group = "distribution"
        description = "Writes the license terms of the libraries in the Host plugin."
        libraries.set(hostedLibraries.artifacts.shippedLibraries())
        declaration.set(repositoryRoot.file("config/third-party-notices/host.json"))
        textDirectory.set(repositoryRoot.dir("config/third-party-notices"))
        outputFile.set(layout.buildDirectory.file("third-party-notices/THIRD_PARTY_NOTICES.txt"))
    }
val hostedPlugin =
    tasks.register<Zip>("hostedPlugin") {
        group = "distribution"
        description = "Packages the project-owned managed Host index endpoint."
        archiveFileName.set("kast-ide-hosted-v${project.version}-idea-$ideReleaseLine.zip")
        destinationDirectory.set(layout.buildDirectory.dir("distributions"))
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
        into("kast-ide-hosted") {
            from(repositoryRoot.file("LICENSE"))
            from(renderThirdPartyNotices)
        }
        into("kast-ide-hosted/lib") {
            from(tasks.jar)
            // The compiler's resolved project closure owns local runtime bytes, not a parallel filename list.
            from(
                configurations.runtimeClasspath
                    .get()
                    .incoming
                    .artifactView {
                        componentFilter { it is org.gradle.api.artifacts.component.ProjectComponentIdentifier }
                    }
                    .files
            )
            from(hostedLibraries.files)
            duplicatesStrategy = DuplicatesStrategy.FAIL
        }
    }

// The Platform admits projectStorePathCustomizer only from a bundled plugin.
val headlessBootstrapJar =
    tasks.register<Jar>("headlessBootstrapJar") {
        archiveFileName.set("kast-managed-headless.jar")
        destinationDirectory.set(layout.buildDirectory.dir("headless-bootstrap"))
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
        val values = mapOf("pluginVersion" to project.version.toString(), "ideReleaseLine" to ideReleaseLine)
        inputs.properties(values)
        from("src/headless/resources") { expand(values) }
    }

tasks.register<Zip>("headlessBootstrapPlugin") {
    group = "distribution"
    description = "Packages the bundled startup descriptor for the managed headless Host."
    archiveFileName.set("kast-managed-headless-v${project.version}-idea-$ideReleaseLine.zip")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    into("kast-managed-headless/lib") { from(headlessBootstrapJar.flatMap { it.archiveFile }) }
}

// The actual encoder is compared with the exact bytes also validated by CLI schema tests.
tasks.named("test") {
    inputs
        .file(repositoryRoot.file("kotlin/apps/control/src/test/resources/hosted-endpoint-failure-encodings.json"))
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

// BuildReadScriptTest runs the init script of an import in a real Gradle build.
tasks.named<Test>("test") {
    val gradleHome = checkNotNull(gradle.gradleHomeDir).path
    inputs.property("gradleVersion", gradle.gradleVersion)
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Dkast.test.gradle.home=$gradleHome") })
}

// Platform status and wait cleanup have a separate effect-boundary lane.
val nativeTest = sourceSets.create("nativeTest")

val reviewedCallbackSources =
    configurations.create("reviewedCallbackSources") {
        isCanBeConsumed = false
        isCanBeResolved = true
    }

dependencies {
    // Reviewed callback evidence pins its own stdlib; it does not follow the build compiler's stdlib.
    reviewedCallbackSources(libs.reviewed.value.stdlib)
    reviewedCallbackSources(variantOf(libs.reviewed.value.stdlib) { classifier("sources") })
}

tasks.named<ProcessResources>(nativeTest.processResourcesTaskName) {
    from(reviewedCallbackSources) { into("reviewed-libraries") }
    from(repositoryRoot.dir("fixtures/nested-callback-fixture")) {
        include("*/src/main/kotlin/**/*.kt")
        into("nested-callback-fixture")
    }
    from(File(repositoryRoot.asFile, "kotlin/adapters/intellij/relation/testData/r1-value-flow")) {
        into("r1-value-flow")
    }
    from(repositoryRoot.dir("kotlin/adapters/intellij/relation/src/nativeTest/resources/impact-boundary")) {
        include("JavaFlow.java", "JavaFlowCases.kt", "JavaOrigin.java")
        into("impact-boundary")
    }
}

configurations[nativeTest.implementationConfigurationName].apply {
    extendsFrom(configurations.implementation.get())
    // The pinned fixture distribution supplies coroutine core classes.
    exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core")
    exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core-jvm")
    exclude(group = "org.jetbrains.intellij.deps.kotlinx", module = "kotlinx-coroutines-core-jvm")
}

configurations[nativeTest.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())

nativeTest.compileClasspath += sourceSets.main.get().output

nativeTest.runtimeClasspath += sourceSets.main.get().output

kotlin.target.compilations.getByName("nativeTest").associateWith(kotlin.target.compilations.getByName("main"))

val nativePlatformBuild = catalog.findVersion("idea-platform-build").get().requiredVersion
val nativeCoroutinesTestVersion = catalog.findVersion("ide-coroutines-test").get().requiredVersion
val nativeFixtureIdea = SharedNativeFixtureIdea.select(project, nativePlatformBuild)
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
        excludes =
            listOf(
                "plugins/Kotlin/lib/jps/**",
                "plugins/Kotlin/lib/kotlinc/**",
                "lib/intellij.libraries.kotlinx.serialization.*.jar",
                "lib/intellij.libraries.ktor.utils.jar",
            ),
    )

dependencies {
    add(nativeTest.implementationConfigurationName, nativeIdeaLibraries)
    add(nativeTest.implementationConfigurationName, testFixtures(project(":evidence:read")))
    add(nativeTest.implementationConfigurationName, testFixtures(project(":workspace:contract")))
    add(nativeTest.implementationConfigurationName, testFixtures(project(":workspace:intellij-read")))
    add(
        nativeTest.implementationConfigurationName,
        "org.jetbrains.kotlinx:kotlinx-coroutines-test:$nativeCoroutinesTestVersion",
    )
    add(nativeTest.implementationConfigurationName, "junit:junit:4.13.2")
    add(
        nativeTest.implementationConfigurationName,
        "com.jetbrains.intellij.platform:test-framework:$nativePlatformBuild",
    )
    add(
        nativeTest.runtimeOnlyConfigurationName,
        "org.junit.vintage:junit-vintage-engine:${catalog.findVersion("junit").get().requiredVersion}",
    )
    // The enabled Java plugin's auto-test service extends this Platform runtime class.
    add(nativeTest.runtimeOnlyConfigurationName, "com.jetbrains.intellij.platform:test-runner:$nativePlatformBuild")
}

val nativeDependencyFixture =
    configurations.create("nativeDependencyFixture") {
        isCanBeConsumed = false
        isCanBeResolved = true
    }

dependencies {
    add(
        nativeDependencyFixture.name,
        project(path = ":relation:intellij", configuration = "nativeDependencyFixtureElements"),
    )
}

fun registerHostedNativeFixtures(
    taskName: String,
    selectedClasses: List<String>,
    configure: Test.() -> Unit = {},
) =
    tasks.register<Test>(taskName) {
        description = "Runs native hosted wait and cancellation fixtures in the pinned IntelliJ Platform."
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
            objects.newInstance<DependencyFixtureArguments>().apply {
                archives.from(nativeDependencyFixture)
            }
        )
        jvmArgumentProviders.add(
            objects.newInstance<NativeFixtureJvmArguments>().apply {
                ideaHome.set(nativeIdeaHome)
                // Each suite owns its IDE directories; the configuration cache may run suites of one project together.
                suiteDirectory.set(layout.buildDirectory.dir("native-test/$taskName"))
                pinnedBuild.set(nativePlatformBuild)
                osName.set(providers.systemProperty("os.name"))
            }
        )
        systemProperty("java.awt.headless", "true")
        systemProperty("idea.load.plugins.id", "com.intellij.java,org.jetbrains.kotlin,org.toml.lang")
        systemProperty("idea.is.unit.test", "true")
        systemProperty("idea.force.use.core.classloader", "true")
        systemProperty("kotlin.plugin.mode", "K2")
        configure()
    }

val nativeFixtureTest = registerHostedNativeFixtures("nativeFixtureTest", emptyList())

// The gate runs the same classes in 2 shards. Each shard is its own IDE process, so the suite uses the free
// workers instead of one long fork. `nativeFixtureTest` stays the single-process suite for `--tests` selection.
val nativeFixtureShards = NativeFixtureShards.of(layout.projectDirectory.dir("src/nativeTest/kotlin").asFile, 2)

val nativeFixtureShardTasks =
    (0 until nativeFixtureShards.count).map { index ->
        registerHostedNativeFixtures("nativeFixtureShard${index + 1}", emptyList()) {
            filter { nativeFixtureShards.select(index, this) }
        }
    }

val dependencyFixtureTest =
    registerHostedNativeFixtures("dependencyFixtureTest", listOf("*DeclaredEffectArchiveIsolationTest"))

tasks.named("check") { dependsOn(dependencyFixtureTest, nativeFixtureShardTasks) }

tasks.named("scopedCheck") { dependsOn(dependencyFixtureTest, nativeFixtureShardTasks) }

val semanticFilters =
    listOf(
        "*NativeScopedCacheManagerTraceTest",
        "*NativeDeclaredEffectTraceTest",
        "*NativeDeclaredEffectRejectionTest",
        "*DeclaredEffectTraceOracleTest",
        "*NativeSemanticOwnersTraceTest",
        "*NativeSemanticOwnersOracleTest",
        "*NativeCrossModuleCallbackTest",
        "*NativeCrossModuleCallbackRejectionTest",
        "*NativeCrossModuleCallbackProjectionTest",
        "*NativeTraceEffectGapTest",
        "*NativeCompilerCoverageQueryTest",
        "*NativeCapturedMutationQueryTest",
        "*NativeContainerMapQueryTest",
        "*NativeStringContentQueryTest",
        "*NativePrimitiveValueQueryTest",
        "*NativeCompilerCoverageControlsTest",
        "*NativeJavaStaticFlowQueryTest",
        "*NativeJavaOriginFlowQueryTest",
        "*NativeJavaLocationQueryTest",
    )

registerHostedNativeFixtures("semanticCoverageFixtureTest", semanticFilters)

checkSemanticDeclarations(nativeTest.output.classesDirs, semanticFilters)

configurations.consumable("hostedPluginElements") {
    outgoing.artifact(hostedPlugin.flatMap { it.archiveFile })
}

publishSemanticReports()
