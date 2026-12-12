package support.architecture

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.assertInstanceOf

class MutationAdapterPolicyTest {
    @TestFactory
    fun `each adapter must reject every change workflow independently`(): List<DynamicTest> {
        val adapters = listOf(ModuleId.CHANGE_INTELLIJ, ModuleId.EVIDENCE_SQLITE)
        val workflows = listOf(ModuleId.CHANGE_APPLY, ModuleId.CHANGE_VERIFY, ModuleId.CHANGE_RECOVERY)
        return adapters.flatMap { adapter ->
            workflows.map { workflow ->
                DynamicTest.dynamicTest("$adapter cannot import $workflow") {
                    assertForbidden(adapter, workflow)
                }
            }
        }
    }

    private fun assertForbidden(adapter: ModuleId, workflow: ModuleId) {
        val definition = KastArchitecturePolicy.definition()
        val injected = definition.copy(
            modules = definition.modules.map { candidate ->
                if (candidate.id == adapter) {
                    candidate.copy(allowedProjectDependencies = candidate.allowedProjectDependencies + workflow)
                } else {
                    candidate
                }
            },
        )
        val invalid = assertInstanceOf<ArchitecturePolicyValidation.Invalid>(
            ArchitecturePolicyValidator.validate(injected),
        )
        assertTrue(
            ArchitecturePolicyFailure.ForbiddenModuleRoleDependency(
                adapter,
                workflow,
                ModuleRole.SERVICE,
            ) in invalid.failures,
        )
    }
}
