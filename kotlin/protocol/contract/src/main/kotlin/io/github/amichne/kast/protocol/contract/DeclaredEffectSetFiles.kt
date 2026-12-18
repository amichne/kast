package io.github.amichne.kast.protocol.contract

/** One file read at the effect boundary. */
sealed interface CallbackEffectFileRead {
    class Found(val bytes: ByteArray) : CallbackEffectFileRead

    data object Missing : CallbackEffectFileRead

    data object Unreadable : CallbackEffectFileRead

    data object Oversized : CallbackEffectFileRead
}

/** One glob expansion at the effect boundary. */
sealed interface CallbackEffectGlobExpansion {
    /** Every regular file under the glob's base that matches it; may be empty. */
    data class Matched(val paths: List<DeclaredEffectSetPath>) : CallbackEffectGlobExpansion

    /** A match resolved, through a link, to a file outside the workspace root. */
    data object OutsideWorkspace : CallbackEffectGlobExpansion

    data object Unreadable : CallbackEffectGlobExpansion
}

/** Whether the workspace root holds [LEGACY_CALLBACK_EFFECT_MANIFEST_FILE]. */
sealed interface LegacyManifestPresence {
    data object Present : LegacyManifestPresence

    data object Absent : LegacyManifestPresence
}

/** The only effects set ingress needs, all relative to one workspace root. */
interface DeclaredEffectSetFiles {
    fun manifest(): CallbackEffectFileRead

    fun legacyManifest(): LegacyManifestPresence

    fun expand(glob: DeclaredEffectSetGlob): CallbackEffectGlobExpansion

    fun read(path: DeclaredEffectSetPath): CallbackEffectFileRead
}
