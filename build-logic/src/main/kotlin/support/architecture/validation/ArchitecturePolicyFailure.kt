package support.architecture

sealed interface ArchitecturePolicyFailure {
    data class DuplicateModule(val id: ModuleId) : ArchitecturePolicyFailure

    data class MissingModuleDependency(
        val module: ModuleId,
        val missing: ModuleId,
    ) : ArchitecturePolicyFailure

    data class ForbiddenModuleRoleDependency(
        val module: ModuleId,
        val dependency: ModuleId,
        val dependencyRole: ModuleRole,
    ) : ArchitecturePolicyFailure

    data class ForbiddenModuleCostDependency(
        val module: ModuleId,
        val dependency: ModuleId,
        val dependencyCost: ModuleCost,
    ) : ArchitecturePolicyFailure

    data class ForbiddenModuleRoleEffect(
        val module: ModuleId,
        val effect: ForbiddenEffect,
    ) : ArchitecturePolicyFailure

    data class EmptyScopedEffectCallerSet(
        val module: ModuleId,
        val effect: ForbiddenEffect,
    ) : ArchitecturePolicyFailure

    data class RedundantScopedEffectAllowance(
        val module: ModuleId,
        val effect: ForbiddenEffect,
    ) : ArchitecturePolicyFailure

    /** The scanner attributes compiler-synthesized classes to their source member; allowances name that source. */
    data class CompilerSynthesizedScopedEffectCaller(
        val module: ModuleId,
        val effect: ForbiddenEffect,
        val caller: JvmClassName,
    ) : ArchitecturePolicyFailure

    data class FeatureContractDependsOnRegistry(val featureContract: ModuleId) : ArchitecturePolicyFailure

    data object MissingHostedRuntime : ArchitecturePolicyFailure

    data class UnexpectedCompositionOwner(val module: ModuleId) : ArchitecturePolicyFailure

    data class InvalidHostedRuntimeDependencies(
        val missing: Set<ModuleId>,
        val unexpected: Set<ModuleId>,
    ) : ArchitecturePolicyFailure

    data class ModuleDependencyCycle(val members: Set<ModuleId>) : ArchitecturePolicyFailure

    data class InvalidExclusiveEffectOwners(
        val effect: ForbiddenEffect,
        val expected: Set<ModuleId>,
        val observed: Set<ModuleId>,
    ) : ArchitecturePolicyFailure
}
