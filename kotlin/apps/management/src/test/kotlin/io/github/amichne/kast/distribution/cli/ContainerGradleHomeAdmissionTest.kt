package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ContainerGradleHomeAdmissionTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `an explicit Gradle home that does not exist yet rejects as an invalid Gradle home`() {
        val platform = (ContainerPlatform.current() as Refinement.Refined).value
        val store = ContainerStore(temporary.toRealPath().resolve("manager"), platform)
        val workspace = Files.createDirectory(temporary.resolve("workspace")).toRealPath()
        val gradle = temporary.toRealPath().resolve("fresh-machine/.gradle")

        val admitted = store.admitCreation(ContainerCommand.Create(null, null, gradle.toString(), false), workspace)

        assertEquals(Refinement.Rejected(ContainerFailure.INVALID_GRADLE_HOME), admitted)
        assertFalse(Files.exists(gradle))
    }

    @Test
    fun `a shared workspace may name the store's shared Gradle home, as the Cloud session profile does`() {
        val platform = (ContainerPlatform.current() as Refinement.Refined).value
        val store = ContainerStore(temporary.toRealPath().resolve("manager"), platform)
        val workspace = Files.createDirectory(temporary.resolve("workspace")).toRealPath()
        Files.createDirectories(store.sharedGradleHome)
        val request = ContainerCommand.Create(null, null, store.sharedGradleHome.toString(), false)

        val shared = store.admitCreation(request, workspace, WorkspaceDependencySharing.SHARED)
        val private = store.admitCreation(request, workspace, WorkspaceDependencySharing.PRIVATE)

        val admitted = (shared as Refinement.Refined).value
        assertEquals(store.sharedGradleHome, admitted.gradleHome)
        assertEquals(WorkspaceDependencySharing.SHARED, admitted.dependencySharing)
        assertEquals(Refinement.Rejected(ContainerFailure.INVALID_GRADLE_HOME), private)
    }
}
