import java.time.Duration
import org.gradle.api.artifacts.VersionCatalogsExtension
import support.tasks.nativefixtures.CompileDependencyFixture
import support.tasks.nativefixtures.DependencyFixtureArguments
import support.tasks.nativefixtures.NativeFixtureJvmArguments
import support.tasks.nativefixtures.NativeFixtureShards
import support.tasks.nativefixtures.SharedNativeFixtureIdea
import support.tasks.nativefixtures.checkSemanticDeclarations
import support.tasks.nativefixtures.publishSemanticReports

plugins {
    id("kast.kotlin-library")
    id("kast.role.intellij-read")
}

val repositoryRoot = project.isolated.rootProject.projectDirectory

group = "${providers.gradleProperty("GROUP").get()}.relation"

base {
    archivesName.set("relation-intellij")
}

private val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")
private val ideaPlatformBuild = catalog.findVersion("idea-platform-build").get().requiredVersion

val relationIdeaDistribution =
    configurations.create("relationIdeaDistribution") {
        isCanBeConsumed = false
        isCanBeResolved = true
    }

private val kotlinPluginLibs: FileCollection =
    ideaLibraries(relationIdeaDistribution, IdeaLibraryFamily.KOTLIN) +
        ideaLibraries(relationIdeaDistribution, IdeaLibraryFamily.JAVA)

dependencies {
    implementation(project(":protocol:contract"))
    implementation(project(":relation:contract"))
    implementation(project(":symbol:contract"))
    implementation(project(":workspace:contract"))
    implementation(project(":workspace:intellij-read"))
    testImplementation(testFixtures(project(":workspace:contract")))

    relationIdeaDistribution("com.jetbrains.intellij.idea:ideaIC:$ideaPlatformBuild@zip") {
        isTransitive = false
    }

    compileOnly("com.jetbrains.intellij.platform:core:$ideaPlatformBuild")
    compileOnly("com.jetbrains.intellij.platform:core-impl:$ideaPlatformBuild")
    compileOnly("com.jetbrains.intellij.platform:analysis:$ideaPlatformBuild")
    compileOnly("com.jetbrains.intellij.platform:indexing:$ideaPlatformBuild")
    compileOnly("com.jetbrains.intellij.platform:lang:$ideaPlatformBuild")
    compileOnly("com.jetbrains.intellij.platform:lang-core:$ideaPlatformBuild")
    compileOnly("com.jetbrains.intellij.platform:lang-impl:$ideaPlatformBuild")
    compileOnly("com.jetbrains.intellij.platform:util:$ideaPlatformBuild")
    compileOnly("com.jetbrains.intellij.platform:project-model:$ideaPlatformBuild")
    compileOnly(kotlinPluginLibs)

    testImplementation("com.jetbrains.intellij.platform:core-impl:$ideaPlatformBuild")
    testImplementation(kotlinPluginLibs)
    testRuntimeOnly(libs.idea.kotlin.compiler.fe10) { isTransitive = false }
    testImplementation("com.jetbrains.intellij.platform:core:$ideaPlatformBuild")
    testImplementation("com.jetbrains.intellij.platform:analysis:$ideaPlatformBuild")
    testImplementation("com.jetbrains.intellij.platform:indexing:$ideaPlatformBuild")
    testImplementation("com.jetbrains.intellij.platform:lang:$ideaPlatformBuild")
    testImplementation("com.jetbrains.intellij.platform:lang-core:$ideaPlatformBuild")
    testImplementation("com.jetbrains.intellij.platform:lang-impl:$ideaPlatformBuild")
    testImplementation("com.jetbrains.intellij.platform:util:$ideaPlatformBuild")
    testImplementation("com.jetbrains.intellij.platform:project-model:$ideaPlatformBuild")
    testImplementation(testFixtures(project(":evidence:read")))
}

// The native call oracle must compile with the repository's compiler before IDE acceptance.
// Its sources are inputs that the readers must understand, also where they drop a result. So they have their own
// compilation without the product's compiler rules, and test source keeps those rules.
val callOracle = sourceSets.create("callOracle")

dependencies { testImplementation(callOracle.output) }

tasks.named<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>(callOracle.getCompileTaskName("kotlin")) {
    compilerOptions.freeCompilerArgs.empty()
    // Compile the independently authored immutable-callback oracle through the production Kotlin compiler.
    source(
        File(
            repositoryRoot.asFile,
            "fixtures/immutable-callback-fixture/invocation/src/main/kotlin",
        )
    )
    source(
        File(
            repositoryRoot.asFile,
            "fixtures/immutable-callback-fixture/forwarding/src/main/kotlin",
        )
    )
    source(File(repositoryRoot.asFile, "fixtures/immutable-callback-fixture/suppliers/src/main/kotlin"))
    source(
        File(
            repositoryRoot.asFile,
            "fixtures/semantic-fixture/value-flow/RepresentationImpactFixture.kt",
        )
    )
    source(
        File(
            repositoryRoot.asFile,
            "fixtures/semantic-fixture/value-flow/LocalIdentityOtherFixture.kt",
        )
    )
    source(File(repositoryRoot.asFile, "fixtures/semantic-fixture/read-reliability/ReadKotlinCalls.kt"))
    source(
        File(
            repositoryRoot.asFile,
            "fixtures/semantic-fixture/read-reliability/ReadKotlinReferenceTarget.kt",
        )
    )
    source(
        File(
            repositoryRoot.asFile,
            "fixtures/semantic-fixture/read-reliability/ReadKotlinReferences.kt",
        )
    )
}

tasks.named("test") {
    inputs
        .file(File(repositoryRoot.asFile, "kotlin/apps/control/src/test/resources/stabilization/Fixture.kt"))
        .withPropertyName("stabilizationFixture")
        .withPathSensitivity(PathSensitivity.NONE)
}

// Indexed Platform fixtures own a separate process and task; parser/pure tests stay fast.
val nativeTest = sourceSets.create("nativeTest")

val reviewedCallbackSources =
    configurations.create("reviewedCallbackSources") {
        isCanBeConsumed = false
        isCanBeResolved = true
    }

val contractFixtureStdlib =
    configurations.create("contractFixtureStdlib") {
        isCanBeConsumed = false
        isCanBeResolved = true
        isTransitive = false
    }

val reviewedArrayStdlib =
    configurations.create("reviewedArrayStdlib") {
        isCanBeConsumed = false
        isTransitive = false
    }

val reviewedScopeStdlib =
    configurations.create("reviewedScopeStdlib") {
        isCanBeConsumed = false
        isCanBeResolved = true
        isTransitive = false
    }

dependencies {
    // Reviewed callback evidence pins its own stdlib; it does not follow the build compiler's stdlib.
    reviewedCallbackSources(libs.reviewed.value.stdlib)
    reviewedCallbackSources(variantOf(libs.reviewed.value.stdlib) { classifier("sources") })
    contractFixtureStdlib(libs.kotlin.stdlib)
    reviewedArrayStdlib(libs.reviewed.array.stdlib)
    reviewedScopeStdlib(libs.reviewed.scope.stdlib)
    reviewedScopeStdlib(variantOf(libs.reviewed.scope.stdlib) { classifier("sources") })
}

tasks.named<ProcessResources>(nativeTest.processResourcesTaskName) {
    from(reviewedArrayStdlib) { into("reviewed-libraries") }
    from(reviewedCallbackSources) { into("reviewed-libraries") }
    from(reviewedScopeStdlib) { into("reviewed-libraries") }
    from(contractFixtureStdlib) {
        into("contract-libraries")
        rename { "kotlin-stdlib.jar" }
    }
    from("testData/r1-value-flow") { into("r1-value-flow") }
}

configurations[nativeTest.implementationConfigurationName].extendsFrom(configurations.implementation.get())

nativeTest.compileClasspath += sourceSets.main.get().output

nativeTest.runtimeClasspath += sourceSets.main.get().output

kotlin.target.compilations.getByName("nativeTest").associateWith(kotlin.target.compilations.getByName("main"))

// This extraction is the default producer of the shared native-test home for every consuming project.
tasks.register<Sync>("extractNativeTestIdea") {
    from({ zipTree(relationIdeaDistribution.singleFile) })
    into(layout.buildDirectory.dir("native-test/idea"))
}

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
    add(nativeTest.implementationConfigurationName, testFixtures(project(":evidence:read")))
    add(nativeTest.implementationConfigurationName, testFixtures(project(":workspace:contract")))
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

val compileDeclaredEffectFixture =
    tasks.register<CompileDependencyFixture>("compileDeclaredEffectFixture") {
        sourceFile.set(layout.projectDirectory.file("src/nativeTest/resources/semantic-effects/DependencyEffects.kt"))
        equivalentSources.from(
            File(
                repositoryRoot.asFile,
                "kotlin/host/intellij/src/nativeTest/resources/semantic-effects/DependencyEffects.kt",
            )
        )
        compilerClasspath.from(nativeFixtureIdea.jars(listOf("plugins/Kotlin/kotlinc/lib/*.jar")))
        dependencies.from(nativeIdeaHome.map { it.file("plugins/Kotlin/kotlinc/lib/kotlin-stdlib.jar") })
        javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
        archiveFile.set(layout.buildDirectory.file("native-test/dependencies/effects.jar"))
        timeout.set(Duration.ofSeconds(60))
        dependsOn(nativeFixtureIdea.contents)
    }

val compileResultEffectFixture =
    tasks.register<CompileDependencyFixture>("compileResultEffectFixture") {
        sourceFile.set(layout.projectDirectory.file("src/nativeTest/resources/semantic-effects/ResultEffects.kt"))
        compilerClasspath.from(configurations.named("kotlinCompilerClasspath"))
        dependencies.from(contractFixtureStdlib)
        compilerArguments.set(
            listOf(
                "-no-stdlib",
                "-no-reflect",
                "-language-version",
                "2.4",
                "-api-version",
                "2.4",
                "-Xallow-returns-result-of",
                "-Xreturn-value-checker=check",
            )
        )
        javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
        archiveFile.set(layout.buildDirectory.file("native-test/dependencies/result-effects.jar"))
        timeout.set(Duration.ofSeconds(60))
    }

tasks.named<ProcessResources>(nativeTest.processResourcesTaskName) {
    from(compileResultEffectFixture.flatMap { it.archiveFile }) { into("contract-libraries") }
}

val nativeDependencyFixtureElements =
    configurations.create("nativeDependencyFixtureElements") {
        isCanBeConsumed = true
        isCanBeResolved = false
    }

artifacts.add(nativeDependencyFixtureElements.name, compileDeclaredEffectFixture.flatMap { it.archiveFile })

fun registerRelationNativeFixtures(
    taskName: String,
    selectedClasses: List<String>,
    configure: Test.() -> Unit = {},
) =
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
            objects.newInstance<DependencyFixtureArguments>().apply {
                archives.from(compileDeclaredEffectFixture.flatMap { it.archiveFile })
            }
        )
        jvmArgumentProviders.add(
            objects.newInstance<NativeFixtureJvmArguments>().apply {
                ideaHome.set(nativeIdeaHome)
                // Each suite owns its IDE directories; the configuration cache may run suites of one project together.
                suiteDirectory.set(layout.buildDirectory.dir("native-test/$taskName"))
                pinnedBuild.set(ideaPlatformBuild)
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

val nativeFixtureTest = registerRelationNativeFixtures("nativeFixtureTest", emptyList())

// The gate runs the same classes in 3 shards. Each shard is its own IDE process, so the suite uses the free
// workers instead of one long fork. `nativeFixtureTest` stays the single-process suite for `--tests` selection.
val nativeFixtureShards = NativeFixtureShards.of(layout.projectDirectory.dir("src/nativeTest/kotlin").asFile, 3)

val nativeFixtureShardTasks =
    (0 until nativeFixtureShards.count).map { index ->
        registerRelationNativeFixtures("nativeFixtureShard${index + 1}", emptyList()) {
            filter { nativeFixtureShards.select(index, this) }
        }
    }

val dependencyFixtureTest =
    registerRelationNativeFixtures("dependencyFixtureTest", listOf("*DeclaredEffectArchiveIsolationTest"))

tasks.named("check") { dependsOn(dependencyFixtureTest, nativeFixtureShardTasks) }

tasks.named("scopedCheck") { dependsOn(dependencyFixtureTest, nativeFixtureShardTasks) }

val semanticFilters =
    listOf(
        "*NativeConstructorPropertyStorageTest",
        "*NativeImplicitLambdaParameterTest",
        "*NativeContainerMapFlowTest",
        "*NativeFlowClosureTest",
        "*NativePrimitiveCallableTest",
        "*NativeCallbackReturnFlowTest.testPublicProducerSeedsTheExactInvokedDecodeResult",
        "*NativeCallbackReturnFlowTest.testIgnoredOuterCallbackRejectsNestedProducer",
        "*NativeCallbackReturnFlowTest.testReturnedUninvokedCallbackRemainsRejected",
        "*NativeCallbackReturnFlowTest.testCapturedWithRefusalNamesTheReadRatherThanTheBinding",
        "*NativeCallbackReturnFlowTest.testRunnerControlledCallbackReturnAndReadmissionExceedLegacyTypeCap",
        "*NativeDependencyCallbackTest",
        "*NativeArrayCallbackTest",
        "*NativeIterationReferenceTest",
        "*NativeDeclaredEffectCallbackTest",
        "*NativeCallbackCandidateFilterTest",
        "*NativeConstructorDelegationReferenceTest",
        "*NativeNestedCallbackCompositionTest",
        "*NativeCallbackSupplierCompositionTest",
        "*NativeRunnerControlledTypeProofTest",
        "*NativeDestructuringCompilerTest",
        "*NativeDestructuringFlowTest",
        "*NativeOrderedDestructuringFlowTest",
        "*NativeDestructuringRevalidationTest",
        "*NativeReceiverImplementationDispatchTest",
        "*NativeCoreValueCompositionTest",
        "*NativeImpactTransferGapTest",
        "*NativeImpactCaptureGapTest",
        "*NativeReceiverBranchParityTest",
        "*NativeInheritedReceiverTest",
        "*NativeTypeOperationFlowTest",
        "*NativeContractPayloadTest",
        "*NativeContractScopeTest",
        "*NativeBinaryResultContractTest",
        "*NativeBinaryResultValueTest",
        "*NativeConfiguredDestructuringTest",
        "*NativeLocalValueVersionTest",
        "*NativeCapturedMutationTest",
        "*NativeCapturedMutationLifecycleTest",
        "*NativeCallbackArgumentBindingTest",
        "*NativeCallbackInputTest",
        "*NativeRepeatedCallbackInputTest",
        "*NativeCallbackInputObligationTest",
        "*NativeLoopInputTest",
        "*NativeLoopInputBoundaryTest",
        "*NativeDestructuringFormsTest",
        "*NativeJavaStaticValueFlowTest",
        "*NativeJavaProducerTraceTest",
    )

registerRelationNativeFixtures("semanticCoverageFixtureTest", semanticFilters)

checkSemanticDeclarations(nativeTest.output.classesDirs, semanticFilters)

publishSemanticReports()
