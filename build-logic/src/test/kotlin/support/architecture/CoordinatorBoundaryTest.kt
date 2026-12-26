package support.architecture

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

class CoordinatorBoundaryTest {
    @Test fun `persistent transport is owned by app server with a one way CLI dependency`() {
        val architecture = assertInstanceOf<ArchitecturePolicyValidation.Valid>(KastArchitecturePolicy.validate()).architecture
        val cli = architecture.modules.getValue(ModuleId.CLI)
        val server = architecture.modules.getValue(ModuleId.COORDINATOR)
        assertTrue(ModuleId.COORDINATOR in cli.allowedProjectDependencies)
        assertFalse(ModuleId.CLI in server.allowedProjectDependencies)
        assertFalse(ForbiddenEffect.FILESYSTEM_WRITE in server.allowedEffects)
        val serverCallers = server.allowedScopedEffectCallers.getValue(ForbiddenEffect.FILESYSTEM_WRITE)
        assertTrue(serverCallers.isNotEmpty())
        assertTrue(serverCallers.none { it in cli.allowedScopedEffectCallers.getValue(ForbiddenEffect.FILESYSTEM_WRITE) })
        assertTrue(ModuleId.COORDINATOR !in architecture.modules.getValue(ModuleId.RUNTIME_COMPOSITION).allowedProjectDependencies)
    }
}
