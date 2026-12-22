package io.github.amichne.kast.distribution.cli

import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class WorkspaceIndexImportTest {
    @Test
    fun `an absent artifact is named and writes nothing`(@TempDir temporary: Path) {
        val store = artifactStore(temporary)
        val runtime = containerRuntimeFixture(store)
        val absent = temporary.resolve("absent.zip")
        val outcome = importWorkspaceIndex(store, runtime, store.sharedGradleHome, absent)
        assertEquals(WorkspaceIndexImport.NotFound(absent.toString()), outcome)
        assertTrue(indexImportFailure(outcome).contains(absent.toString()))
        assertEquals(emptyList<String>(), snapshots(store))
    }
}
