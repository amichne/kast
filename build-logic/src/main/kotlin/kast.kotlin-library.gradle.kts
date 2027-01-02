import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

plugins {
    kotlin("jvm")
    `java-library`
    id("kast.kotlin-quality")
    id("kast.module-facts")
}

private val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")
private val unitTestCoroutinesVersion =
    objects.property<String>().convention(catalog.findVersion("coroutines").get().requiredVersion)

// The build JVM can be newer than the runtime. Limit both class files and JDK API calls.
private val runtimeRelease = objects.property<Int>().convention(17)

listOf("kast.role.cli", "kast.role.coordinator").forEach { role ->
    plugins.withId(role) { runtimeRelease.set(21) }
}

// The Gradle daemon of a workspace loads this module, and it can run on any Java that Gradle supports.
plugins.withId("kast.role.gradle-model") { runtimeRelease.set(8) }

java { withSourcesJar() }

// The Kotlin plugin puts the file names of the main JAR and the test-fixtures JAR into the cache key of each test
// compilation. The version is `git describe`, so a name with it gives each commit new keys, and the compiled tests of a
// baseline then match no later commit. A release archive names its own file.
tasks.withType<Jar>().configureEach { archiveVersion.set("") }

kotlin {
    compilerOptions {
        jvmTarget.set(runtimeRelease.map { release -> JvmTarget.fromTarget(if (release == 8) "1.8" else "$release") })
        freeCompilerArgs.add("-Xconsistent-data-class-copy-visibility")
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(runtimeRelease)
}

tasks.named<KotlinJvmCompile>("compileKotlin") {
    compilerOptions.freeCompilerArgs.add(runtimeRelease.map { "-Xjdk-release=$it" })
}

// IDE unit tests keep the provided fork and use its compatible test library.
listOf("kast.role.intellij-read", "kast.role.intellij-write", "kast.role.ide-read-only", "kast.role.ide-host")
    .forEach { role ->
        plugins.withId(role) {
            runtimeRelease.set(21)
            // The SDK's inline helpers and class-file test APIs require Java 25.
            tasks.named<KotlinJvmCompile>("compileTestKotlin") {
                compilerOptions.jvmTarget.set(JvmTarget.JVM_25)
            }
            tasks.named<JavaCompile>("compileTestJava") { options.release.set(25) }
            if (JavaVersion.current() < JavaVersion.VERSION_25) {
                val ideTestLauncher = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) }
                tasks.named<KotlinJvmCompile>("compileTestKotlin") {
                    kotlinJavaToolchain.toolchain.use(ideTestLauncher)
                }
                tasks.named<JavaCompile>("compileTestJava") {
                    javaCompiler.set(javaToolchains.compilerFor { languageVersion.set(JavaLanguageVersion.of(25)) })
                }
                tasks.withType<Test>().configureEach { javaLauncher.set(ideTestLauncher) }
            }
            unitTestCoroutinesVersion.set(catalog.findVersion("ide-coroutines-test").get().requiredVersion)
            configurations.testImplementation {
                exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core")
                exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core-jvm")
            }
        }
    }

tasks.withType<Test>().configureEach {
    useJUnitPlatform {
        val tagSelection = DefaultTestTagSelection.from(
            includeTags = providers.gradleProperty("includeTags").orNull,
            excludeTags = providers.gradleProperty("excludeTags").orNull,
        )
        if (tagSelection.excluded.isNotEmpty()) {
            excludeTags(*tagSelection.excluded.toTypedArray())
        }
        if (tagSelection.included.isNotEmpty()) {
            includeTags(*tagSelection.included.toTypedArray())
        }
    }
    testLogging {
        events(TestLogEvent.FAILED, TestLogEvent.SKIPPED)
        exceptionFormat = TestExceptionFormat.FULL
        showExceptions = true
        showCauses = true
        showStackTraces = true
        showStandardStreams = providers.environmentVariable("CI")
            .map(String::toBoolean)
            .getOrElse(false)
    }
}

dependencies {
    configurations.testImplementation(catalog.findLibrary("junit-jupiter-api").get())
    configurations.testImplementation(
        unitTestCoroutinesVersion.map { version -> "org.jetbrains.kotlinx:kotlinx-coroutines-test:$version" }
    )
    configurations.testRuntimeOnly(catalog.findLibrary("junit-jupiter-engine").get())
    configurations.testRuntimeOnly(catalog.findLibrary("junit-platform-launcher").get())
}
