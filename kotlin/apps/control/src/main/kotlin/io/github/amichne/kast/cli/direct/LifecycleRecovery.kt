package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.protocol.contract.EDIT_RESTORE_COMMAND
import io.github.amichne.kast.protocol.contract.GradleImportFailureCause
import io.github.amichne.kast.protocol.contract.GradleImportRejection
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure

/** The next action for a failure that carries no evidence of its own; absent where the reason alone names none. */
internal fun IdeLifecycleFailure.recovery(): String? =
    when (this) {
        IdeLifecycleFailure.IMPORT_FAILED -> UNEXPLAINED_IMPORT_RECOVERY
        IdeLifecycleFailure.GRADLE_DISTRIBUTION_UNAVAILABLE -> MISSING_WRAPPER_RECOVERY
        IdeLifecycleFailure.MUTATION_RECOVERY_REQUIRED ->
            "An edit did not finish. Run $EDIT_RESTORE_COMMAND in the workspace, then repeat the command."
        IdeLifecycleFailure.LAUNCH_FAILED -> FAILED_LAUNCH_RECOVERY
        IdeLifecycleFailure.MODEL_RELOAD_REQUIRED,
        IdeLifecycleFailure.HOST_UNAVAILABLE,
        IdeLifecycleFailure.EXCHANGE_DEADLINE_EXCEEDED,
        IdeLifecycleFailure.PLUGIN_UNAVAILABLE,
        IdeLifecycleFailure.SELECTED_IDE_UNAVAILABLE,
        IdeLifecycleFailure.LAUNCH_METADATA_UNAVAILABLE,
        IdeLifecycleFailure.LAUNCH_METADATA_INVALID,
        IdeLifecycleFailure.LAUNCHER_MISSING,
        IdeLifecycleFailure.LAUNCHER_AMBIGUOUS,
        IdeLifecycleFailure.LAUNCHER_INVALID,
        IdeLifecycleFailure.LAUNCH_EXECUTABLE_UNAVAILABLE,
        IdeLifecycleFailure.INVALID_REQUEST,
        IdeLifecycleFailure.WRONG_HOST,
        IdeLifecycleFailure.STALE_PROJECT,
        IdeLifecycleFailure.UNKNOWN_OPERATION,
        IdeLifecycleFailure.REQUEST_CONFLICT,
        IdeLifecycleFailure.CAPACITY,
        IdeLifecycleFailure.PROJECT_BUSY,
        IdeLifecycleFailure.OTHER_CLIENTS,
        IdeLifecycleFailure.USER_AUTHORIZATION_REQUIRED,
        IdeLifecycleFailure.UNSAVED_DOCUMENTS,
        IdeLifecycleFailure.TRUST_REQUIRED,
        IdeLifecycleFailure.UNLINKED_BUILD,
        IdeLifecycleFailure.GRADLE_JVM_UNAVAILABLE,
        IdeLifecycleFailure.CANCELLED,
        IdeLifecycleFailure.DISPOSED,
        IdeLifecycleFailure.SHUTDOWN,
        IdeLifecycleFailure.OPEN_FAILED,
        IdeLifecycleFailure.CLOSE_VETOED,
        IdeLifecycleFailure.CLOSE_RETIREMENT_PENDING,
        IdeLifecycleFailure.PLATFORM_UNAVAILABLE,
        IdeLifecycleFailure.HOST_IDENTITY_MISMATCH,
        IdeLifecycleFailure.UNSUPPORTED_PROTOCOL,
        IdeLifecycleFailure.CAPABILITY_MISMATCH,
        IdeLifecycleFailure.COMPATIBILITY_REJECTED,
        IdeLifecycleFailure.UNSUPPORTED_PLATFORM_LINE,
        IdeLifecycleFailure.UNSUPPORTED_HOST_MODE,
        IdeLifecycleFailure.DEADLINE_EXCEEDED,
        IdeLifecycleFailure.HOST_FENCED -> null
    }

/** The next action after a failed Gradle import. The reply already holds the cause, its message and the log path. */
internal fun GradleImportRejection.recovery(): String =
    when (cause) {
        GradleImportFailureCause.BUILD_FAILED ->
            location?.let { "Fix the build at ${it.file}:${it.line}, then repeat the command. $GRADLE_CHECK" }
                ?: "Fix the Gradle build, then repeat the command. $GRADLE_CHECK"
        GradleImportFailureCause.PARTIAL_MODEL ->
            "Fix the reported sync error, then repeat the command. To pass an environment variable such as " +
                "ANDROID_HOME to Gradle, name it in KAST_GRADLE_IMPORT_VARIABLES. $GRADLE_CHECK"
        GradleImportFailureCause.ROOT_MODULE_MISSING ->
            "Fix the root build script and settings file, then repeat the command. $GRADLE_CHECK"
        GradleImportFailureCause.NETWORK_UNREACHABLE ->
            "Restore the connection, or set the proxy in gradle.properties in the workspace Gradle home, then repeat " +
                "the command. $GRADLE_HOME"
        GradleImportFailureCause.TLS_REJECTED ->
            "Set systemProp.javax.net.ssl.trustStore in gradle.properties in the workspace Gradle home to a trust " +
                "store that holds the server's certificate, then repeat the command. $GRADLE_HOME"
        GradleImportFailureCause.SOURCE_MODEL_REJECTED ->
            "Kast cannot read this build. Report failure.cause.gradle_import.message as a Kast issue."
        GradleImportFailureCause.IMPORT_EXCEPTION ->
            "Read the Host log that failure.cause.gradle_import.log names. $GRADLE_CHECK"
    }

private const val UNEXPLAINED_IMPORT_RECOVERY =
    "Read state/log/idea.log in the workspace directory that kast status --json names."

private const val FAILED_LAUNCH_RECOVERY =
    "Read the end of state/launcher.log in the workspace directory that kast status --json names, then repeat the " +
        "command."

private const val MISSING_WRAPPER_RECOVERY =
    "Add gradle/wrapper/gradle-wrapper.properties with a distributionUrl, for example with gradle wrapper, then " +
        "repeat the command."

private const val GRADLE_CHECK = "To see the full Gradle error, run ./gradlew help in the project."
private const val GRADLE_HOME = "kast status --json names that directory as gradleHome."
