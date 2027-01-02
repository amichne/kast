import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.tasks.Classpath
import org.gradle.process.CommandLineArgumentProvider

abstract class JsonContractParserTestArguments : CommandLineArgumentProvider {
    @get:Classpath abstract val parserClasspath: ConfigurableFileCollection

    override fun asArguments(): Iterable<String> =
        listOf("-Dkast.jsonContractParserClasspath=${parserClasspath.asPath}")
}

abstract class VersionCatalogTestArguments : CommandLineArgumentProvider {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val catalog: RegularFileProperty

    override fun asArguments(): Iterable<String> = listOf("-Dkast.versionCatalog=${catalog.get().asFile.path}")
}

plugins {
    `kotlin-dsl`
    kotlin("plugin.serialization") version embeddedKotlinVersion
    id("kast.build-logic-rules")
}

// The root settings explain this order.
repositories {
    gradlePluginPortal { content { includeModuleByRegex(".*", ".*\\.gradle\\.plugin") } }
    maven("https://maven-central.storage-download.googleapis.com/maven2/")
    gradlePluginPortal()
    mavenCentral()
}

private val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")

// Compile PSI scanning separately: KGP embeds relocated compiler classes that must not bind this code.
val syntaxPackages = listOf("syntax", "jsoncontracts", "closedflow").map { "conventions/$it/**" }
val syntaxTests = listOf("JsonContractGuardTest.kt", "ClosedFlowGuardTest.kt", "ClaimedCertaintyTest.kt")
val kotlinSyntax = sourceSets.create("kotlinSyntax")

kotlin.sourceSets.named(kotlinSyntax.name) {
    kotlin.srcDir("src/main/kotlin")
    kotlin.include(syntaxPackages)
}

kotlin.sourceSets.named("main") {
    kotlin.srcDir("kotlin-rules/src/main/kotlin")
    kotlin.exclude(syntaxPackages)
}

sourceSets.main {
    compileClasspath += kotlinSyntax.output
    runtimeClasspath += kotlinSyntax.output
}

sourceSets.test {
    compileClasspath += kotlinSyntax.output
    runtimeClasspath += kotlinSyntax.output
}

val kotlinSyntaxTest = sourceSets.create("kotlinSyntaxTest") {
    compileClasspath += kotlinSyntax.output
    runtimeClasspath += kotlinSyntax.output
}

kotlin.sourceSets.named(kotlinSyntaxTest.name) {
    kotlin.srcDir("src/test/kotlin")
    kotlin.include(syntaxTests)
}

kotlin.sourceSets.named("test") {
    kotlin.exclude(syntaxTests)
}

// Detekt takes the directories of a source set without the filters above. Give each analysis the files of its own
// compilation only, because it has the classpath of that compilation only.
listOf("detekt", "detektBaseline").forEach { analysis ->
    tasks.named<SourceTask>("${analysis}Main") { exclude(syntaxPackages) }
    tasks.named<SourceTask>("${analysis}KotlinSyntax") { include(syntaxPackages) }
    tasks.named<SourceTask>("${analysis}Test") { exclude(syntaxTests) }
    tasks.named<SourceTask>("${analysis}KotlinSyntaxTest") { include(syntaxTests) }
}

configurations.named(kotlinSyntaxTest.implementationConfigurationName) {
    extendsFrom(configurations.getByName(kotlinSyntax.implementationConfigurationName))
}

val kotlinSyntaxTestTask =
    tasks.register<Test>("kotlinSyntaxTest") {
        testClassesDirs = kotlinSyntaxTest.output.classesDirs
        classpath = kotlinSyntaxTest.runtimeClasspath
        useJUnitPlatform()
    }

tasks.jar { from(kotlinSyntax.output) }

dependencies {
    add(
        kotlinSyntax.implementationConfigurationName,
        "org.jetbrains.kotlin:kotlin-compiler-embeddable:${catalog.findVersion("kotlin").get().requiredVersion}",
    )
    add(kotlinSyntax.implementationConfigurationName, catalog.findLibrary("serialization-json").get())
    add(kotlinSyntaxTest.implementationConfigurationName, catalog.findLibrary("junit-jupiter").get())
    add(kotlinSyntaxTest.runtimeOnlyConfigurationName, catalog.findLibrary("junit-platform-launcher").get())
    implementation(project(":project-layout"))
    implementation(catalog.findLibrary("kotlin-gradle-plugin").get())
    implementation("org.jetbrains.kotlin:kotlin-metadata-jvm:" + catalog.findVersion("kotlin").get().requiredVersion)
    implementation(catalog.findLibrary("kotlin-serialization-plugin").get())
    implementation(catalog.findLibrary("serialization-json").get())
    implementation(catalog.findLibrary("json-schema-validator").get())
    implementation(
        "com.gradleup.shadow:com.gradleup.shadow.gradle.plugin:${catalog.findVersion("shadow").get().requiredVersion}"
    )
    implementation("com.diffplug.spotless:com.diffplug.spotless.gradle.plugin:8.12.0")
    implementation(catalog.findLibrary("detekt-gradle-plugin").get())
    implementation("org.ow2.asm:asm:9.11.1")
    testImplementation(catalog.findLibrary("junit-jupiter").get())
    testImplementation(gradleTestKit())
    testRuntimeOnly(catalog.findLibrary("junit-platform-launcher").get())
}

tasks.test {
    jvmArgumentProviders.add(
        objects.newInstance<JsonContractParserTestArguments>().apply {
            parserClasspath.from(kotlinSyntax.runtimeClasspath)
        }
    )
    // A fixture that applies a convention of the product needs the catalog that the convention reads.
    jvmArgumentProviders.add(
        objects.newInstance<VersionCatalogTestArguments>().apply {
            catalog.set(layout.projectDirectory.file("../gradle/libs.versions.toml"))
        }
    )
    useJUnitPlatform()
}

tasks.check { dependsOn(kotlinSyntaxTestTask, ":idea-libraries:check", ":project-layout:check") }
