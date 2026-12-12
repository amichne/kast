package io.github.amichne.kast.workspace.intellij.read

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ModuleJdkBindingTest {
    @Test
    fun `registered java sdk with class roots resolves the module jdk`() {
        val binding = classifyModuleJdk(observation(bound = BoundSdkObservation("temurin-17", "JavaSDK", true, 70)))

        assertEquals(
            ModuleJdkBinding.Resolved(
                ModuleJdkText.of("app.main"),
                ModuleJdkSource.MODULE,
                ModuleJdkText.of("temurin-17"),
                70,
            ),
            binding,
        )
    }

    @Test
    fun `named sdk that the profile does not register is unregistered`() {
        val binding = classifyModuleJdk(observation(declaredName = "temurin-17", bound = null))

        assertEquals(
            ModuleJdkBinding.Unresolved(
                ModuleJdkText.of("app.main"),
                ModuleJdkSource.MODULE,
                ModuleJdkFailure.Unregistered(ModuleJdkText.of("temurin-17")),
            ),
            binding,
        )
    }

    @Test
    fun `module and project without an sdk name are undeclared`() {
        val binding =
            classifyModuleJdk(observation(source = ModuleJdkSource.PROJECT, declaredName = null, bound = null))

        assertEquals(
            ModuleJdkBinding.Unresolved(
                ModuleJdkText.of("app.main"),
                ModuleJdkSource.PROJECT,
                ModuleJdkFailure.Undeclared,
            ),
            binding,
        )
    }

    @Test
    fun `bound sdk that is not a java sdk is not java`() {
        val binding = classifyModuleJdk(observation(bound = BoundSdkObservation("Kotlin SDK", "KotlinSDK", false, 3)))

        assertEquals(
            ModuleJdkFailure.NotJava(ModuleJdkText.of("Kotlin SDK"), ModuleJdkText.of("KotlinSDK")),
            (binding as ModuleJdkBinding.Unresolved).failure,
        )
    }

    @Test
    fun `java sdk without class roots supplies no jdk`() {
        val binding = classifyModuleJdk(observation(bound = BoundSdkObservation("corretto-17", "JavaSDK", true, 0)))

        assertEquals(
            ModuleJdkFailure.WithoutClasses(ModuleJdkText.of("corretto-17")),
            (binding as ModuleJdkBinding.Unresolved).failure,
        )
    }

    @Test
    fun `non jvm module needs no jdk even without an sdk`() {
        val binding = classifyModuleJdk(observation(requirement = ModuleJdkRequirement.NOT_JVM, bound = null))

        assertEquals(ModuleJdkBinding.NotRequired(ModuleJdkText.of("app.main")), binding)
    }

    @Test
    fun `log line is bounded and lists unresolved modules first`() {
        val resolved =
            (1..20).map { index ->
                classifyModuleJdk(
                    observation(module = "lib$index.main", bound = BoundSdkObservation("jbr", "JavaSDK", true, 70))
                )
            }
        val unresolved = classifyModuleJdk(observation(module = "common.main", declaredName = "corp-jdk", bound = null))

        val line = moduleJdkLogLine(ModuleJdkStage.DIAGNOSTIC_CHECK, resolved + unresolved)

        assertTrue(line.startsWith("kast_module_jdk "), line)
        val document = Json.parseToJsonElement(line.removePrefix("kast_module_jdk ")).jsonObject
        assertEquals(1, document.int("schemaVersion"))
        assertEquals("diagnostic_check", document.text("stage"))
        assertEquals(21, document.int("modules"))
        assertEquals(1, document.int("unresolved"))
        assertEquals(5, document.int("omitted"))
        val bindings = document.getValue("bindings").jsonArray.map { it.jsonObject }
        assertEquals(MODULE_JDK_LOG_BINDINGS, bindings.size)
        val first = bindings.first()
        assertEquals("unregistered", first.text("type"))
        assertEquals("common.main", first.text("module"))
        assertEquals("MODULE", first.text("source"))
        assertEquals("corp-jdk", first.text("sdk"))
        assertEquals("resolved", bindings[1].text("type"))
        assertEquals(70, bindings[1].int("classRoots"))
    }

    @Test
    fun `names are clipped so one binding stays bounded`() {
        val binding = classifyModuleJdk(observation(module = "m".repeat(1_000), declaredName = "s".repeat(1_000)))

        val unresolved = binding as ModuleJdkBinding.Unresolved
        assertEquals(ModuleJdkText.MAXIMUM_CHARACTERS, unresolved.module.value.length)
        assertEquals(
            ModuleJdkText.MAXIMUM_CHARACTERS,
            (unresolved.failure as ModuleJdkFailure.Unregistered).name.value.length,
        )
    }

    private fun observation(
        module: String = "app.main",
        requirement: ModuleJdkRequirement = ModuleJdkRequirement.JVM,
        source: ModuleJdkSource = ModuleJdkSource.MODULE,
        declaredName: String? = "temurin-17",
        bound: BoundSdkObservation? = null,
    ) = ModuleJdkObservation(module, requirement, source, declaredName, bound)

    private fun JsonObject.text(name: String): String = getValue(name).jsonPrimitive.content

    private fun JsonObject.int(name: String): Int = getValue(name).jsonPrimitive.int
}
