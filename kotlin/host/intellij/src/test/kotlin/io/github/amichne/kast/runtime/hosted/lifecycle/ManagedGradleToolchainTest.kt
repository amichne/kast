package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.project.ModuleSdkData
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.runtime.hosted.workspace.PrivateGradleJvmDeclaration
import io.github.amichne.kast.workspace.intellij.read.BoundSdkObservation
import io.github.amichne.kast.workspace.intellij.read.ModuleJdkObservation
import io.github.amichne.kast.workspace.intellij.read.ModuleJdkRequirement
import io.github.amichne.kast.workspace.intellij.read.ModuleJdkSource
import java.io.File
import java.nio.file.FileSystems
import org.jetbrains.plugins.gradle.model.DefaultExternalSourceSet
import org.jetbrains.plugins.gradle.model.data.GradleSourceSetData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ManagedGradleToolchainTest {
    @Test
    fun `the saved SDK and every toolchain agree with the explicit Gradle home`() {
        val first = module("main")
        val second = module("test")
        val selection =
            admit(
                PrivateGradleJvmDeclaration.GradleProperty("/jdk"),
                listOf(first, second),
            )
                as Refinement.Refined

        assertEquals("temurin-25", selection.value.name)
        assertEquals("/jdk", selection.value.home)
    }

    @Test
    fun `a saved SDK name alone cannot choose a local JDK`() {
        assertEquals(
            Refinement.Rejected(ToolchainFailure.NO_DECLARATION),
            admit(PrivateGradleJvmDeclaration.Unspecified, listOf(module("main"))),
        )
    }

    @Test
    fun `the table stays untouched if even one module uses a different toolchain`() {
        assertEquals(
            Refinement.Rejected(ToolchainFailure.HOME_MISMATCH),
            admit(
                PrivateGradleJvmDeclaration.LocalProperty("/jdk"),
                listOf(module("main"), module("test", home = "/other")),
            ),
        )
    }

    @Test
    fun `a missing Gradle toolchain cannot be inferred from another source set`() {
        val missing = module("test", home = null)
        assertEquals(
            Refinement.Rejected(ToolchainFailure.HOME_MISMATCH),
            admit(
                PrivateGradleJvmDeclaration.GradleProperty("/jdk"),
                listOf(module("main"), missing),
            ),
        )
    }

    @Test
    fun `the SDK in the Gradle model must match the name missing from the module`() {
        val renamed = module("main", sdk = "other")
        assertEquals(
            Refinement.Rejected(ToolchainFailure.SDK_MISMATCH),
            admit(PrivateGradleJvmDeclaration.GradleProperty("/jdk"), listOf(renamed)),
        )
    }

    @Test
    fun `multiple SDK names for one home do not establish a unique binding`() {
        val other = module("test", sdk = "other", declared = "other")
        assertEquals(
            Refinement.Rejected(ToolchainFailure.SDK_MISMATCH),
            admit(
                PrivateGradleJvmDeclaration.GradleProperty("/jdk"),
                listOf(module("main"), other),
            ),
        )
    }

    @Test
    fun `a relative home cannot select a different installation in the new working directory`() {
        assertEquals(
            Refinement.Rejected(ToolchainFailure.INVALID_HOME),
            admit(
                PrivateGradleJvmDeclaration.GradleProperty("jdk"),
                listOf(module("main", home = "jdk")),
            ),
        )
    }

    @Test
    fun `registration must bind every previously missing module to the declared Java SDK with classes`() {
        val missing =
            ModuleJdkObservation(
                module = "a".repeat(180),
                requirement = ModuleJdkRequirement.JVM,
                source = ModuleJdkSource.MODULE,
                declaredName = "temurin-25",
                bound = null,
            )
        val sdk = BoundSdkObservation(name = "temurin-25", type = "JavaSDK", java = true, classRoots = 1)
        val resolved = missing.copy(bound = sdk)
        val before = listOf(missing)
        assertTrue(toolchainBindingsRestored(before, listOf(resolved)))
        assertFalse(toolchainBindingsRestored(before, listOf(resolved.copy(module = missing.module + "b"))))
        assertFalse(toolchainBindingsRestored(before, listOf(resolved.copy(bound = sdk.copy(classRoots = 0)))))
        assertFalse(toolchainBindingsRestored(before, listOf(resolved.copy(bound = sdk.copy(java = false)))))
        assertFalse(toolchainBindingsRestored(before, listOf(resolved.copy(bound = sdk.copy(name = "other")))))
        assertFalse(toolchainBindingsRestored(before, listOf(resolved.copy(source = ModuleJdkSource.PROJECT))))
        assertFalse(toolchainBindingsRestored(before, listOf(resolved.copy(declaredName = "another"))))
    }

    private fun admit(declaration: PrivateGradleJvmDeclaration, modules: List<SavedModuleToolchain>) =
        ManagedGradleToolchain.admit(declaration, modules, FileSystems.getDefault())

    private fun module(
        source: String,
        sdk: String = "temurin-25",
        declared: String = "temurin-25",
        home: String? = "/jdk",
    ): SavedModuleToolchain {
        val id = ":app:$source"
        val node =
            DataNode(
                GradleSourceSetData.KEY,
                GradleSourceSetData(id, "JAVA_MODULE", id, "app.$source", "/workspace/app", "/workspace/app"),
                null,
            )
        node.createChild(ModuleSdkData.KEY, ModuleSdkData(sdk))
        val set =
            DefaultExternalSourceSet().apply {
                name = source
                javaToolchainHome = home?.let(::File)
            }
        return SavedModuleToolchain(declared, node, listOf(set))
    }
}
