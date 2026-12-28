package io.github.amichne.kast.change.recovery

import io.github.amichne.kast.change.apply.SourceWriteAccess

enum class EditFileUnavailability {
    UNREADABLE,
    TOO_LARGE,
    READ_ONLY,

    /** The IDE holds text for the file that is not on disk. */
    UNSAVED,
}

/** The physical file of an edit at one moment. [Content] promises that the IDE had no other text for the file. */
sealed interface EditFileObservation {
    class Content(val bytes: ByteArray, val access: SourceWriteAccess) : EditFileObservation

    data object Missing : EditFileObservation

    data class Unavailable(val reason: EditFileUnavailability) : EditFileObservation
}

/** Access to the one file of an edit. [write] must refuse if the file no longer holds the bytes of its observation. */
interface EditFilePort {
    fun observe(): EditFileObservation

    fun write(expected: EditFileObservation.Content, original: ByteArray): AddDeclarationRollbackResult

    /** The IDE can leave a copy of the original beside the file. Removes it only if it holds exactly [original]. */
    fun discardCopy(original: ByteArray)
}
