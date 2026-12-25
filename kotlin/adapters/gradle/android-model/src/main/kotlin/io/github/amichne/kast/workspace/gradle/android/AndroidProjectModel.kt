package io.github.amichne.kast.workspace.gradle.android

import java.io.File
import java.io.Serializable

/**
 * What the Android Gradle plugin reports about one Gradle project, reduced to the facts that Kast imports. The Gradle
 * daemon makes it and the Host reads it, so each type here is [Serializable] and refers to no Android plugin class.
 */
sealed interface AndroidProjectModel : Serializable {
    /** One variant of the project. Kast imports no other variant of it. */
    class Selected(
        val variant: AndroidVariantName,
        val languageLevel: AndroidJavaLevel,
        val components: List<AndroidComponent>,
        /** Source that the build declares for a variant, a component or a test suite outside [components]. */
        val unselected: List<AndroidUnselectedSource>,
    ) : AndroidProjectModel

    /**
     * The project has the Android plugin, which cannot describe it because of the error in the build that [error]
     * tells.
     */
    class Rejected(val error: String) : AndroidProjectModel

    /** The project has the Android plugin, but Kast has no variant of it to import. The plugin reports no error. */
    class Unavailable(val cause: AndroidModelFailure, val detail: String) : AndroidProjectModel
}

enum class AndroidModelFailure {
    /** The build disables every variant of the project. */
    NO_VARIANT,

    /** The plugin declares the variant that Kast selected, but does not describe its components. */
    VARIANT_UNAVAILABLE,

    /** The plugin did not resolve the dependencies of the selected variant. */
    DEPENDENCIES_UNAVAILABLE,

    /** The plugin failed while it made one of its models. */
    MODEL_FAILED,
}

data class AndroidVariantName(val value: String) : Serializable {
    companion object {
        private const val serialVersionUID = 1L
    }
}

sealed interface AndroidJavaLevel : Serializable {
    /** The project declares no Java compile options, as a project without Java compilation does. */
    data object Undeclared : AndroidJavaLevel

    class Declared(val source: String, val target: String) : AndroidJavaLevel
}

/**
 * One compiled part of a variant. [compilation] is the name that the Kotlin and Android plugins give to its
 * compilation, such as `demoDebugUnitTest`, so the Kotlin model finds its compiler arguments by the same name.
 */
class AndroidComponent(
    val compilation: AndroidCompilationName,
    val kind: AndroidComponentKind,
    val directories: AndroidComponentDirectories,
    val classes: AndroidComponentClasses,
    /** The Android platform, in classpath order. */
    val platform: List<File>,
    val dependencies: List<AndroidDependency>,
) : Serializable {
    companion object {
        private const val serialVersionUID = 1L
    }
}

class AndroidComponentDirectories(
    val sources: Set<File>,
    val generatedSources: Set<File>,
    val resources: Set<File>,
) : Serializable {
    companion object {
        private const val serialVersionUID = 1L
    }
}

class AndroidComponentClasses(
    /** Compiled output. IDEA maps a dependency on one of these files to this component. */
    val outputs: Set<File>,
    /** The generated `R` classes, which a component that depends on this one also sees. */
    val resourceClasses: Set<File>,
) : Serializable {
    companion object {
        private const val serialVersionUID = 1L
    }
}

data class AndroidCompilationName(val value: String) : Serializable {
    companion object {
        private const val serialVersionUID = 1L
    }
}

enum class AndroidComponentKind(private val compilationSuffix: String) {
    MAIN(""),
    TEST_FIXTURES("TestFixtures"),
    UNIT_TEST("UnitTest"),
    SCREENSHOT_TEST("ScreenshotTest"),
    ANDROID_TEST("AndroidTest");

    fun compilation(variant: AndroidVariantName): AndroidCompilationName =
        AndroidCompilationName(variant.value + compilationSuffix)

    /** The components whose `internal` declarations this one can use. */
    val friends: Set<AndroidComponentKind>
        get() =
            when (this) {
                MAIN -> emptySet()
                TEST_FIXTURES,
                UNIT_TEST,
                SCREENSHOT_TEST,
                ANDROID_TEST -> setOf(MAIN)
            }
}

/** A declared source directory that no imported component compiles. */
class AndroidUnselectedSource(val sourceSet: String, val scope: AndroidSourceScope, val directory: File) :
    Serializable {
    companion object {
        private const val serialVersionUID = 1L
    }
}

enum class AndroidSourceScope {
    PRODUCTION,
    TEST,
}

sealed interface AndroidDependency : Serializable {
    class Library(val group: String, val name: String, val version: String, val classes: List<File>) : AndroidDependency

    /** A file dependency has no coordinates. */
    class Files(val classes: List<File>) : AndroidDependency

    /** A component of an Android project, by the name that Kast imports it under. */
    class Component(val project: GradleIdentityPath, val compilation: AndroidCompilationName) : AndroidDependency

    /** A project without the Android plugin. */
    class JvmProject(val project: GradleIdentityPath, val part: JvmProjectPart, val artifacts: List<File>) :
        AndroidDependency

    class Unresolved(val name: String, val cause: String) : AndroidDependency
}

enum class JvmProjectPart {
    MAIN,
    TEST_FIXTURES,
}

/** The path of a project in the whole build tree. An included build contributes its own path as the prefix. */
data class GradleIdentityPath(val value: String) : Serializable {
    companion object {
        private const val serialVersionUID = 1L

        /**
         * The Android plugin names the root build `:`. It names an included build by its path, or by its plain name
         * before version 8.2.
         */
        fun of(build: String, project: String): GradleIdentityPath {
            val prefix = build.trim(':')
            val path = project.trim(':')
            return GradleIdentityPath(":" + listOf(prefix, path).filter(String::isNotEmpty).joinToString(":"))
        }
    }
}
