package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.runInEdtAndWait
import io.github.amichne.kast.change.intellij.CleanedSourceWrite
import io.github.amichne.kast.diagnostic.intellij.inspection.InspectionPurpose
import io.github.amichne.kast.protocol.contract.InspectionFileGapReason
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlinx.coroutines.runBlocking

private const val REDUNDANT = "package app\n\nclass Empty()\n\nfun work(): Unit {\n    println()\n}\n"
private val BOTH = profileOf("RemoveEmptyPrimaryConstructor", "RedundantUnitReturnType")

class NativeInspectionCleanupTest : NativeInspectionFixtureTest() {
    fun testACleanupAppliesBothRulesAndTheNextOneFindsNothing() = runBlocking {
        val path = source(REDUNDANT)
        val _ = Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwxrw-r--"))
        assertEquals(emptyList<String>(), cleaned(path, BOTH).report().rules())
        assertEquals("package app\n\nclass Empty\n\nfun work() {\n    println()\n}\n", path.text())
        assertEquals("rwxrw-r--", PosixFilePermissions.toString(Files.getPosixFilePermissions(path)))
        assertEquals(listOf(path.fileName), Files.list(path.parent).use { files -> files.map { it.fileName }.toList() })
        val again = inspect(listOf(path), BOTH, InspectionPurpose.CLEANUP)
        assertEquals(emptyList<String>(), again.report().rules())
        assertTrue(again.report().gaps.isEmpty())
        assertTrue(again.edits().isEmpty())
    }

    fun testOnlyTheEnabledRuleEdits() = runBlocking {
        val path = source(REDUNDANT)
        val _ = cleaned(path, profileOf("RemoveEmptyPrimaryConstructor"))
        assertEquals(REDUNDANT.replace("Empty()", "Empty"), path.text())
    }

    fun testWindowsLineEndsAndTheByteOrderMarkStay() = runBlocking {
        val text = "\uFEFF" + REDUNDANT.replace("\n", "\r\n")
        val path = source(text)
        val _ = cleaned(path, BOTH)
        assertEquals(text.replace("Empty()", "Empty").replace("(): Unit", "()"), path.text())
    }

    fun testAnInspectionThatIsNotForCleanupEditsNothing() = runBlocking {
        val path = source("package app\n\nfun work() {\n    val unused = 1\n    println()\n}\n")
        val inspected = inspect(listOf(path), profileOf("UnusedVariable", "FunctionName"), InspectionPurpose.CLEANUP)
        assertTrue(inspected.edits().isEmpty())
        assertTrue(inspected.report().cleanups().toString(), inspected.report().cleanups().none { "AVAILABLE" in it })
    }

    fun testANewerTextOnDiskIsKeptInEveryFile() = runBlocking {
        val (first, second) = sources(mapOf("app/A.kt" to REDUNDANT, "app/b/B.kt" to REDUNDANT.replace("app", "app.b")))
        val before = first.text()
        val inspected = inspect(listOf(first, second), BOTH, InspectionPurpose.CLEANUP)
        assertEquals(2, inspected.edits().size)
        val newer = second.text() + "\nval later = 1\n"
        val _ = Files.writeString(second, newer)
        assertEquals(CleanedSourceWrite.SourceChanged, inspected.write())
        assertEquals(before, first.text())
        assertEquals(newer, second.text())
    }

    fun testAnEditThatWasUndoneOutsideTheIdeIsFoundAgain() = runBlocking {
        val path = source(REDUNDANT)
        val _ = cleaned(path, BOTH)
        val _ = Files.writeString(path, REDUNDANT)
        val stale = inspect(listOf(path), BOTH).report()
        // The IDE has not read the restored text yet, so the answer has a gap and does not look clean.
        assertEquals(
            listOf(InspectionFileGapReason.SOURCE_DIFFERS_FROM_DISK),
            stale.gaps.files.values.map { it.reason },
        )
        checkNotNull(LocalFileSystem.getInstance().findFileByNioFile(path)).refresh(false, false)
        runInEdtAndWait { PsiDocumentManager.getInstance(project).commitAllDocuments() }
        assertEquals(2, inspect(listOf(path), BOTH).report().rules().size)
    }

    fun testAReadPermitsOneWrite() = runBlocking {
        val path = source(REDUNDANT)
        val inspected = inspect(listOf(path), BOTH, InspectionPurpose.CLEANUP)
        val guard = currentRead()
        guard.close()
        assertEquals(CleanedSourceWrite.SourceChanged, inspected.write(guard))
        assertEquals(REDUNDANT, path.text())
    }

    fun testAFileWithACompilerErrorIsNotCleaned() = runBlocking {
        val path = source(REDUNDANT + "\nval broken: Int = \"text\"\n")
        val inspected = inspect(listOf(path), BOTH, InspectionPurpose.CLEANUP)
        assertTrue(inspected.edits().isEmpty())
        assertEquals(
            listOf("RemoveEmptyPrimaryConstructor:FILE_NOT_CLEANED", "RedundantUnitReturnType:FILE_NOT_CLEANED"),
            inspected.report().cleanups(),
        )
        assertEquals(
            listOf(InspectionFileGapReason.COMPILER_ERRORS),
            inspected.report().gaps.files.values.map { it.reason },
        )
    }

    fun testMixedLineEndsAreAGap() = runBlocking {
        val path = source(REDUNDANT.replaceFirst("\n", "\r\n"))
        val inspected = inspect(listOf(path), BOTH, InspectionPurpose.CLEANUP)
        assertTrue(inspected.edits().isEmpty())
        assertEquals(
            listOf(InspectionFileGapReason.MIXED_LINE_ENDS),
            inspected.report().gaps.files.values.map { it.reason },
        )
    }
}
