package io.github.amichne.kast.evidence.read

import io.github.amichne.kast.kernel.LiveReadContentView
import io.github.amichne.kast.kernel.LiveReadEvidence
import io.github.amichne.kast.kernel.LiveReadEvidenceFailure
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.FileSystem
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.UUID

enum class ReadRootFailure {
    NOT_ABSOLUTE,
    NOT_NORMALIZED,
}

/** Detached spelling only. Neither existence, canonical identity nor authority to read follows from syntax. */
@JvmInline
value class NormalizedReadRoot private constructor(val spelling: String) {
    companion object {
        fun fromPath(path: Path): Refinement<NormalizedReadRoot, ReadRootFailure> = check(path, path.toString())

        internal fun interpret(
            fileSystem: FileSystem,
            text: String,
        ): Refinement<NormalizedReadRoot, LiveReadEvidenceFailure> {
            val path =
                try {
                    fileSystem.getPath(text)
                } catch (_: InvalidPathException) {
                    return Refinement.Rejected(LiveReadEvidenceFailure.INVALID_ROOT)
                }
            return when (val result = check(path, text)) {
                is Refinement.Refined -> result
                is Refinement.Rejected -> Refinement.Rejected(LiveReadEvidenceFailure.INVALID_ROOT)
            }
        }

        private fun check(path: Path, spelling: String): Refinement<NormalizedReadRoot, ReadRootFailure> =
            when {
                !path.isAbsolute -> Refinement.Rejected(ReadRootFailure.NOT_ABSOLUTE)
                path.normalize() != path -> Refinement.Rejected(ReadRootFailure.NOT_NORMALIZED)
                else -> Refinement.Refined(NormalizedReadRoot(spelling))
            }
    }
}

/** Reads the detached document with an explicit path provider. Syntax is admitted before epoch and version. */
class ReadRootSyntax(private val fileSystem: FileSystem) {
    fun decode(
        workspaceRoot: String,
        host: UUID,
        epoch: Long,
        contentView: LiveReadContentView,
        version: Int,
    ): Refinement<LiveReadEvidence, LiveReadEvidenceFailure> =
        when (val root = NormalizedReadRoot.interpret(fileSystem, workspaceRoot)) {
            is Refinement.Refined -> LiveReadEvidence.create(root.value, host, epoch, contentView, version)
            is Refinement.Rejected -> root
        }
}
