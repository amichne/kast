package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.project.Project
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Real SDK DTOs characterize defaults without project effects or application startup. */
class OpenProjectTaskDefaultTest {
    @Test
    fun `the non-inline factory keeps SDK project opening options and the import hook`() {
        val native = IdeLifecycleNative(IdeLifecycleState(UUID.randomUUID()))
        val hook: suspend (Project) -> Boolean = { true }
        for (headless in listOf(false, true)) {
            for (newProject in listOf(false, true)) {
                val expected = OpenProjectTask {
                    forceOpenInNewFrame = !headless
                    forceReuseFrame = false
                    projectToClose = null
                    showWelcomeScreen = false
                    runConversionBeforeOpen = false
                    isNewProject = newProject
                    beforeOpen = hook
                    useDefaultProjectAsTemplate = false
                }
                val actual = native.projectOpenOptions(IdeLifecycleProjectOpen(headless, newProject, hook))
                assertEquals(expected.forceOpenInNewFrame, actual.forceOpenInNewFrame)
                assertEquals(expected.forceReuseFrame, actual.forceReuseFrame)
                assertEquals(expected.projectToClose, actual.projectToClose)
                assertEquals(expected.showWelcomeScreen, actual.showWelcomeScreen)
                assertEquals(expected.runConversionBeforeOpen, actual.runConversionBeforeOpen)
                assertEquals(expected.runConfigurators, actual.runConfigurators)
                assertEquals(expected.isNewProject, actual.isNewProject)
                assertEquals(expected.beforeOpenTasks, actual.beforeOpenTasks)
                assertEquals(expected.useDefaultProjectAsTemplate, actual.useDefaultProjectAsTemplate)
            }
        }
    }

    @Test
    fun `direct project tasks keep configurators disabled for new and existing projects`() {
        val getter = OpenProjectTask::class.java.getMethod("getRunConfigurators")
        assertTrue(getter.returnType in setOf(Boolean::class.javaPrimitiveType, Boolean::class.javaObjectType))
        for (newProject in listOf(false, true)) {
            val task = OpenProjectTask { isNewProject = newProject }
            assertNotEquals(true, getter.invoke(task), "Direct ProjectManager opening must not request configurators")
        }
        val location = OpenProjectTask::class.java.protectionDomain.codeSource.location
        println("SDK configurator getter: ${getter.returnType.name}, $location")
    }

    @Test
    fun `an enabled SDK task remains distinguishable from its disabled default`() {
        val getter = OpenProjectTask::class.java.getMethod("getRunConfigurators")
        val enabled = OpenProjectTask {
            javaClass.getMethod("setRunConfigurators", getter.returnType).invoke(this, true)
        }
        assertEquals(true, getter.invoke(enabled))
    }
}
