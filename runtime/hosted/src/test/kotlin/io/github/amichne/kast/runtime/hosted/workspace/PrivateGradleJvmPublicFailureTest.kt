package io.github.amichne.kast.runtime.hosted.workspace

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.GradleJvmRejection
import io.github.amichne.kast.protocol.contract.GradleJvmRejectionReason
import io.github.amichne.kast.protocol.contract.GradleJvmSource
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.IdeProjectTarget
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshFailure
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshResult
import io.github.amichne.kast.runtime.hosted.lifecycle.NativeWorkspacePreparation
import io.github.amichne.kast.runtime.hosted.lifecycle.awaitLifecycleRefresh
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class PrivateGradleJvmPublicFailureTest {
    private val declared = PrivateGradleJvmDeclaration.GradleProperty("/private/jdk")

    @Test
    fun `a missing distribution keeps its own failure without JVM evidence`() = runTest {
        val rejected =
            rejectPrivateGradleJvmSettings(
                    PrivateGradleJvmFailure.GRADLE_DISTRIBUTION_UNAVAILABLE,
                    PrivateGradleJvmDeclaration.Unspecified,
                )
                .failure
        assertEquals(WorkspaceRefreshResult.Rejected(WorkspaceRefreshFailure.GRADLE_DISTRIBUTION_UNAVAILABLE), rejected)
        assertEquals(
            IdeLifecycleResult.Blocked(IdeLifecycleFailure.GRADLE_DISTRIBUTION_UNAVAILABLE),
            lifecycle(rejected),
        )
    }

    @Test
    fun `each unavailable JVM keeps its specific public reason across the lifecycle wire`() = runTest {
        val failures = PrivateGradleJvmFailure.entries - PrivateGradleJvmFailure.GRADLE_DISTRIBUTION_UNAVAILABLE
        for (failure in failures) {
            val declaration =
                when (failure) {
                    PrivateGradleJvmFailure.DECLARED_HOME_INVALID,
                    PrivateGradleJvmFailure.DECLARED_JAVA_UNSUPPORTED -> declared
                    else -> PrivateGradleJvmDeclaration.Unspecified
                }
            val rejected = failure.publicFailure(declaration)
            assertEquals(WorkspaceRefreshFailure.GRADLE_JVM_UNAVAILABLE, rejected.reason)
            val result = lifecycle(rejected)
            assertEquals(IdeLifecycleFailure.GRADLE_JVM_UNAVAILABLE, result.reason)
            assertEquals(failure.name, checkNotNull(result.gradleJvm).reason.name)
        }
    }

    @Test
    fun `selected settings distinguish invalid and incompatible declarations from failed discovery`() {
        val local = PrivateGradleJvmDeclaration.LocalProperty(declared.home)
        val invalid = GradleJavaHomeCompatibility.INVALID_HOME
        val unsupported = GradleJavaHomeCompatibility.UNSUPPORTED_JAVA
        assertEquals(
            GradleJvmRejection(GradleJvmRejectionReason.DECLARED_HOME_INVALID, GradleJvmSource.GRADLE_PROPERTY),
            failure(declared, invalid),
        )
        assertEquals(
            GradleJvmRejection(GradleJvmRejectionReason.DECLARED_JAVA_UNSUPPORTED, GradleJvmSource.GRADLE_PROPERTY),
            failure(declared, unsupported),
        )
        assertEquals(
            GradleJvmRejection(GradleJvmRejectionReason.DECLARED_HOME_INVALID, GradleJvmSource.LOCAL_PROPERTY),
            failure(local, invalid),
        )
        assertEquals(
            GradleJvmRejection(GradleJvmRejectionReason.NO_COMPATIBLE_LOCAL_JDK, GradleJvmSource.DISCOVERY),
            failure(PrivateGradleJvmDeclaration.Unspecified, unsupported),
        )
    }

    @Test
    fun `a compatible full JDK binds the declared Gradle property`() {
        val result =
            privateGradleJvmBinding(
                declared,
                "/bundled",
                mapOf(declared.home to GradleJavaHomeCompatibility.COMPATIBLE),
            )
        assertEquals(PrivateGradleJvmAuthority.GRADLE_PROPERTY, (result as Refinement.Refined).value.authority)
    }

    private fun failure(
        declaration: PrivateGradleJvmDeclaration,
        observation: GradleJavaHomeCompatibility,
    ): GradleJvmRejection {
        val result = privateGradleJvmBinding(declaration, declared.home, mapOf(declared.home to observation))
        val rejected = rejectPrivateGradleJvmSettings((result as Refinement.Rejected).failure, declaration)
        return checkNotNull(rejected.failure.gradleJvm)
    }

    private suspend fun lifecycle(rejection: WorkspaceRefreshResult.Rejected): IdeLifecycleResult.Blocked {
        val operation = (NativeWorkspacePreparation.admit("open", 1000, { 0L }) as Refinement.Refined).value
        val result =
            awaitLifecycleRefresh(
                IdeProjectTarget("host", "project", "/workspace"),
                operation,
                rejection,
                { error("Rejected initial link cannot poll") },
                {},
            )
        val wire = Json.encodeToString(IdeLifecycleResult.serializer(), result)
        assertFalse(wire.contains(declared.home))
        return Json.decodeFromString(IdeLifecycleResult.serializer(), wire) as IdeLifecycleResult.Blocked
    }
}
