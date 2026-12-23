package io.github.amichne.kast.coordinator.runtime

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

internal interface DaemonSessions {
    val upgrades: DaemonUpgradeControl
        get() = DaemonUpgradeControl.Unavailable

    fun upgradeBlockers(): Set<UpgradeBlocker> = emptySet()

    fun inspectSessions(): DaemonSessionInspection
}

internal object UnavailableDaemonSessions : DaemonSessions {
    override fun inspectSessions(): DaemonSessionInspection = DaemonSessionInspection.Pending
}

/** The semantic coordinator hosts no client sessions; it owns only the daemon upgrade gate. */
internal class CoordinatorSessions : DaemonSessions {
    override val upgrades = DaemonUpgradeGate()

    override fun inspectSessions(): DaemonSessionInspection = DaemonSessionInspection.Pending
}

@Serializable
internal sealed interface DaemonSessionInspection {
    @Serializable @SerialName("pending") data object Pending : DaemonSessionInspection

    @Serializable @SerialName("rejected") data object Rejected : DaemonSessionInspection

    @Serializable @SerialName("closed") data object Closed : DaemonSessionInspection

    @Serializable
    @SerialName("prepared")
    data class Prepared(
        val connections: List<DaemonConnectionDocument>,
        val tasks: List<DaemonTaskDocument>,
    ) : DaemonSessionInspection
}

@Serializable internal data class DaemonConnectionDocument(val id: String, val client: String)

@Serializable
internal data class DaemonTaskDocument(
    val threadId: String,
    val controller: String?,
    val controllerLease: String?,
    val activity: DaemonTaskActivity,
    val pendingRequests: Int,
)

@Serializable
internal enum class DaemonTaskActivity {
    IDLE,
    ACTIVE,
    RECONCILIATION_REQUIRED,
}
