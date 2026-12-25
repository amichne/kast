package support.architecture

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

class KastCleanSlatePolicyTest {
    @Test
    fun `production cycles are rejected even between two contracts`() {
        val definition = KastArchitecturePolicy.definition()
        val injected = definition.copy(modules = definition.modules.map { module ->
            if (module.id == ModuleId.WORKSPACE_CONTRACT) module.copy(
                allowedProjectDependencies = module.allowedProjectDependencies + ModuleId.SYMBOL_CONTRACT,
            ) else module
        })
        val rejected = assertInstanceOf<ArchitecturePolicyValidation.Invalid>(ArchitecturePolicyValidator.validate(injected))
        val cycle = rejected.failures.filterIsInstance<ArchitecturePolicyFailure.ModuleDependencyCycle>().single()
        assertTrue(cycle.members.containsAll(setOf(ModuleId.WORKSPACE_CONTRACT, ModuleId.SYMBOL_CONTRACT)))
    }

    @Test
    fun `CLI presentation cannot become a hosted dependency`() {
        val definition = KastArchitecturePolicy.definition()
        val injected = definition.copy(modules = definition.modules.map { module ->
            if (module.id == ModuleId.RUNTIME_HOSTED) module.copy(
                allowedProjectDependencies = module.allowedProjectDependencies + ModuleId.DISTRIBUTION_OUTPUT,
            ) else module
        })
        val invalid = assertInstanceOf<ArchitecturePolicyValidation.Invalid>(ArchitecturePolicyValidator.validate(injected))
        assertTrue(ArchitecturePolicyFailure.InvalidHostedRuntimeDependencies(
            emptySet(), setOf(ModuleId.DISTRIBUTION_OUTPUT),
        ) in invalid.failures)
    }

    @Test
    fun `Host consumes typed read evidence and cannot bind the wire root provider`() {
        val definition = KastArchitecturePolicy.definition()
        val host = definition.modules.single { it.id == ModuleId.RUNTIME_HOSTED }
        assertTrue(ModuleId.EVIDENCE_READ in host.allowedProjectDependencies)
        val injected = definition.copy(modules = definition.modules.map { module ->
            if (module.id == host.id) module.copy(
                allowedProjectDependencies = module.allowedProjectDependencies + ModuleId.PLATFORM_ROOT_SYNTAX,
            ) else module
        })
        val invalid = assertInstanceOf<ArchitecturePolicyValidation.Invalid>(ArchitecturePolicyValidator.validate(injected))
        assertTrue(ArchitecturePolicyFailure.InvalidHostedRuntimeDependencies(
            emptySet(), setOf(ModuleId.PLATFORM_ROOT_SYNTAX),
        ) in invalid.failures)
    }

    @Test
    fun `launch cannot perform file writes and no launch adapter reaches the IDE runtime`() {
        val definition = KastArchitecturePolicy.definition()
        val launch = definition.modules.single { it.id == ModuleId.HEADLESS_LAUNCH }
        assertEquals(emptySet<ForbiddenEffect>(), launch.allowedEffects)
        val host = definition.modules.single { it.id == ModuleId.RUNTIME_HOSTED }
        val forbidden = setOf(ModuleId.PLATFORM_SOCKETS, ModuleId.PLATFORM_PROCESS, ModuleId.HEADLESS_LAUNCH, ModuleId.PLATFORM_FILESYSTEM)
        val injected = definition.copy(modules = definition.modules.map { module ->
            if (module.id == host.id) module.copy(
                allowedProjectDependencies = module.allowedProjectDependencies + forbidden,
            ) else module
        })
        val invalid = assertInstanceOf<ArchitecturePolicyValidation.Invalid>(ArchitecturePolicyValidator.validate(injected))
        assertTrue(ArchitecturePolicyFailure.InvalidHostedRuntimeDependencies(emptySet(), forbidden) in invalid.failures)
    }

    @Test
    fun `terminal policy contains exactly the clean slate project surface`() {
        val architecture = canonicalArchitecture()

        assertEquals(
            setOf(
                ":kernel",
                ":evidence:read",
                ":platform:root-syntax",
                ":platform:sockets",
                ":platform:process",
                ":platform:filesystem",
                ":headless:launch",
                ":distribution:contract",
                ":distribution:cli",
                ":distribution:managed",
                ":distribution:output",
                ":protocol:contract",
                ":protocol:registry",
                ":protocol:wire",
                ":workspace:contract",
                ":workspace:service",
                ":workspace:intellij",
                ":workspace:gradle-android",
                ":workspace:intellij-read",
                ":symbol:contract",
                ":symbol:service",
                ":symbol:intellij",
                ":source:contract",
                ":source:service",
                ":source:intellij",
                ":relation:contract",
                ":relation:service",
                ":relation:intellij",
                ":traversal:contract",
                ":traversal:service",
                ":query:contract",
                ":query:protocol",
                ":query:service",
                ":diagnostic:contract",
                ":diagnostic:service",
                ":diagnostic:intellij",
                ":change:contract",
                ":change:plan",
                ":change:protocol",
                ":change:mutation",
                ":change:apply",
                ":change:verify",
                ":change:recovery",
                ":change:intellij",
                ":evidence:contract",
                ":evidence:sqlite",
                ":runtime:server",
                ":runtime:hosted",
                ":runtime:telemetry",
                ":runtime:composition",
                ":coordinator",
                ":cli",
                ":indexer",
            ),
            architecture.modules.values.mapTo(linkedSetOf()) { it.id.projectPath },
        )
        assertEquals(
            ModuleLifecycle.ACTIVE,
            architecture.modules.getValue(ModuleId.WORKSPACE_INTELLIJ_READ).lifecycle,
        )
        assertTrue(
            ModuleId.SYMBOL_CONTRACT in architecture.modules
                .getValue(ModuleId.PROTOCOL_CONTRACT)
                .allowedProjectDependencies,
        )
    }

    @Test
    fun `query family retains only read contracts and composition owns construction`() {
        val architecture = canonicalArchitecture()
        val contract = architecture.modules.getValue(ModuleId.QUERY_CONTRACT)
        val service = architecture.modules.getValue(ModuleId.QUERY_SERVICE)
        val composition = architecture.modules.getValue(ModuleId.RUNTIME_HOSTED)

        assertEquals(ModuleRole.CONTRACT, contract.role)
        assertEquals(
            setOf(
                ModuleId.KERNEL,
                ModuleId.RELATION_CONTRACT,
                ModuleId.SOURCE_CONTRACT,
                ModuleId.SYMBOL_CONTRACT,
                ModuleId.TRAVERSAL_CONTRACT,
                ModuleId.WORKSPACE_CONTRACT,
            ),
            contract.allowedProjectDependencies,
        )
        assertTrue(contract.allowedEffects.isEmpty())

        assertEquals(ModuleRole.SERVICE, service.role)
        assertEquals(
            setOf(
                ModuleId.KERNEL,
                ModuleId.QUERY_CONTRACT,
                ModuleId.RELATION_CONTRACT,
                ModuleId.SOURCE_CONTRACT,
                ModuleId.SYMBOL_CONTRACT,
                ModuleId.TRAVERSAL_CONTRACT,
            ),
            service.allowedProjectDependencies,
        )
        assertTrue(service.allowedEffects.isEmpty())
        assertTrue(ModuleId.QUERY_CONTRACT in composition.allowedProjectDependencies)
        assertTrue(ModuleId.QUERY_SERVICE in composition.allowedProjectDependencies)
    }

    @Test
    fun `terminal policy assigns every privileged effect to its sole owner`() {
        val architecture = canonicalArchitecture()
        val owners = ForbiddenEffect.entries.associateWith { effect ->
            architecture.modules.values
                .filter { module ->
                    effect in module.allowedEffects || effect in module.allowedScopedEffectCallers
                }
                .mapTo(linkedSetOf(), ValidatedModulePolicy::id)
        }

        assertEquals(
            mapOf(
                ForbiddenEffect.SYSTEM_CLOCK to emptySet(),
                ForbiddenEffect.PROCESS_ENVIRONMENT to emptySet(),
                ForbiddenEffect.DEFAULT_FILESYSTEM to emptySet(),
                ForbiddenEffect.INTELLIJ_PLATFORM to setOf(
                    ModuleId.SYMBOL_INTELLIJ,
                    ModuleId.SOURCE_INTELLIJ,
                    ModuleId.RELATION_INTELLIJ,
                    ModuleId.DIAGNOSTIC_INTELLIJ,
                    ModuleId.CHANGE_INTELLIJ,
                    ModuleId.WORKSPACE_GRADLE_ANDROID,
                    ModuleId.WORKSPACE_INTELLIJ_READ,
                    ModuleId.RUNTIME_HOSTED,
                ),
                ForbiddenEffect.NATIVE_RELATION_SEARCH to setOf(ModuleId.RELATION_INTELLIJ),
                ForbiddenEffect.PROJECT_FILE_INDEX_AUTHORITY to
                    setOf(ModuleId.WORKSPACE_INTELLIJ_READ),
                ForbiddenEffect.PROJECT_READ_EPOCH_AUTHORITY to
                    setOf(ModuleId.WORKSPACE_INTELLIJ_READ),
                ForbiddenEffect.UDS_BIND to setOf(ModuleId.RUNTIME_HOSTED),
                ForbiddenEffect.ENDPOINT_DESCRIPTOR_WRITE to setOf(ModuleId.RUNTIME_HOSTED),
                ForbiddenEffect.PROJECT_OPEN to setOf(ModuleId.RUNTIME_HOSTED),
                ForbiddenEffect.INTELLIJ_WRITE to setOf(ModuleId.CHANGE_INTELLIJ),
                ForbiddenEffect.FILESYSTEM_WRITE to setOf(
                    ModuleId.PLATFORM_SOCKETS,
                    ModuleId.PLATFORM_FILESYSTEM,
                    ModuleId.COORDINATOR,
                    ModuleId.DISTRIBUTION_MANAGED,
                    ModuleId.DISTRIBUTION_CLI,
                    ModuleId.EVIDENCE_SQLITE,
                    ModuleId.CLI,
                    ModuleId.RUNTIME_HOSTED,
                ),
                ForbiddenEffect.SOURCE_FILESYSTEM_WRITE to emptySet(),
                ForbiddenEffect.JDBC to setOf(ModuleId.EVIDENCE_SQLITE),
                ForbiddenEffect.GRADLE_PLATFORM to setOf(ModuleId.WORKSPACE_GRADLE_ANDROID, ModuleId.RUNTIME_HOSTED),
                ForbiddenEffect.GRADLE_IMPORT to setOf(ModuleId.RUNTIME_HOSTED),
                ForbiddenEffect.RECURSIVE_VFS_REFRESH to setOf(ModuleId.RUNTIME_HOSTED),
                ForbiddenEffect.INDEXING_CYCLE to emptySet(),
                ForbiddenEffect.REPOSITORY_TRAVERSAL to setOf(ModuleId.WORKSPACE_INTELLIJ_READ, ModuleId.RUNTIME_HOSTED),
                ForbiddenEffect.PHYSICAL_SOURCE_READ to setOf(ModuleId.WORKSPACE_INTELLIJ_READ, ModuleId.RUNTIME_HOSTED),
                ForbiddenEffect.SOURCE_CONTENT_HASH to setOf(ModuleId.RUNTIME_HOSTED),
                ForbiddenEffect.NETWORK_ACCESS to emptySet(),
                ForbiddenEffect.BLOCKING_WAIT to emptySet(),
                ForbiddenEffect.WORKSPACE_TRANSITION to emptySet(),
                ForbiddenEffect.GRAPH_BUILD to emptySet(),
                ForbiddenEffect.PROCESS_CONTROL to setOf(ModuleId.PLATFORM_SOCKETS, ModuleId.PLATFORM_PROCESS, ModuleId.DISTRIBUTION_CLI, ModuleId.COORDINATOR, ModuleId.CLI),
                ForbiddenEffect.ANALYSIS_BACKEND to emptySet(),
                ForbiddenEffect.MUTATION_AUTHORITY to emptySet(),
                ForbiddenEffect.ISOLATED_RUNTIME to emptySet(),
                ForbiddenEffect.INSTALLATION_PATH_DERIVATION to
                    setOf(ModuleId.DISTRIBUTION_CONTRACT, ModuleId.DISTRIBUTION_CLI),
                ForbiddenEffect.INSTALLATION_PARENT_DERIVATION to
                    setOf(
                        ModuleId.DISTRIBUTION_CONTRACT,
                        ModuleId.DISTRIBUTION_CLI,
                        ModuleId.DISTRIBUTION_MANAGED,
                        ModuleId.RUNTIME_HOSTED,
                    ),
            ),
            owners,
        )
    }

    @Test
    fun `retired bootstrap and composition retain no filesystem authority or implementation graph`() {
        val architecture = canonicalArchitecture()
        for (id in setOf(ModuleId.WORKSPACE_INTELLIJ, ModuleId.RUNTIME_COMPOSITION)) {
            val retired = architecture.modules.getValue(id)
            assertEquals(ModuleLifecycle.RETIRED, retired.lifecycle)
            assertTrue(retired.allowedEffects.isEmpty())
            assertTrue(retired.allowedScopedEffectCallers.isEmpty())
            assertTrue(retired.allowedProjectDependencies.isEmpty())
        }
        assertTrue(architecture.modules.values.none { it.lifecycle == ModuleLifecycle.ACTIVE && it.role == ModuleRole.COMPOSITION })
        assertEquals(ModuleRole.IDE_HOST, architecture.modules.getValue(ModuleId.RUNTIME_HOSTED).role)
    }

    @Test
    fun `injected outward edge and foreign effect are closed policy failures`() {
        val definition = KastArchitecturePolicy.definition()
        val traversal = definition.modules.single { it.id == ModuleId.TRAVERSAL_SERVICE }
        val cli = definition.modules.single { it.id == ModuleId.CLI }
        val injected = definition.copy(
            modules = definition.modules.map { module ->
                when (module.id) {
                    ModuleId.TRAVERSAL_SERVICE -> module.copy(
                        allowedProjectDependencies = module.allowedProjectDependencies +
                                                     ModuleId.DIAGNOSTIC_INTELLIJ,
                    )
                    ModuleId.CLI -> module.copy(
                        allowedEffects = cli.allowedEffects + ForbiddenEffect.JDBC,
                    )
                    else -> module
                }
            },
        )

        val invalid = assertInstanceOf<ArchitecturePolicyValidation.Invalid>(
            ArchitecturePolicyValidator.validate(injected),
        )

        assertTrue(
            ArchitecturePolicyFailure.ForbiddenModuleRoleDependency(
                traversal.id,
                ModuleId.DIAGNOSTIC_INTELLIJ,
                ModuleRole.INTELLIJ_READ_ADAPTER,
            ) in invalid.failures,
        )
        assertTrue(
            ArchitecturePolicyFailure.ForbiddenModuleRoleEffect(
                ModuleId.CLI,
                ForbiddenEffect.JDBC,
            ) in invalid.failures,
        )
    }

    private fun canonicalArchitecture(): ValidatedArchitecturePolicy =
        KastArchitecturePolicy.validate().let { validation ->
            assertInstanceOf<ArchitecturePolicyValidation.Valid>(validation, validation.toString()).architecture
        }
}
