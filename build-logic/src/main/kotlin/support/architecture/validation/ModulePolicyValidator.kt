package support.architecture

import java.util.Collections

enum class ModuleCost {
    HOST_NEUTRAL,
    BOUNDED_READ,
    PHYSICAL_EFFECT,
    RUNTIME_ORCHESTRATION,
}

enum class ModuleRoleConvention(
    val role: ModuleRole,
    val pluginId: String,
) {
    KERNEL(ModuleRole.KERNEL, "kast.role.kernel"),
    CONTRACT(ModuleRole.CONTRACT, "kast.role.contract"),
    SPI(ModuleRole.SPI, "kast.role.spi"),
    SERVICE(ModuleRole.SERVICE, "kast.role.service"),
    IDE_READ_ONLY(ModuleRole.IDE_READ_ONLY, "kast.role.ide-read-only"),
    IDE_HOST(ModuleRole.IDE_HOST, "kast.role.ide-host"),
    GRADLE_MODEL(ModuleRole.GRADLE_MODEL_ADAPTER, "kast.role.gradle-model"),
    INTELLIJ_READ(ModuleRole.INTELLIJ_READ_ADAPTER, "kast.role.intellij-read"),
    INTELLIJ_WRITE(ModuleRole.INTELLIJ_WRITE_ADAPTER, "kast.role.intellij-write"),
    HEADLESS_LAUNCH(ModuleRole.HEADLESS_LAUNCH, "kast.role.headless-launch"),
    PROCESS_ADAPTER(ModuleRole.PROCESS_ADAPTER, "kast.role.process"),
    SOCKET_ADAPTER(ModuleRole.SOCKET_ADAPTER, "kast.role.sockets"),
    FILESYSTEM_WRITE(ModuleRole.FILESYSTEM_WRITE_ADAPTER, "kast.role.filesystem-write"),
    SQLITE(ModuleRole.SQLITE_ADAPTER, "kast.role.sqlite"),
    WORKSPACE(ModuleRole.WORKSPACE_ADAPTER, "kast.role.workspace"),
    TRANSPORT(ModuleRole.TRANSPORT, "kast.role.transport"),
    COMPOSITION(ModuleRole.COMPOSITION, "kast.role.composition"),
    COORDINATOR(ModuleRole.COORDINATOR, "kast.role.coordinator"),
    CLI(ModuleRole.CLI, "kast.role.cli"),
    INDEXER_HOST(ModuleRole.INDEXER_HOST, "kast.role.indexer-host"),
}

internal data class ModuleRoleBoundary(
    val role: ModuleRole,
    val cost: ModuleCost,
    val requiredConvention: ModuleRoleConvention,
    val allowedDependencyRoles: Set<ModuleRole>,
    val allowedDependencyCosts: Set<ModuleCost>,
    val allowedExportedDependencyRoles: Set<ModuleRole>,
    val allowedEffects: Set<ForbiddenEffect>,
    val allowedScopedEffects: Set<ForbiddenEffect>,
)

class ValidatedModulePolicy internal constructor(
    policy: ModulePolicy,
    boundary: ModuleRoleBoundary,
) {
    internal val boundary: ModuleRoleBoundary = boundary.copy(
        allowedDependencyRoles = immutableSet(boundary.allowedDependencyRoles),
        allowedDependencyCosts = immutableSet(boundary.allowedDependencyCosts),
        allowedExportedDependencyRoles = immutableSet(boundary.allowedExportedDependencyRoles),
        allowedEffects = immutableSet(boundary.allowedEffects),
        allowedScopedEffects = immutableSet(boundary.allowedScopedEffects),
    )

    private val policy: ModulePolicy = policy.copy(
        allowedProjectDependencies = immutableSet(policy.allowedProjectDependencies),
        allowedEffects = immutableSet(policy.allowedEffects),
        allowedScopedEffectCallers = Collections.unmodifiableMap(
            policy.allowedScopedEffectCallers.mapValuesTo(linkedMapOf()) { (_, callers) ->
                immutableSet(callers)
            },
        ),
    )

    val id: ModuleId get() = policy.id
    val lifecycle: ModuleLifecycle get() = policy.lifecycle
    val role: ModuleRole get() = boundary.role
    val cost: ModuleCost get() = boundary.cost
    val requiredConvention: ModuleRoleConvention get() = boundary.requiredConvention
    val allowedProjectDependencies: Set<ModuleId> get() = policy.allowedProjectDependencies
    val allowedEffects: Set<ForbiddenEffect> get() = policy.allowedEffects
    val allowedScopedEffectCallers: Map<ForbiddenEffect, Set<JvmClassName>>
        get() = policy.allowedScopedEffectCallers
}

private fun <T> immutableSet(values: Collection<T>): Set<T> =
    Collections.unmodifiableSet(LinkedHashSet(values))

sealed interface ModulePolicyValidation {
    data class Valid(val module: ValidatedModulePolicy) : ModulePolicyValidation

    data class Invalid(val failures: List<ArchitecturePolicyFailure>) : ModulePolicyValidation
}

internal object ModulePolicyValidator {
    /**
     * Proof transition: `(ModulePolicy, declared ModulePolicy graph) -> ValidatedModulePolicy`.
     *
     * Establishes that the module's direct dependencies, registry direction, independent dependency
     * costs, and allowed effects remain within its declared role boundary or the closed named
     * collapsed-module and shared-read adapter edge set.
     * [ModulePolicyValidation.Invalid] is the closed expected failure. Raw module policy
     * construction is permitted only in the canonical architecture definition and policy tests.
     */
    fun validate(
        module: ModulePolicy,
        modules: Map<ModuleId, ModulePolicy>,
    ): ModulePolicyValidation {
        val boundary = ModuleRoleBoundaries.forRole(module.role)
        val failures = buildList {
            module.allowedProjectDependencies.forEach { dependencyId ->
                val dependency = modules[dependencyId] ?: return@forEach
                val dependencyBoundary = ModuleRoleBoundaries.forRole(dependency.role)
                val observation = ProjectDependencyObservation(module.id, dependency.id)
                if (
                    dependency.role !in boundary.allowedDependencyRoles &&
                    observation !in KastCleanSlateCrossRoleDependencies.all
                ) {
                    add(
                        ArchitecturePolicyFailure.ForbiddenModuleRoleDependency(
                            module.id,
                            dependency.id,
                            dependency.role,
                        ),
                    )
                }
                if (dependencyBoundary.cost !in boundary.allowedDependencyCosts) {
                    add(
                        ArchitecturePolicyFailure.ForbiddenModuleCostDependency(
                            module.id,
                            dependency.id,
                            dependencyBoundary.cost,
                        ),
                    )
                }
                if (
                    module.role == ModuleRole.CONTRACT &&
                    module.id !in setOf(ModuleId.PROTOCOL_REGISTRY, ModuleId.PROTOCOL_WIRE) &&
                    dependencyId == ModuleId.PROTOCOL_REGISTRY
                ) {
                    add(ArchitecturePolicyFailure.FeatureContractDependsOnRegistry(module.id))
                }
            }
            module.allowedEffects
                .filterNot(boundary.allowedEffects::contains)
                .forEach { effect ->
                    add(ArchitecturePolicyFailure.ForbiddenModuleRoleEffect(module.id, effect))
                }
            module.allowedScopedEffectCallers.forEach { (effect, callers) ->
                if (effect !in boundary.allowedScopedEffects) {
                    add(ArchitecturePolicyFailure.ForbiddenModuleRoleEffect(module.id, effect))
                }
                if (callers.isEmpty()) {
                    add(ArchitecturePolicyFailure.EmptyScopedEffectCallerSet(module.id, effect))
                }
                if (effect in module.allowedEffects) {
                    add(ArchitecturePolicyFailure.RedundantScopedEffectAllowance(module.id, effect))
                }
                callers.filter(JvmClassName::isCompilerSynthesized).forEach { caller ->
                    add(ArchitecturePolicyFailure.CompilerSynthesizedScopedEffectCaller(module.id, effect, caller))
                }
            }
        }
        return if (failures.isEmpty()) {
            ModulePolicyValidation.Valid(ValidatedModulePolicy(module, boundary))
        } else {
            ModulePolicyValidation.Invalid(failures)
        }
    }
}

internal object KastCleanSlateCrossRoleDependencies {
    val all: Set<ProjectDependencyObservation> = setOf(
        // The unified Control entry composes the existing management command owner.
        ProjectDependencyObservation(ModuleId.CLI, ModuleId.DISTRIBUTION_CLI),
        // Both public executables use the same pure result presentation adapter.
        ProjectDependencyObservation(ModuleId.DISTRIBUTION_CLI, ModuleId.DISTRIBUTION_OUTPUT),
        ProjectDependencyObservation(ModuleId.CLI, ModuleId.DISTRIBUTION_OUTPUT),
        ProjectDependencyObservation(ModuleId.CHANGE_APPLY, ModuleId.CHANGE_RECOVERY),
        ProjectDependencyObservation(ModuleId.RUNTIME_HOSTED, ModuleId.EVIDENCE_SQLITE),
        // Uninstall delegates settled-state inspection to the durable mutation owner.
        ProjectDependencyObservation(ModuleId.DISTRIBUTION_CLI, ModuleId.EVIDENCE_SQLITE),
        ProjectDependencyObservation(ModuleId.CHANGE_INTELLIJ, ModuleId.WORKSPACE_INTELLIJ_READ),
        ProjectDependencyObservation(ModuleId.WORKSPACE_INTELLIJ, ModuleId.WORKSPACE_INTELLIJ_READ),
        ProjectDependencyObservation(ModuleId.SYMBOL_INTELLIJ, ModuleId.WORKSPACE_INTELLIJ_READ),
        ProjectDependencyObservation(ModuleId.SOURCE_INTELLIJ, ModuleId.WORKSPACE_INTELLIJ_READ),
        ProjectDependencyObservation(ModuleId.RELATION_INTELLIJ, ModuleId.WORKSPACE_INTELLIJ_READ),
        ProjectDependencyObservation(ModuleId.DIAGNOSTIC_INTELLIJ, ModuleId.WORKSPACE_INTELLIJ_READ),
    )
}

private object ModuleRoleBoundaries {
    fun forRole(role: ModuleRole): ModuleRoleBoundary = when (role) {
        ModuleRole.KERNEL -> boundary(
            role,
            ModuleCost.HOST_NEUTRAL,
            ModuleRoleConvention.KERNEL,
            emptySet(),
            emptySet(),
            emptySet(),
        )
        ModuleRole.CONTRACT -> boundary(
            role,
            ModuleCost.HOST_NEUTRAL,
            ModuleRoleConvention.CONTRACT,
            setOf(ModuleRole.KERNEL, ModuleRole.CONTRACT),
            safeReadCosts,
            setOf(ModuleRole.KERNEL, ModuleRole.CONTRACT),
            allowedScopedEffects = setOf(
                ForbiddenEffect.INSTALLATION_PATH_DERIVATION,
                ForbiddenEffect.INSTALLATION_PARENT_DERIVATION,
            ),
        )
        ModuleRole.SPI -> boundary(
            role,
            ModuleCost.HOST_NEUTRAL,
            ModuleRoleConvention.SPI,
            inwardRoles,
            safeReadCosts,
            inwardRoles,
        )
        ModuleRole.SERVICE -> boundary(
            role,
            ModuleCost.HOST_NEUTRAL,
            ModuleRoleConvention.SERVICE,
            inwardRoles,
            safeReadCosts,
            allowedEffects = setOf(
                ForbiddenEffect.WORKSPACE_TRANSITION,
            ),
        )
        ModuleRole.IDE_READ_ONLY -> boundary(
            role,
            ModuleCost.BOUNDED_READ,
            ModuleRoleConvention.IDE_READ_ONLY,
            inwardRoles + ModuleRole.IDE_READ_ONLY + ModuleRole.INTELLIJ_READ_ADAPTER,
            safeReadCosts,
            allowedEffects = setOf(
                ForbiddenEffect.INTELLIJ_PLATFORM,
                ForbiddenEffect.PROJECT_FILE_INDEX_AUTHORITY,
                ForbiddenEffect.PROJECT_READ_EPOCH_AUTHORITY,
            ),
            allowedScopedEffects = setOf(ForbiddenEffect.PHYSICAL_SOURCE_READ, ForbiddenEffect.REPOSITORY_TRAVERSAL),
        )
        ModuleRole.IDE_HOST -> boundary(
            role,
            ModuleCost.RUNTIME_ORCHESTRATION,
            ModuleRoleConvention.IDE_HOST,
            setOf(
                ModuleRole.KERNEL,
                ModuleRole.CONTRACT,
                ModuleRole.SERVICE,
                ModuleRole.IDE_READ_ONLY,
                ModuleRole.GRADLE_MODEL_ADAPTER,
                ModuleRole.INTELLIJ_READ_ADAPTER,
                ModuleRole.INTELLIJ_WRITE_ADAPTER,
                ModuleRole.COMPOSITION,
            ),
            setOf(
                ModuleCost.HOST_NEUTRAL,
                ModuleCost.BOUNDED_READ,
                ModuleCost.PHYSICAL_EFFECT,
                ModuleCost.RUNTIME_ORCHESTRATION,
            ),
            allowedEffects = setOf(
                ForbiddenEffect.INTELLIJ_PLATFORM,
                ForbiddenEffect.PROJECT_READ_EPOCH_AUTHORITY,
                ForbiddenEffect.UDS_BIND,
                ForbiddenEffect.ENDPOINT_DESCRIPTOR_WRITE,
            ),
            allowedScopedEffects = setOf(ForbiddenEffect.FILESYSTEM_WRITE, ForbiddenEffect.PHYSICAL_SOURCE_READ, ForbiddenEffect.SOURCE_CONTENT_HASH,
                ForbiddenEffect.GRADLE_IMPORT, ForbiddenEffect.RECURSIVE_VFS_REFRESH, ForbiddenEffect.REPOSITORY_TRAVERSAL,
                ForbiddenEffect.PROJECT_OPEN, ForbiddenEffect.INSTALLATION_PARENT_DERIVATION, ForbiddenEffect.GRADLE_PLATFORM),
        )
        // Its classes run in the Gradle daemon of a workspace, where no Host module exists.
        ModuleRole.GRADLE_MODEL_ADAPTER -> boundary(
            role,
            ModuleCost.BOUNDED_READ,
            ModuleRoleConvention.GRADLE_MODEL,
            emptySet(),
            emptySet(),
            allowedEffects = setOf(ForbiddenEffect.INTELLIJ_PLATFORM, ForbiddenEffect.GRADLE_PLATFORM),
        )
        ModuleRole.INTELLIJ_READ_ADAPTER -> boundary(
            role,
            ModuleCost.BOUNDED_READ,
            ModuleRoleConvention.INTELLIJ_READ,
            inwardRoles,
            safeReadCosts,
            allowedScopedEffects = setOf(ForbiddenEffect.NATIVE_RELATION_SEARCH),
            allowedEffects = setOf(
                ForbiddenEffect.INTELLIJ_PLATFORM,
            ),
        )
        ModuleRole.INTELLIJ_WRITE_ADAPTER -> boundary(
            role,
            ModuleCost.PHYSICAL_EFFECT,
            ModuleRoleConvention.INTELLIJ_WRITE,
            inwardRoles,
            safeReadCosts,
            allowedEffects = setOf(
                ForbiddenEffect.INTELLIJ_PLATFORM,
                ForbiddenEffect.INTELLIJ_WRITE,
                ForbiddenEffect.FILESYSTEM_WRITE,
                ForbiddenEffect.SOURCE_FILESYSTEM_WRITE,
            ),
        )
        ModuleRole.HEADLESS_LAUNCH -> boundary(
            role,
            ModuleCost.PHYSICAL_EFFECT,
            ModuleRoleConvention.HEADLESS_LAUNCH,
            setOf(ModuleRole.KERNEL, ModuleRole.CONTRACT, ModuleRole.FILESYSTEM_WRITE_ADAPTER),
            setOf(ModuleCost.HOST_NEUTRAL, ModuleCost.PHYSICAL_EFFECT),
        )
        ModuleRole.PROCESS_ADAPTER -> boundary(
            role,
            ModuleCost.PHYSICAL_EFFECT,
            ModuleRoleConvention.PROCESS_ADAPTER,
            setOf(ModuleRole.KERNEL, ModuleRole.CONTRACT, ModuleRole.FILESYSTEM_WRITE_ADAPTER, ModuleRole.HEADLESS_LAUNCH),
            setOf(ModuleCost.HOST_NEUTRAL, ModuleCost.PHYSICAL_EFFECT),
            allowedEffects = setOf(ForbiddenEffect.PROCESS_CONTROL),
        )
        ModuleRole.SOCKET_ADAPTER -> boundary(
            role = role,
            cost = ModuleCost.PHYSICAL_EFFECT,
            convention = ModuleRoleConvention.SOCKET_ADAPTER,
            allowedDependencyRoles = setOf(ModuleRole.KERNEL),
            allowedDependencyCosts = setOf(ModuleCost.HOST_NEUTRAL),
            allowedScopedEffects = setOf(ForbiddenEffect.FILESYSTEM_WRITE),
        )
        ModuleRole.FILESYSTEM_WRITE_ADAPTER -> boundary(
            role,
            ModuleCost.PHYSICAL_EFFECT,
            ModuleRoleConvention.FILESYSTEM_WRITE,
            inwardRoles,
            safeReadCosts,
            allowedEffects = setOf(
                ForbiddenEffect.FILESYSTEM_WRITE,
                ForbiddenEffect.SOURCE_FILESYSTEM_WRITE,
            ),
            allowedScopedEffects = setOf(ForbiddenEffect.INSTALLATION_PARENT_DERIVATION),
        )
        ModuleRole.SQLITE_ADAPTER -> boundary(
            role,
            ModuleCost.PHYSICAL_EFFECT,
            ModuleRoleConvention.SQLITE,
            inwardRoles,
            safeReadCosts,
            allowedEffects = setOf(
                ForbiddenEffect.JDBC,
                ForbiddenEffect.FILESYSTEM_WRITE,
            ),
        )
        ModuleRole.WORKSPACE_ADAPTER -> boundary(
            role,
            ModuleCost.PHYSICAL_EFFECT,
            ModuleRoleConvention.WORKSPACE,
            inwardRoles + ModuleRole.FILESYSTEM_WRITE_ADAPTER,
            safeReadCosts + ModuleCost.PHYSICAL_EFFECT,
            allowedEffects = setOf(
                ForbiddenEffect.INTELLIJ_PLATFORM,
                ForbiddenEffect.GRADLE_PLATFORM,
                ForbiddenEffect.GRADLE_IMPORT,
                ForbiddenEffect.GRAPH_BUILD,
            ),
            allowedScopedEffects = setOf(ForbiddenEffect.FILESYSTEM_WRITE),
        )
        ModuleRole.TRANSPORT -> boundary(
            role,
            ModuleCost.RUNTIME_ORCHESTRATION,
            ModuleRoleConvention.TRANSPORT,
            inwardRoles,
            safeReadCosts,
            allowedExportedDependencyRoles = inwardRoles,
            allowedEffects = emptySet(),
        )
        ModuleRole.COMPOSITION -> boundary(
            role = role,
            cost = ModuleCost.RUNTIME_ORCHESTRATION,
            convention = ModuleRoleConvention.COMPOSITION,
            allowedDependencyRoles = ModuleRole.entries.toSet(),
            allowedDependencyCosts = ModuleCost.entries.toSet(),
            allowedEffects = emptySet(),
        )
        ModuleRole.COORDINATOR -> boundary(
            role,
            ModuleCost.RUNTIME_ORCHESTRATION,
            ModuleRoleConvention.COORDINATOR,
            setOf(ModuleRole.SOCKET_ADAPTER, ModuleRole.PROCESS_ADAPTER, ModuleRole.HEADLESS_LAUNCH, ModuleRole.KERNEL, ModuleRole.CONTRACT, ModuleRole.FILESYSTEM_WRITE_ADAPTER),
            setOf(ModuleCost.HOST_NEUTRAL, ModuleCost.PHYSICAL_EFFECT),
            allowedEffects = setOf(ForbiddenEffect.PROCESS_CONTROL),
            allowedScopedEffects = setOf(ForbiddenEffect.FILESYSTEM_WRITE),
        )
        ModuleRole.CLI -> boundary(
            role,
            ModuleCost.RUNTIME_ORCHESTRATION,
            ModuleRoleConvention.CLI,
            setOf(ModuleRole.PROCESS_ADAPTER, ModuleRole.COORDINATOR, ModuleRole.KERNEL, ModuleRole.CONTRACT, ModuleRole.FILESYSTEM_WRITE_ADAPTER),
            setOf(ModuleCost.RUNTIME_ORCHESTRATION, ModuleCost.HOST_NEUTRAL, ModuleCost.PHYSICAL_EFFECT),
            allowedEffects = setOf(ForbiddenEffect.PROCESS_CONTROL),
            allowedScopedEffects = setOf(
                ForbiddenEffect.FILESYSTEM_WRITE,
                ForbiddenEffect.INSTALLATION_PATH_DERIVATION,
                ForbiddenEffect.INSTALLATION_PARENT_DERIVATION,
            ),
        )
        ModuleRole.INDEXER_HOST -> boundary(
            role,
            ModuleCost.RUNTIME_ORCHESTRATION,
            ModuleRoleConvention.INDEXER_HOST,
            setOf(ModuleRole.COMPOSITION, ModuleRole.CONTRACT, ModuleRole.FILESYSTEM_WRITE_ADAPTER),
            setOf(ModuleCost.RUNTIME_ORCHESTRATION, ModuleCost.HOST_NEUTRAL, ModuleCost.PHYSICAL_EFFECT),
            allowedEffects = setOf(
                ForbiddenEffect.INTELLIJ_PLATFORM,
                ForbiddenEffect.FILESYSTEM_WRITE,
                ForbiddenEffect.UDS_BIND,
                ForbiddenEffect.ENDPOINT_DESCRIPTOR_WRITE,
            ),
        )
    }

    private fun boundary(
        role: ModuleRole,
        cost: ModuleCost,
        convention: ModuleRoleConvention,
        allowedDependencyRoles: Set<ModuleRole>,
        allowedDependencyCosts: Set<ModuleCost>,
        allowedExportedDependencyRoles: Set<ModuleRole> = emptySet(),
        allowedEffects: Set<ForbiddenEffect> = emptySet(),
        allowedScopedEffects: Set<ForbiddenEffect> = emptySet(),
    ): ModuleRoleBoundary = ModuleRoleBoundary(
        role,
        cost,
        convention,
        allowedDependencyRoles,
        allowedDependencyCosts,
        allowedExportedDependencyRoles,
        allowedEffects,
        allowedScopedEffects,
    )

    private val inwardRoles = setOf(ModuleRole.KERNEL, ModuleRole.CONTRACT, ModuleRole.SPI)
    private val safeReadCosts = setOf(ModuleCost.HOST_NEUTRAL, ModuleCost.BOUNDED_READ)
}
