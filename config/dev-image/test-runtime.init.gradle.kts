// kast-dev-build applies this init script. `testClasses` resolves only the test compile classpath,
// so this task resolves each JVM project's test runtime classpath as its input. Tests then find
// their runtime dependencies, such as the JUnit engine and launcher, in the image.
gradle.lifecycle.beforeProject {
    plugins.withId("java") {
        tasks.register("resolveTestRuntimeClasspath") {
            description = "Resolves the test runtime classpath for the development image."
            inputs.files(configurations.named("testRuntimeClasspath"))
                .withPropertyName("testRuntimeClasspath")
                .withNormalizer(ClasspathNormalizer::class.java)
            doLast {}
        }
    }
}
