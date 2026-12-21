package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.project.Project
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.IdeProjectTarget
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class RegisteredLifecycleTargetTest {
    @TempDir lateinit var root: Path

    private val id = UUID.randomUUID()
    private val target
        get() = IdeProjectTarget(UUID.randomUUID().toString(), id.toString(), root.toRealPath().toString())

    @Test
    fun `reject malformed and unregistered targets before invoking the operation`() = runTest {
        val invalid = target.copy(project = "bad-id")
        assertEquals(
            IdeLifecycleResult.Blocked(IdeLifecycleFailure.INVALID_REQUEST),
            withRegisteredTarget(emptyMap(), invalid) { error("Malformed target reached operation") },
        )
        assertEquals(
            IdeLifecycleResult.Blocked(IdeLifecycleFailure.STALE_PROJECT),
            withRegisteredTarget(emptyMap(), target) { error("Unknown project reached operation") },
        )
    }

    @Test
    fun `only a live project at the expected canonical root reaches the operation`() = runTest {
        val expected = target
        val live = project(disposed = false)
        val stale = IdeLifecycleResult.Blocked(IdeLifecycleFailure.STALE_PROJECT)
        val wrong = expected.copy(root = root.resolve("other").toString())
        assertEquals(stale, withRegisteredTarget(mapOf(id to live), wrong) { error("Wrong root") })
        val disposed = project(disposed = true)
        assertEquals(stale, withRegisteredTarget(mapOf(id to disposed), expected) { error("Disposed project") })
        val result = IdeLifecycleResult.Released(expected)
        assertSame(
            result,
            withRegisteredTarget(mapOf(id to live), expected) {
                assertSame(live, it)
                result
            },
        )
    }

    private fun project(disposed: Boolean): Project =
        Proxy.newProxyInstance(Project::class.java.classLoader, arrayOf(Project::class.java)) { _, method, _ ->
            when (method.name) {
                "isDisposed" -> disposed
                "getBasePath" -> root.toString()
                else -> error("Unexpected native access ${method.name}")
            }
        } as Project
}
