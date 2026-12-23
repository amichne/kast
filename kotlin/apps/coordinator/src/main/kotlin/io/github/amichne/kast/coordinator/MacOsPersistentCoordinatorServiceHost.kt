package io.github.amichne.kast.coordinator

import io.github.amichne.kast.kernel.Refinement
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit

/** Product-level deadline proof: every enclosing budget strictly contains its child phases. */
internal object CoordinatorServiceStartupBudgets {
    // Kast version + schema (20s), Codex version + schema (60s), upstream UDS (10s).
    val admittedChildPhasesNanos: Long =
        TimeUnit.MILLISECONDS.toNanos(CoordinatorOperationalLimits.serviceChildPhases.value)
    val hostTimeoutNanos: Long = TimeUnit.MILLISECONDS.toNanos(CoordinatorOperationalLimits.serviceStartup.value)
    val retirementTimeoutNanos: Long =
        TimeUnit.MILLISECONDS.toNanos(CoordinatorOperationalLimits.serviceRetirement.value)
    val lockTimeoutNanos: Long = TimeUnit.MILLISECONDS.toNanos(CoordinatorOperationalLimits.serviceStartLock.value)

    init {
        require(admittedChildPhasesNanos < hostTimeoutNanos)
        require(hostTimeoutNanos + retirementTimeoutNanos < lockTimeoutNanos)
    }
}

/** launchd-owned start of the semantic coordinator in the user's gui domain. */
internal class MacOsPersistentCoordinatorServiceHost(
    private val launchctl: LaunchctlInvoker = JdkCoordinatorLaunchctlInvoker,
    private val semanticJob: (String) -> String? = ::readSemanticLaunchdJob,
) : PersistentCoordinatorServiceHost {
    override fun submitSemantic(command: SemanticServiceLaunch): Refinement<Unit, PersistentCoordinatorServiceFailure> =
        CoordinatorServiceStartLock.submitSemantic(command) { submitSemanticExclusively(command) }

    private fun submitSemanticExclusively(
        command: SemanticServiceLaunch
    ): Refinement<Unit, PersistentCoordinatorServiceFailure> {
        val existing =
            launchctl.invoke(
                listOf(LAUNCHCTL_EXECUTABLE, "list", command.label),
                LaunchctlExitContract.CompletionOrAbsent(LAUNCHCTL_SERVICE_NOT_FOUND),
            )
        val result =
            when (existing) {
                LaunchctlInvocation.Absent ->
                    submitLaunchdJob(
                        command.state.resolve("semantic-service.plist"),
                        command.home,
                        CoordinatorLaunchdServiceDocument.renderSemantic(command),
                    )
                LaunchctlInvocation.Completed -> kickstartSemanticJob(command)
                else -> existing
            }
        return when (result) {
            LaunchctlInvocation.Completed -> Refinement.Refined(Unit)
            LaunchctlInvocation.Interrupted -> Refinement.Rejected(PersistentCoordinatorServiceFailure.INTERRUPTED)
            LaunchctlInvocation.TimedOut -> Refinement.Rejected(PersistentCoordinatorServiceFailure.LAUNCHCTL_TIMED_OUT)
            LaunchctlInvocation.Absent,
            LaunchctlInvocation.Rejected ->
                Refinement.Rejected(PersistentCoordinatorServiceFailure.SERVICE_SUBMISSION_REJECTED)
        }
    }

    private fun submitLaunchdJob(plist: Path, home: Path, document: String): LaunchctlInvocation =
        try {
            if (Files.isSymbolicLink(plist)) return LaunchctlInvocation.Rejected
            val temporary = Files.createTempFile(plist.parent, ".service-", ".plist")
            try {
                Files.writeString(temporary, document)
                Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rw-------"))
                Files.move(
                    temporary,
                    plist,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
            } finally {
                Files.deleteIfExists(temporary)
            }
            val uid = Files.getAttribute(home, "unix:uid") as? Number ?: return LaunchctlInvocation.Rejected
            launchctl.invoke(
                listOf(LAUNCHCTL_EXECUTABLE, "bootstrap", "gui/${uid.toLong()}", plist.toString()),
                LaunchctlExitContract.CompletionOnly,
            )
        } catch (_: IOException) {
            LaunchctlInvocation.Rejected
        } catch (_: SecurityException) {
            LaunchctlInvocation.Rejected
        }

    private fun kickstartSemanticJob(command: SemanticServiceLaunch): LaunchctlInvocation =
        try {
            val uid = Files.getAttribute(command.home, "unix:uid") as? Number ?: return LaunchctlInvocation.Rejected
            val target = "gui/${uid.toLong()}/${command.label}"
            val job = semanticJob(target) ?: return LaunchctlInvocation.Rejected
            if (!ownsSemanticLaunchdJob(job, target, command)) return LaunchctlInvocation.Rejected
            launchctl.invoke(
                listOf(LAUNCHCTL_EXECUTABLE, "kickstart", target),
                LaunchctlExitContract.CompletionOnly,
            )
        } catch (_: IOException) {
            LaunchctlInvocation.Rejected
        } catch (_: SecurityException) {
            LaunchctlInvocation.Rejected
        }

    private companion object {
        const val LAUNCHCTL_EXECUTABLE = "/bin/launchctl"
        const val LAUNCHCTL_SERVICE_NOT_FOUND = 113
    }
}

private object JdkCoordinatorLaunchctlInvoker : LaunchctlInvoker {
    override fun invoke(
        arguments: List<String>,
        exitContract: LaunchctlExitContract,
    ): LaunchctlInvocation {
        if (System.getProperty("os.name") != "Mac OS X") return LaunchctlInvocation.Rejected
        return invokeServiceSupervisor(arguments, exitContract)
    }
}
