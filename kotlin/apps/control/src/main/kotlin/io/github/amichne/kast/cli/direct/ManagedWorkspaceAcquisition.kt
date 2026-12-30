package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.coordinator.DaemonOperationCall
import io.github.amichne.kast.coordinator.DaemonOperationClient
import io.github.amichne.kast.coordinator.DaemonOperationClientRejection
import io.github.amichne.kast.coordinator.DaemonOperationFailure
import io.github.amichne.kast.coordinator.DaemonOperationProtocolFailure
import io.github.amichne.kast.coordinator.DaemonOperationResult
import io.github.amichne.kast.coordinator.PreparedDirectWorkspace
import io.github.amichne.kast.coordinator.WorkspaceOperationAdmission
import io.github.amichne.kast.distribution.cli.ContainerFailure
import io.github.amichne.kast.distribution.cli.InstalledProductRuntime
import io.github.amichne.kast.distribution.cli.ManagedWorkspaceQuery
import io.github.amichne.kast.distribution.cli.WorkspaceQueryEnvironment
import io.github.amichne.kast.distribution.contract.HostSettingDifference
import io.github.amichne.kast.distribution.contract.HostSettingsComparison
import io.github.amichne.kast.distribution.contract.WorkspaceAdmissionFailure
import io.github.amichne.kast.distribution.contract.WorkspaceConfigurationConflict
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationDisclosure
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationParameter
import io.github.amichne.kast.distribution.contract.gradle.GradleImportEnvironment
import io.github.amichne.kast.distribution.contract.gradle.GradleImportEnvironmentIdentity
import io.github.amichne.kast.distribution.managed.CanonicalRoot
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.wire.presentation.CanonicalJsonDocument
import java.nio.file.Path
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable

/**
 * Explicit caller configuration. [host] selects the retained Host and must agree with a registered workspace; [local]
 * selects output and waiting for one request and never enters a retained binding.
 */
internal class WorkspaceSettings
private constructor(
    private val stated: Map<String, String>,
    val local: Map<String, String>,
    private val delegated: GradleImportEnvironment,
) {
    /**
     * The settings that two callers must share before one joins the other's preparation. The Gradle home is absent:
     * only workspace admission knows the recorded home, so it alone compares the two. The idle shutdown is absent
     * because a Host with another value gives the same answers.
     */
    val host =
        WorkspaceSettingsIdentity(
            stated - GradleImportEnvironment.GRADLE_HOME_VARIABLE - HOST_LIFETIME_KEY,
            delegated.withoutGradleHome().identity,
        )
    val preparationWait: String?
        get() = local[ConfigurationParameter.WORKSPACE_PREPARATION_WAIT.key]

    /** Replaces the service's caller configuration with this overlay; [local] selects the request-local part. */
    fun applyTo(service: Map<String, String>, local: Map<String, String> = this.local): WorkspaceQueryEnvironment =
        WorkspaceQueryEnvironment(
            service.filterKeys { it !in CALLER_CONFIGURATION_KEYS } + stated + local,
            delegated,
        )

    companion object {
        /** Selects the non-secret configuration overlay from one caller's environment. */
        fun explicit(
            environment: Map<String, String>,
            delegated: GradleImportEnvironment? = null,
        ): WorkspaceSettings {
            val explicit = environment.filterKeys { it in CALLER_CONFIGURATION_KEYS }
            return WorkspaceSettings(
                explicit.filterKeys { it !in REQUEST_LOCAL_KEYS },
                explicit.filterKeys { it in REQUEST_LOCAL_KEYS },
                delegated
                    ?: when (
                        val admitted =
                            GradleImportEnvironment.admit(
                                environment[GradleImportEnvironment.VARIABLES_SETTING].orEmpty(),
                                "",
                                environment,
                            )
                    ) {
                        is Refinement.Rejected -> GradleImportEnvironment.Empty
                        is Refinement.Refined -> admitted.value
                    },
            )
        }
    }
}

internal data class WorkspaceSettingsIdentity(
    val values: Map<String, String>,
    val delegated: GradleImportEnvironmentIdentity,
)

/**
 * The Host selection that one admitted lease resolves to. Request-local output and wait settings are excluded. The idle
 * shutdown is excluded too: a running Host keeps its value until it stops, and the next launch reads the new one.
 */
@ConsistentCopyVisibility
internal data class WorkspaceHostIdentity
private constructor(
    val home: Path,
    val environment: Map<String, String>,
    val delegated: GradleImportEnvironmentIdentity,
) {
    companion object {
        /** [requested] is the complete Host environment of one request; only its Host-selecting part is retained. */
        fun of(
            home: Path,
            requested: Map<String, String>,
            delegated: GradleImportEnvironmentIdentity = GradleImportEnvironment.Empty.identity,
        ): WorkspaceHostIdentity =
            WorkspaceHostIdentity(
                home,
                requested.filterKeys { it !in REQUEST_LOCAL_KEYS && it != HOST_LIFETIME_KEY },
                delegated,
            )
    }
}

/**
 * One prepared Host binding. It retains Host authority and owns no workspace lease. [readiness] inspects the exact
 * retained project target without a semantic call.
 */
internal class PreparedWorkspaceBinding(
    val identity: WorkspaceHostIdentity,
    private val client: DaemonOperationClient,
    private val readiness: () -> Refinement<Unit, DaemonOperationFailure>,
    val authority: PreparedDirectWorkspace? = null,
    private val owner: AutoCloseable,
) : AutoCloseable {
    /** A workspace wait reports success only after the current Host confirms this exact retained project target. */
    fun execute(root: CanonicalRoot, operation: DaemonOperationCall): DaemonOperationResult =
        if (operation != DaemonOperationCall.PrepareWorkspace) client.read(root, operation)
        else
            when (val current = readiness()) {
                is Refinement.Rejected -> rejectedOperation(current.failure)
                is Refinement.Refined -> preparedWorkspace
            }

    override fun close() = owner.close()
}

@Serializable internal data class PreparedWorkspaceDocument(@Required val ready: Boolean = true)

private val preparedWorkspace =
    DaemonOperationResult.Complete(
        CanonicalJsonDocument.generated(PreparedWorkspaceDocument.serializer()).create(PreparedWorkspaceDocument())
    )

/** Installed workspace effects behind the coordinator registry. Every lease belongs to one preparation or request. */
internal interface ManagedWorkspaceAcquisition {
    /** Opens a preparation-scoped lease, prepares one Host binding, and closes that lease before returning. */
    fun prepare(
        root: CanonicalRoot,
        environment: WorkspaceQueryEnvironment,
    ): Refinement<PreparedWorkspaceBinding, DaemonOperationFailure>

    /** Runs [action] under one request-scoped lease of an existing workspace generation. */
    fun <T> withRequestLease(
        root: CanonicalRoot,
        environment: WorkspaceQueryEnvironment,
        expected: WorkspaceHostIdentity,
        action: () -> T,
    ): Refinement<T, DaemonOperationFailure>

    /** Executes one existing-authority operation with its own lease and client. It never prepares a Host. */
    fun existing(
        root: CanonicalRoot,
        environment: WorkspaceQueryEnvironment,
        operation: DaemonOperationCall,
        expected: WorkspaceHostIdentity?,
    ): DaemonOperationResult
}

internal class InstalledWorkspaceAcquisition(private val context: InstalledClientContext) :
    ManagedWorkspaceAcquisition {
    private val product by lazy { InstalledProductRuntime.admit(context.installation) }

    override fun prepare(
        root: CanonicalRoot,
        environment: WorkspaceQueryEnvironment,
    ): Refinement<PreparedWorkspaceBinding, DaemonOperationFailure> {
        val workspace =
            when (val opened = open(root, environment, WorkspaceOperationAdmission.PREPARE)) {
                is Refinement.Rejected -> return Refinement.Rejected(opened.failure.daemonFailure())
                is Refinement.Refined -> opened.value
            }
        return workspace.use {
            admitInstallation()?.let {
                return@use Refinement.Rejected(it)
            }
            when (val selected = ManagedToolClient.admit(root, workspace, WorkspaceOperationAdmission.PREPARE)) {
                is Refinement.Rejected -> Refinement.Rejected(selected.failure.daemonFailure())
                is Refinement.Refined -> {
                    val authority = checkNotNull(selected.value.prepared)
                    Refinement.Refined(
                        PreparedWorkspaceBinding(
                            workspace.hostIdentity(),
                            selected.value.capabilities.read,
                            authority::confirmReady,
                            authority,
                            selected.value,
                        )
                    )
                }
            }
        }
    }

    override fun <T> withRequestLease(
        root: CanonicalRoot,
        environment: WorkspaceQueryEnvironment,
        expected: WorkspaceHostIdentity,
        action: () -> T,
    ): Refinement<T, DaemonOperationFailure> {
        val workspace =
            when (val opened = open(root, environment, WorkspaceOperationAdmission.EXISTING_AUTHORITY)) {
                is Refinement.Rejected -> return Refinement.Rejected(opened.failure.daemonFailure())
                is Refinement.Refined -> opened.value
            }
        return workspace.use {
            admitInstallation()?.let {
                return@use Refinement.Rejected(it)
            }
            workspace.hostIdentity().conflictWith(root, expected)?.let {
                return@use Refinement.Rejected(it)
            }
            Refinement.Refined(action())
        }
    }

    override fun existing(
        root: CanonicalRoot,
        environment: WorkspaceQueryEnvironment,
        operation: DaemonOperationCall,
        expected: WorkspaceHostIdentity?,
    ): DaemonOperationResult {
        val workspace =
            when (val opened = open(root, environment, WorkspaceOperationAdmission.EXISTING_AUTHORITY)) {
                is Refinement.Rejected -> return rejectedOperation(opened.failure.daemonFailure())
                is Refinement.Refined -> opened.value
            }
        return workspace.use {
            admitInstallation()?.let {
                return@use rejectedOperation(it)
            }
            if (expected != null)
                workspace.hostIdentity().conflictWith(root, expected)?.let {
                    return@use rejectedOperation(it)
                }
            when (
                val selected = ManagedToolClient.admit(root, workspace, WorkspaceOperationAdmission.EXISTING_AUTHORITY)
            ) {
                is Refinement.Rejected -> rejectedOperation(selected.failure.daemonFailure())
                is Refinement.Refined -> selected.value.use { it.capabilities.read.read(root, operation) }
            }
        }
    }

    private fun open(
        root: CanonicalRoot,
        environment: WorkspaceQueryEnvironment,
        admission: WorkspaceOperationAdmission,
    ): Refinement<ManagedWorkspaceQuery, WorkspaceAdmissionFailure> =
        when (val admitted = product) {
            is Refinement.Rejected -> admitted
            is Refinement.Refined ->
                when (admission) {
                    WorkspaceOperationAdmission.PREPARE ->
                        ManagedWorkspaceQuery.open(admitted.value, root, environment, WorkspaceSeedHost)
                    WorkspaceOperationAdmission.RUNNING_HOST,
                    WorkspaceOperationAdmission.EXISTING_AUTHORITY ->
                        ManagedWorkspaceQuery.openExisting(admitted.value, root, environment)
                }
        }

    /** The workspace lease excludes retirement; the Control is rechecked after acquiring it. */
    private fun admitInstallation(): DaemonOperationFailure? =
        if (context.observe() == InstalledToolAdmission.AVAILABLE) null
        else DaemonOperationFailure.Protocol(DaemonOperationProtocolFailure.LIFECYCLE_TRANSITION)
}

private fun ManagedWorkspaceQuery.hostIdentity(): WorkspaceHostIdentity =
    WorkspaceHostIdentity.of(home, requestedHost.environment, requestedHost.delegated)

private fun WorkspaceAdmissionFailure.daemonFailure(): DaemonOperationFailure.ManagedWorkspace =
    when (this) {
        is ContainerFailure -> DaemonOperationFailure.ManagedWorkspace(this)
        is WorkspaceConfigurationConflict -> DaemonOperationFailure.ManagedWorkspace(this)
    }

/** This request's identity against the [expected] one of the prepared Host for [workspace]. */
internal fun WorkspaceHostIdentity.conflictWith(
    workspace: CanonicalRoot,
    expected: WorkspaceHostIdentity,
): DaemonOperationFailure.ManagedWorkspace? {
    if (this == expected) return null
    val conflict =
        hostSettingsConflict(
            HostSettingsComparison.PREPARED,
            workspace,
            requested = environment,
            prepared = expected.environment,
            homeChanged = home != expected.home,
            delegatedChanged = delegated != expected.delegated,
        )
    return DaemonOperationFailure.ManagedWorkspace(conflict)
}

internal fun hostSettingsConflict(
    stage: HostSettingsComparison,
    workspace: CanonicalRoot,
    requested: Map<String, String>,
    prepared: Map<String, String>,
    homeChanged: Boolean,
    delegatedChanged: Boolean,
): WorkspaceConfigurationConflict.HostSettings {
    val changed = (requested.keys + prepared.keys).filter { requested[it] != prepared[it] }
    val named = changed.filter { it in CALLER_CONFIGURATION_KEYS }.sorted()
    val differences = buildList {
        if (homeChanged) add("workspaceHome")
        addAll(named)
        if (changed.any { it !in CALLER_CONFIGURATION_KEYS }) add("processEnvironment")
        if (delegatedChanged) add("gradleImportEnvironmentIdentity")
    }
    val values =
        named.filter { it in PUBLIC_CONFIGURATION_KEYS }.map { HostSettingDifference(it, prepared[it], requested[it]) }
    return WorkspaceConfigurationConflict.HostSettings(stage, differences, workspace.path.toString(), values)
}

internal fun ManagedToolFailure.daemonFailure(): DaemonOperationFailure =
    when (this) {
        is ManagedToolFailure.Workspace -> DaemonOperationFailure.ManagedWorkspace(reason)
        is ManagedToolFailure.Preparation -> reason
    }

internal fun rejectedOperation(failure: DaemonOperationFailure): DaemonOperationResult =
    DaemonOperationResult.Rejected(DaemonOperationClientRejection.Server(failure))

private val CALLER_CONFIGURATION_KEYS =
    ConfigurationParameter.entries
        .filter { it.declaration().disclosure != ConfigurationDisclosure.SECRET_PRESENCE }
        .map { it.key }
        .toSet()

private val PUBLIC_CONFIGURATION_KEYS =
    ConfigurationParameter.entries
        .filter { it.declaration().disclosure == ConfigurationDisclosure.PUBLIC }
        .map { it.key }
        .toSet()

private val REQUEST_LOCAL_KEYS =
    setOf(ConfigurationParameter.WORKSPACE_PREPARATION_WAIT.key, ConfigurationParameter.DEBUG.key)

/** Decides only when a Host stops itself. It reaches each Host launch and never selects or rejects a running Host. */
private val HOST_LIFETIME_KEY = ConfigurationParameter.HOST_IDLE_SHUTDOWN.key
