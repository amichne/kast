plugins { kotlin("multiplatform") }

// The build has no native target when an IDE imports it, so no source set names `posix/src` and `posix/test`.
kotlin {
    jvm()
    sourceSets {
        configureEach {
            val target = name.removeSuffix("Main").removeSuffix("Test")
            kotlin.setSrcDirs(listOf(if (name.endsWith("Test")) "$target/test" else "$target/src"))
        }
    }
}
