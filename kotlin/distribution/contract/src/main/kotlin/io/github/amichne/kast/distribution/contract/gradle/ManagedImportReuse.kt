package io.github.amichne.kast.distribution.contract.gradle

import kotlinx.serialization.Serializable

/**
 * Whether a saved model is current, or why the import must run again. The Host logs each decision, and `kast baseline
 * verify` reads them to prove that a restored model was used.
 */
@Serializable
enum class ManagedImportReuse {
    CURRENT,
    NO_IMPORTED_MODEL,

    /** The saved model lacks the root build, so the reads that need it cannot answer; the import must run again. */
    ROOT_BUILD_MISSING,
    IMPORT_IDENTITY_CHANGED,
    TRACKER_UNAVAILABLE,
    INPUTS_UNAVAILABLE,
    GRADLE_HOME_FILE_UNAVAILABLE,
    DIRTY,
    INPUTS_CHANGED,

    /** The build logic differs from what the import read, or what it read is unknown. */
    BUILD_LOGIC_CHANGED,

    /**
     * The policy asks for a model that travels, and the import ran before it did, so it did not record its checkout.
     */
    CHECKOUT_NOT_RECORDED,

    /** The model comes from an archive, and nothing shows which checkout its import read. */
    ARCHIVED_CHECKOUT_UNKNOWN,

    /** The model comes from an archive, and a file that its import could read is another one here. */
    ARCHIVED_CHECKOUT_DIFFERS,

    /** The model comes from an archive, and its import left source in a build output that has none here. */
    GENERATED_SOURCES_ABSENT,

    /** The model comes from an archive, and the libraries that its import wrote cannot get their place here. */
    ARCHIVED_LIBRARIES_UNFIT,
    CACHED_LIBRARY_UNAVAILABLE,

    /**
     * A module's SDK was missing from this profile and could not be restored from verified Gradle data. The import must
     * bind it again.
     */
    MODULE_JDK_UNRESOLVED,

    /**
     * A root the imported model owns holds source on disk, but the IDE model has no root there: the directory did not
     * exist at import, as a generated source directory before its first build. Every query whose scope meets the root
     * is rejected until an import adds it, and unchanged build files would otherwise keep this model.
     */
    SOURCE_ROOT_UNIMPORTED,

    /** The imported source roots could not be set against the IDE model, so no unread source can be ruled out. */
    SOURCE_ROOTS_UNOBSERVED,;

    /** The line that the Host logs for this decision. */
    val event: String
        get() = EVENT + name

    companion object {
        private const val EVENT = "kast_managed_import_reuse outcome="

        /**
         * The decisions in the [lines] of a Host's log, in order. An unknown one ends them, so that a later decision is
         * never taken for the first.
         */
        fun decisions(lines: Sequence<String>): Sequence<ManagedImportReuse> =
            lines
                .filter { EVENT in it }
                .map { line -> entries.find { it.name == line.substringAfter(EVENT).trim() } }
                .takeWhile { it != null }
                .filterNotNull()
    }
}
