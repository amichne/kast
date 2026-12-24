package io.github.amichne.kast.workspace.intellij.read

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class UnresolvedSourceScopeTest {
    @Test
    fun `only the file system proves that an unresolved scope is absent`(@TempDir directory: Path) {
        val created = Files.createFile(directory.resolve("Created.kt"))
        assertEquals(ProjectSourceFileFailure.UNAVAILABLE, unresolvedSourceScope(created))
        assertEquals(ProjectSourceFileFailure.ABSENT, unresolvedSourceScope(directory.resolve("Missing.kt")))
    }
}
