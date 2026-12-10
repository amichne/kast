package io.github.amichne.kast.distribution.cli

import java.nio.file.Path
import kotlin.system.exitProcess

@Suppress("CognitiveComplexMethod", "CyclomaticComplexMethod", "LongMethod", "ThrowsCount")
internal fun perform(command: ManagementCommand) {
    val environment = System.getenv()
    if (command is ManagementCommand.PublicQuery) {
        exitProcess(runInstalledPublicQuery(command.arguments, Path.of("").toAbsolutePath(), environment))
    }
    val home = environment["HOME"] ?: throw ManagementRejected("environment", "HOME is unavailable")
    val root =
        when (val resolved = resolveManagementRoot(environment)) {
            is ManagementRootResolution.Selected -> resolved.root
            is ManagementRootResolution.Rejected -> throw ManagementRejected("environment", resolved.failure.reason)
        }
    when (command) {
        is ManagementCommand.PublicQuery -> error("Public query dispatch already returned")
        is ManagementCommand.Config -> publishWorkspaceConfig(root, command, environment)
        is ManagementCommand.Status -> printManagementStatus(root, command.json, command.scope)
        is ManagementCommand.Stop -> executeWorkspaceStop(root, command, environment)
        is ManagementCommand.IndexExport -> executeIndexExport(root, command, environment)
        is ManagementCommand.IndexImport -> executeIndexImport(root, command, environment)
        is ManagementCommand.InstallSkill ->
            presentProvisioning(exportCliSkill(root, Path.of(command.output ?: ".agents/skills")), command.json)
        is ManagementCommand.Versions -> printSelectableBuilds(command.json)
        is ManagementCommand.Upgrade -> upgradeSelectedBuild(root, Path.of(home), command, environment)
        ManagementCommand.Uninstall ->
            uninstallInstallation(root, Path.of(home), present = ::println, environment = environment)
        is ManagementCommand.ForceUninstall -> {
            val scope =
                when (val admitted = PublicResetScope.admit(root, environment)) {
                    is PublicResetAdmission.Admitted -> admitted.scope
                    is PublicResetAdmission.Rejected -> throw ManagementRejected("public-reset", admitted.failure.name)
                }
            when (presentForceReset(resetPublicInstallation(scope), command.json)) {
                ForceResetExit.COMPLETE -> Unit
                ForceResetExit.INCOMPLETE -> exitProcess(1)
            }
        }
        ManagementCommand.Version -> println(MANAGEMENT_VERSION)
        ManagementCommand.Help -> Unit
    }
}
