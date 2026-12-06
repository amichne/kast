// kast-dev-build applies this init script.
gradle.lifecycle.beforeProject {
    // `testClasses` resolves only the test compile classpath, so this task resolves each JVM
    // project's test runtime classpath as its input. Tests then find their runtime dependencies,
    // such as the JUnit engine and launcher, in the image.
    plugins.withId("java") {
        tasks.register("resolveTestRuntimeClasspath") {
            description = "Resolves the test runtime classpath for the development image."
            inputs.files(configurations.named("testRuntimeClasspath"))
                .withPropertyName("testRuntimeClasspath")
                .withNormalizer(ClasspathNormalizer::class.java)
            doLast {}
        }
    }

    // The image resolves its dependencies from the build definition alone, before the source
    // arrives, so that layer changes only when the build definition does. This task resolves the
    // external modules of every resolvable configuration, with their artifact transforms, such as
    // the unpacked IntelliJ platform. Project dependencies would need the source, so it skips
    // them. The files are not task inputs, because an input brings the tasks that build a
    // configuration's project artifacts into the graph. A configuration that does not resolve
    // without the source is skipped too: the offline build that follows fails and names any
    // dependency that this left out.
    tasks.register("resolveImageDependencies") {
        description = "Resolves the external dependencies of every configuration for the development image."
        val external = configurations
            .filter { it.isCanBeResolved && !it.isCanBeConsumed }
            .map { configuration ->
                configuration.incoming.artifactView {
                    lenient(true)
                    componentFilter { it is org.gradle.api.artifacts.component.ModuleComponentIdentifier }
                }.files
            }
        doLast {
            val count = external.sumOf { it.files.size }
            println("resolveImageDependencies resolved $count files")
        }
    }
}
