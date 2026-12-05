package support.architecture

import java.util.Collections

enum class ModuleLifecycle {
    ACTIVE,
    PLANNED,
    RETIRED,
}

enum class ModuleRole {
    KERNEL,
    CONTRACT,
    SPI,
    SERVICE,
    IDE_READ_ONLY,
    IDE_HOST,
    INTELLIJ_READ_ADAPTER,
    INTELLIJ_WRITE_ADAPTER,
    FILESYSTEM_WRITE_ADAPTER,
    SQLITE_ADAPTER,
    WORKSPACE_ADAPTER,
    COMPOSITION,
    TRANSPORT,
    APP_SERVER,
    CLI,
    INDEXER_HOST,
}

enum class ForbiddenEffect {
    INTELLIJ_PLATFORM,
    NATIVE_RELATION_SEARCH,
    PROJECT_FILE_INDEX_AUTHORITY,
    PROJECT_READ_EPOCH_AUTHORITY,
    UDS_BIND,
    ENDPOINT_DESCRIPTOR_WRITE,
    PROJECT_OPEN,
    INTELLIJ_WRITE,
    FILESYSTEM_WRITE,
    SOURCE_FILESYSTEM_WRITE,
    JDBC,
    GRADLE_PLATFORM,
    GRADLE_IMPORT,
    RECURSIVE_VFS_REFRESH,
    TOPOLOGY_SOURCE_ROOT_VFS_SYNCHRONIZATION,
    INDEXING_CYCLE,
    REPOSITORY_TRAVERSAL,
    PHYSICAL_SOURCE_READ,
    SOURCE_CONTENT_HASH,
    NETWORK_ACCESS,
    BLOCKING_WAIT,
    WORKSPACE_TRANSITION,
    GRAPH_BUILD,
    PROCESS_CONTROL,
    ANALYSIS_BACKEND,
    MUTATION_AUTHORITY,
    TOPOLOGY_AUTHORITY,
    ISOLATED_RUNTIME,
    TOPOLOGY_BUILD_AUTHORITY,
    TOPOLOGY_PUBLICATION,
    INSTALLATION_PATH_DERIVATION,
    INSTALLATION_PARENT_DERIVATION,
}

enum class ModuleId(val projectPath: String) {
    KERNEL(":kernel"),
    DISTRIBUTION_CONTRACT(":distribution:contract"),
    DISTRIBUTION_CLI(":distribution:cli"),
    DISTRIBUTION_MANAGED(":distribution:managed"),
    DISTRIBUTION_OUTPUT(":distribution:output"),
    PROTOCOL_CONTRACT(":protocol:contract"),
    PROTOCOL_REGISTRY(":protocol:registry"),
    PROTOCOL_WIRE(":protocol:wire"),
    WORKSPACE_CONTRACT(":workspace:contract"),
    WORKSPACE_SERVICE(":workspace:service"),
    WORKSPACE_INTELLIJ(":workspace:intellij"),
    WORKSPACE_INTELLIJ_READ(":workspace:intellij-read"),
    SYMBOL_CONTRACT(":symbol:contract"),
    SYMBOL_SERVICE(":symbol:service"),
    SYMBOL_INTELLIJ(":symbol:intellij"),
    SOURCE_CONTRACT(":source:contract"),
    SOURCE_SERVICE(":source:service"),
    SOURCE_INTELLIJ(":source:intellij"),
    RELATION_CONTRACT(":relation:contract"),
    RELATION_SERVICE(":relation:service"),
    RELATION_INTELLIJ(":relation:intellij"),
    TRAVERSAL_CONTRACT(":traversal:contract"),
    TRAVERSAL_SERVICE(":traversal:service"),
    QUERY_CONTRACT(":query:contract"),
    QUERY_SERVICE(":query:service"),
    QUERY_PROTOCOL(":query:protocol"),
    TOPOLOGY_CONTRACT(":topology:contract"),
    TOPOLOGY_BUILD(":topology:build"),
    TOPOLOGY_SERVICE(":topology:service"),
    TOPOLOGY_INTELLIJ(":topology:intellij"),
    DIAGNOSTIC_CONTRACT(":diagnostic:contract"),
    DIAGNOSTIC_SERVICE(":diagnostic:service"),
    DIAGNOSTIC_INTELLIJ(":diagnostic:intellij"),
    CHANGE_CONTRACT(":change:contract"),
    CHANGE_PLAN(":change:plan"),
    CHANGE_PROTOCOL(":change:protocol"),
    CHANGE_APPLY(":change:apply"),
    CHANGE_VERIFY(":change:verify"),
    CHANGE_RECOVERY(":change:recovery"),
    CHANGE_INTELLIJ(":change:intellij"),
    EVIDENCE_CONTRACT(":evidence:contract"),
    EVIDENCE_SQLITE(":evidence:sqlite"),
    EVIDENCE_TOPOLOGY_SQLITE(":evidence:topology-sqlite"),
    RUNTIME_SERVER(":runtime:server"),
    RUNTIME_HOSTED(":runtime:hosted"),
    RUNTIME_TELEMETRY(":runtime:telemetry"),
    RUNTIME_COMPOSITION(":runtime:composition"),
    APP_SERVER(":app-server"),
    CLI(":cli"),
    INDEXER(":indexer"),
}

data class ModulePolicy(
    val id: ModuleId,
    val lifecycle: ModuleLifecycle,
    val role: ModuleRole,
    val allowedProjectDependencies: Set<ModuleId>,
    val allowedEffects: Set<ForbiddenEffect>,
    val allowedScopedEffectCallers: Map<ForbiddenEffect, Set<JvmClassName>> = emptyMap(),
)

@JvmInline
value class JvmClassName(val internalName: String)

@JvmInline
value class JvmMemberName(val value: String)

@JvmInline
value class JvmDescriptor(val value: String)

data class JvmMember(
    val owner: JvmClassName,
    val name: JvmMemberName,
    val descriptor: JvmDescriptor,
) {
    companion object {
        fun of(owner: String, name: String, descriptor: String): JvmMember =
            JvmMember(JvmClassName(owner), JvmMemberName(name), JvmDescriptor(descriptor))
    }
}

/**
 * One effect reference. [caller] is the source member that declares the code, which policy keys on;
 * [compiledCaller] is the class-file member that holds it, such as a compiler-synthesized lambda.
 */
data class EffectObservation(
    val module: ModuleId,
    val effect: ForbiddenEffect,
    val caller: JvmMember,
    val target: JvmMember,
    val compiledCaller: JvmMember,
)

data class ProjectDependencyObservation(
    val consumer: ModuleId,
    val dependency: ModuleId,
)

data class ArchitecturePolicyDefinition(
    val modules: List<ModulePolicy>,
)

sealed interface ArchitecturePolicyValidation {
    data class Valid(val architecture: ValidatedArchitecturePolicy) : ArchitecturePolicyValidation

    data class Invalid(val failures: List<ArchitecturePolicyFailure>) : ArchitecturePolicyValidation
}

class ValidatedArchitecturePolicy internal constructor(
    modules: Map<ModuleId, ValidatedModulePolicy>,
    moduleOrder: List<ModuleId>,
) {
    val modules: Map<ModuleId, ValidatedModulePolicy> =
        Collections.unmodifiableMap(LinkedHashMap(modules))
    val moduleOrder: List<ModuleId> =
        Collections.unmodifiableList(ArrayList(moduleOrder))
}
