package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileDocumentSynchronizationVetoer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import io.github.amichne.kast.change.intellij.bindHostedEditFile
import io.github.amichne.kast.change.recovery.AddDeclarationRollbackFailure
import io.github.amichne.kast.change.recovery.AddDeclarationRollbackResult
import io.github.amichne.kast.change.recovery.EditFileObservation
import io.github.amichne.kast.change.recovery.EditFilePort
import io.github.amichne.kast.change.recovery.EditFileUnavailability
import io.github.amichne.kast.evidence.contract.RecoverySourcePath
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedReadPublicationFixture
import java.nio.file.Files
import java.nio.file.Path

private const val ORIGINAL = "val é = 1\r\n"
private const val EDITED = "val é = 2\r\n"

/** The only adapter that writes the original of an edit, over a real document and a real file. */
class NativeEditFileTest : NativeSmartModeFixtureTest() {
    fun testTheOriginalReachesTheFileAndItsOpenDocument() {
        val path = source("Restored.kt", EDITED)
        val document = open(path)
        assertEquals(AddDeclarationRollbackResult.RolledBack, restore(editFile(path)))
        assertEquals(ORIGINAL, Files.readString(path))
        runInEdtAndWait {
            assertEquals("val é = 1\n", document.text)
            assertFalse(FileDocumentManager.getInstance().isDocumentUnsaved(document))
            assertTrue(PsiDocumentManager.getInstance(project).isCommitted(document))
        }
    }

    fun testAnEmptyFileGetsTheOriginal() {
        val path = source("Empty.kt", "")
        assertEquals(AddDeclarationRollbackResult.RolledBack, restore(editFile(path)))
        assertEquals(ORIGINAL, Files.readString(path))
    }

    fun testTextThatIsOnlyInTheEditorIsKept() {
        val path = source("Typed.kt", EDITED)
        val document = open(path)
        val file = editFile(path)
        val observed = content(file)
        runInEdtAndWait { WriteCommandAction.runWriteCommandAction(project) { document.setText("val typed = 3\n") } }
        assertEquals(EditFileObservation.Unavailable(EditFileUnavailability.UNSAVED), file.observe())
        assertRejected(AddDeclarationRollbackFailure.CONTENT_DIVERGED, restore(file, observed))
        assertEquals(EDITED, Files.readString(path))
        runInEdtAndWait {
            assertEquals("val typed = 3\n", document.text)
            FileDocumentManager.getInstance().reloadFromDisk(document)
        }
    }

    fun testContentThatChangedAfterTheObservationIsKept() {
        val path = source("Changed.kt", EDITED)
        val file = editFile(path)
        val observed = content(file)
        Files.writeString(path, "val later = 4\n")
        assertRejected(AddDeclarationRollbackFailure.CONTENT_DIVERGED, restore(file, observed))
        assertEquals("val later = 4\n", Files.readString(path))
    }

    /** The open document would write its old text back later, so neither this restore nor the next may end the edit. */
    fun testARefusedReloadIsNoConfirmation() {
        val path = source("Veto.kt", EDITED)
        val document = open(path)
        val veto =
            object : FileDocumentSynchronizationVetoer() {
                override fun mayReloadFileContent(file: VirtualFile, candidate: Document) = candidate !== document
            }
        ExtensionTestUtil.maskExtensions(
            FileDocumentSynchronizationVetoer.EP_NAME,
            FileDocumentSynchronizationVetoer.EP_NAME.extensionList + veto,
            testRootDisposable,
        )
        assertRejected(AddDeclarationRollbackFailure.WRITE_REJECTED, restore(editFile(path)))
        assertEquals(ORIGINAL, Files.readString(path))
        assertEquals("val é = 2\n", document.text)
        assertEquals(EditFileObservation.Unavailable(EditFileUnavailability.UNSAVED), editFile(path).observe())
    }

    fun testAnOpenDocumentFollowsAChangeOutsideTheIde() {
        val path = source("Outside.kt", EDITED)
        val document = open(path)
        Files.writeString(path, ORIGINAL)
        assertEquals(ORIGINAL, content(editFile(path)).bytes.decodeToString())
        assertEquals("val é = 1\n", document.text)
    }

    fun testOnlyACopyOfTheOriginalIsRemoved() {
        val path = source("Copied.kt", ORIGINAL)
        val copy = source("Copied.kt~", "val mine = 5\n")
        val file = editFile(path)
        file.discardCopy(ORIGINAL.toByteArray())
        assertTrue(Files.exists(copy))
        Files.writeString(copy, ORIGINAL)
        file.discardCopy(ORIGINAL.toByteArray())
        assertFalse(Files.exists(copy))
        assertEquals(ORIGINAL, Files.readString(path))
    }

    private fun source(name: String, text: String): Path {
        val directory = Files.createDirectories(Path.of(checkNotNull(project.basePath))).toRealPath()
        return Files.writeString(directory.resolve(name), text)
    }

    /** The IDE holds documents weakly, so the caller keeps the result as an open editor would. */
    private fun open(path: Path): Document = runInEdtAndGet {
        val file = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path))
        checkNotNull(FileDocumentManager.getInstance().getDocument(file))
    }

    private fun editFile(path: Path): EditFilePort {
        val context = HostedReadPublicationFixture().context
        val guard = context.prepareWriteObservation(context.authority.reference, context.model).refined()
        val source = RecoverySourcePath.parse(path.toString()).refined()
        return bindHostedEditFile(project = project, source = source, guard = guard, limits = ReadLimits.Default)
    }

    private fun content(file: EditFilePort): EditFileObservation.Content =
        when (val observed = file.observe()) {
            is EditFileObservation.Content -> observed
            EditFileObservation.Missing,
            is EditFileObservation.Unavailable -> error("The fixture file has content, but got $observed")
        }

    private fun restore(file: EditFilePort, observed: EditFileObservation.Content = content(file)) =
        file.write(observed, ORIGINAL.toByteArray())

    private fun assertRejected(failure: AddDeclarationRollbackFailure, result: AddDeclarationRollbackResult) =
        assertEquals(AddDeclarationRollbackResult.Rejected(failure), result)

    private fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("The fixture is invalid: $failure")
        }
}
