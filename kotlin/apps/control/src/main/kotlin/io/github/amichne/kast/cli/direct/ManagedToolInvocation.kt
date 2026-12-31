package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.cli.CliBoundaryExitStatus
import io.github.amichne.kast.cli.CliExit
import io.github.amichne.kast.cli.CliFailureCause
import io.github.amichne.kast.cli.ide.HostCliCapabilities
import io.github.amichne.kast.coordinator.DaemonOperationClient
import io.github.amichne.kast.coordinator.DaemonOperationClientRejection
import io.github.amichne.kast.coordinator.DaemonOperationFailure
import io.github.amichne.kast.coordinator.DirectWorkspaceOperationClient
import io.github.amichne.kast.coordinator.PreparedDirectWorkspace
import io.github.amichne.kast.coordinator.WorkspaceOperationAdmission
import io.github.amichne.kast.coordinator.directWorkspaceOperationClient
import io.github.amichne.kast.coordinator.runtime.WorkspaceDemandCause
import io.github.amichne.kast.distribution.cli.ContainerFailure
import io.github.amichne.kast.distribution.cli.ControlStage
import io.github.amichne.kast.distribution.cli.ControlStageTrace
import io.github.amichne.kast.distribution.cli.ManagedWorkspaceQuery
import io.github.amichne.kast.distribution.managed.CanonicalRoot
import io.github.amichne.kast.distribution.managed.FilesystemCanonicalRootDiscovery
import io.github.amichne.kast.kernel.ElapsedTimeAllowance
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.GradleJvmRejection
import io.github.amichne.kast.protocol.contract.GradleJvmRejectionReason
import io.github.amichne.kast.protocol.contract.GradleJvmSource
import io.github.amichne.kast.protocol.wire.presentation.CanonicalJsonDocument
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable

internal sealed interface ManagedToolFailure {
    data class Workspace(val reason: ContainerFailure) : ManagedToolFailure

    data class Preparation(val reason: DaemonOperationFailure) : ManagedToolFailure
}

internal class ManagedToolClient
private constructor(
    private val owner: DirectWorkspaceOperationClient,
    val capabilities: HostCliCapabilities,
    val prepared: PreparedDirectWorkspace?,
) : AutoCloseable {
    override fun close() = owner.close()

    companion object {
        fun admit(
            root: CanonicalRoot,
            workspace: ManagedWorkspaceQuery,
            admission: WorkspaceOperationAdmission,
        ): Refinement<ManagedToolClient, ManagedToolFailure> =
            when (admission) {
                WorkspaceOperationAdmission.RUNNING_HOST,
                WorkspaceOperationAdmission.EXISTING_AUTHORITY ->
                    Refinement.Refined(existing(workspace.home, workspace.environment))
                WorkspaceOperationAdmission.PREPARE ->
                    when (
                        val prepared = workspace.prepare { remaining ->
                            ControlStageTrace.observeRefinement(ControlStage.WORKSPACE_PREPARATION) {
                                prepare(root, workspace.home, workspace.environment, remaining)
                            }
                        }
                    ) {
                        is Refinement.Rejected -> Refinement.Rejected(ManagedToolFailure.Workspace(prepared.failure))
                        is Refinement.Refined -> prepared.value
                    }
            }

        private fun existing(home: Path, environment: Map<String, String>): ManagedToolClient {
            val owner = directWorkspaceOperationClient(home, environment)
            return compose(owner, owner)
        }

        private fun prepare(
            root: CanonicalRoot,
            home: Path,
            environment: Map<String, String>,
            remaining: ElapsedTimeAllowance,
        ): Refinement<ManagedToolClient, ManagedToolFailure> {
            val bounded =
                environment +
                    ("KAST_WORKSPACE_PREPARATION_WAIT" to
                        when (remaining) {
                            is ElapsedTimeAllowance.Bounded -> remaining.limit.value.toString()
                            ElapsedTimeAllowance.Unlimited -> "indefinite"
                        })
            val owner = directWorkspaceOperationClient(home, bounded)
            var transferred = false
            try {
                return when (val prepared = runBlocking { owner.prepared(root) }) {
                    is Refinement.Rejected -> Refinement.Rejected(ManagedToolFailure.Preparation(prepared.failure))
                    is Refinement.Refined -> {
                        val client = compose(owner, prepared.value.client, prepared.value)
                        transferred = true
                        Refinement.Refined(client)
                    }
                }
            } finally {
                if (!transferred) owner.close()
            }
        }

        private fun compose(
            owner: DirectWorkspaceOperationClient,
            read: DaemonOperationClient,
            prepared: PreparedDirectWorkspace? = null,
        ) = ManagedToolClient(owner, HostCliCapabilities(FilesystemCanonicalRootDiscovery, read), prepared)
    }
}

internal fun managedWorkspaceRejected(rejection: DaemonOperationFailure.ManagedWorkspace): CliExit.BoundaryRejected =
    CliExit.BoundaryRejected(
        CliBoundaryExitStatus.RUNTIME,
        managedWorkspaceRejection.create(
            ManagedWorkspaceRejection(
                rejection.reason,
                rejection.conflict?.recovery() ?: containerRecovery(rejection.reason),
                rejection.conflict?.publicConflict(),
            )
        ),
        CliFailureCause.Runtime(DaemonOperationClientRejection.Server(rejection)),
    )

internal const val MISSING_GRADLE_HOME_RECOVERY =
    "Create the directory GRADLE_USER_HOME names, or unset GRADLE_USER_HOME."

private fun containerRecovery(reason: ContainerFailure): String? =
    when (reason) {
        ContainerFailure.RUNTIME_UNAVAILABLE -> "kast upgrade --repair"
        ContainerFailure.INVALID_GRADLE_HOME -> MISSING_GRADLE_HOME_RECOVERY
        ContainerFailure.BASELINE_INCOMPLETE -> "kast workspace prepare"
        ContainerFailure.INVALID_NAME,
        ContainerFailure.INVALID_ID,
        ContainerFailure.INVALID_WORKSPACE,
        ContainerFailure.UNSUPPORTED_PLATFORM,
        ContainerFailure.NOT_FOUND,
        ContainerFailure.AMBIGUOUS_WORKSPACE,
        ContainerFailure.NAME_EXISTS,
        ContainerFailure.WORKSPACE_EXISTS,
        ContainerFailure.INVALID_RECORD,
        ContainerFailure.FOREIGN_STATE,
        ContainerFailure.FILESYSTEM_UNAVAILABLE,
        ContainerFailure.FENCE_REJECTED,
        ContainerFailure.BUSY,
        ContainerFailure.LEASE_CLOSED,
        ContainerFailure.PREPARATION_WAIT_EXPIRED,
        ContainerFailure.INVALID_CONFIGURATION,
        ContainerFailure.CONFIGURATION_CONFLICT,
        ContainerFailure.CAPACITY_EXCEEDED,
        ContainerFailure.STOPPED,
        ContainerFailure.RUNTIME_MISMATCH,
        ContainerFailure.INVALID_ARCHIVE,
        ContainerFailure.DIGEST_MISMATCH,
        ContainerFailure.DOWNLOAD_FAILED,
        ContainerFailure.PREPARATION_FAILED,
        ContainerFailure.SHUTDOWN_FAILED,
        ContainerFailure.PROFILE_LOCK_UNPROVEN,
        ContainerFailure.EDIT_UNFINISHED,
        ContainerFailure.CANCELLED_INTERRUPT,
        ContainerFailure.CANCELLED_TERMINATE -> null
    }

internal fun managedPreparationRejected(failure: DaemonOperationFailure): CliExit.BoundaryRejected =
    CliExit.BoundaryRejected(
        CliBoundaryExitStatus.RUNTIME,
        managedPreparationRejection.create(
            ManagedPreparationRejection(failure.publicFailure(), failure.lifecycleRecovery())
        ),
        CliFailureCause.Runtime(DaemonOperationClientRejection.Server(failure)),
    )

private fun DaemonOperationFailure.lifecycleRecovery(): String? {
    val lifecycle = (this as? DaemonOperationFailure.Workspace)?.cause as? WorkspaceDemandCause.Lifecycle ?: return null
    return lifecycle.gradleJvm?.recovery() ?: lifecycle.gradleImport?.recovery() ?: lifecycle.reason.recovery()
}

private fun GradleJvmRejection.recovery(): String {
    val setting =
        when (source) {
            GradleJvmSource.LOCAL_PROPERTY -> "java.home in .gradle/config.properties"
            GradleJvmSource.GRADLE_PROPERTY,
            GradleJvmSource.DISCOVERY -> "org.gradle.java.home in gradle.properties"
        }
    return when (reason) {
        GradleJvmRejectionReason.DECLARED_HOME_INVALID ->
            "Set $setting to a full JDK directory containing bin/java and bin/javac."
        GradleJvmRejectionReason.DECLARED_JAVA_UNSUPPORTED ->
            "Set $setting to a JDK version supported by this project's Gradle wrapper."
        GradleJvmRejectionReason.NO_COMPATIBLE_LOCAL_JDK ->
            "No compatible local JDK was found. Install a JDK supported by the Gradle wrapper or set $setting."
        GradleJvmRejectionReason.AMBIGUOUS_SDK_REGISTRATION ->
            "Multiple SDKs name the same JDK. Set $setting to select a compatible JDK explicitly."
        GradleJvmRejectionReason.SDK_NAME_CONFLICT ->
            "An SDK name is already in use. Set $setting to select a compatible JDK explicitly."
        GradleJvmRejectionReason.HOME_NOT_INSPECTED ->
            "Kast could not inspect the JDK. Check that $setting identifies a readable JDK directory."
    }
}

@Serializable
private data class ManagedWorkspaceRejection(
    val failure: ContainerFailure,
    val recovery: String?,
    val conflict: PublicConfigurationConflict?,
    @Required val status: String = "REJECTED",
    @Required val boundary: String = "MANAGED_WORKSPACE",
)

@Serializable
private data class ManagedPreparationRejection(
    val failure: PublicPreparationFailure,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER) val recovery: String? = null,
    @Required val status: String = "REJECTED",
    @Required val boundary: String = "MANAGED_PREPARATION",
)

private val managedWorkspaceRejection = CanonicalJsonDocument.generated(ManagedWorkspaceRejection.serializer())
private val managedPreparationRejection = CanonicalJsonDocument.generated(ManagedPreparationRejection.serializer())

/** The managed boundary documents that Control can deliver inside REJECTED_DOCUMENT. */
internal val managedRejectionSerializers: List<KSerializer<*>> =
    listOf(ManagedWorkspaceRejection.serializer(), ManagedPreparationRejection.serializer())
