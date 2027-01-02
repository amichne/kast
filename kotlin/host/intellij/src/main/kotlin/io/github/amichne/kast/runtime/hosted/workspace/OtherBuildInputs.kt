package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.project.Project
import io.github.amichne.kast.distribution.contract.gradle.SavedGradleImport
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.SortedMap
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** What decides the model and has no content of one file, by names that are the same in another checkout. */
internal class RecordedFacts(val byName: SortedMap<String, String>, val lastChange: FileTime = FileTime.fromMillis(0))

/** The [files] of a checkout, and what its import read of them. */
internal class CheckoutReads(val files: ImportedCheckout, reads: BuildReads = BuildReads.NONE) {
    val inputs: OtherBuildInputs = OtherBuildInputs.of(reads, files)
}

/** How the places that a build looked at are after its import. */
internal enum class PlacesAfterImport {
    AS_FOUND,

    /**
     * The build found different things at one place, mostly because it wrote there. The others are as it found them.
     */
    VARIED,

    /** The build used something that is not there now. */
    OTHER,
}

/** The places of the checkout that decide the model and that no convention of Gradle names. */
internal sealed interface OtherBuildInputs {
    /** Whether an event for [file], or for a directory above such a place, can change the model. */
    fun holds(file: Path): Boolean

    /** Whether the build listed the directory of [file], so that its name can change the model and its text can not. */
    fun lists(file: Path): Boolean

    /** What a running Host must look at. The files need not exist. */
    fun watched(): BuildLogicSettings

    /** The files whose text decides, and that exist. */
    fun contents(): List<Path>

    fun facts(): RecordedFacts

    /** Without a record, only the time of the last change shows what changed during the import. */
    fun compare(observed: ObservedReads): PlacesAfterImport

    /** The places that the build read. */
    private class Read(private val reads: BuildReads.Recorded, private val checkout: ImportedCheckout) :
        OtherBuildInputs {
        private val contents = reads.contents.mapTo(linkedSetOf(), checkout.top::resolve)
        private val entries = reads.entries.map(checkout.top::resolve)
        private val listings = reads.listings.mapTo(hashSetOf(), checkout.top::resolve)

        override fun holds(file: Path): Boolean =
            listOf(contents, entries, listings).any { places -> places.any { it.startsWith(file) } }

        override fun lists(file: Path): Boolean = file.parent in listings && checkout.isInput(file)

        override fun watched() =
            BuildLogicSettings(
                // Also an absent place and a directory: a refresh looks at the nearest directory that exists.
                files = (contents + entries).toSet(),
                directories = listings,
            )

        override fun contents() = contents.filter { Files.isRegularFile(it) }

        override fun facts(): RecordedFacts {
            val facts = sortedMapOf<String, String>()
            reads.entries.zip(entries).associateTo(facts) { (name, entry) -> "entry $name" to kind(entry) }
            for (name in reads.listings) facts["listing $name"] = listing(checkout.top.resolve(name))
            return RecordedFacts(facts)
        }

        override fun compare(observed: ObservedReads): PlacesAfterImport =
            when (observed) {
                is ObservedReads.Unobserved -> PlacesAfterImport.AS_FOUND
                is ObservedReads.Observed ->
                    (observed.contents.at(contents, ::compareKind) +
                            observed.entries.at(entries, ::compareKind) +
                            observed.listings.at(listings, ::compareListing))
                        .maxOrNull() ?: PlacesAfterImport.AS_FOUND
            }

        private fun <Found> Map<String, Found>.at(
            places: Collection<Path>,
            compare: (Path, Found) -> PlacesAfterImport,
        ): List<PlacesAfterImport> = map { (name, found) ->
            checkout.top.fileSystem.getPath(name).normalize() to found
        }
            .filter { (place, _) -> place in places }
            .map { (place, found) -> compare(place, found) }

        private fun compareKind(place: Path, found: PlaceKind): PlacesAfterImport =
            when (found) {
                PlaceKind.CHANGED -> PlacesAfterImport.VARIED
                PlaceKind.FILE,
                PlaceKind.DIRECTORY,
                PlaceKind.OTHER,
                PlaceKind.ABSENT -> found.isStill(kindOf(place))
            }

        private fun compareListing(place: Path, found: ObservedListing): PlacesAfterImport =
            when (found) {
                is ObservedListing.Names -> listing(found.names.map(place::resolve)).isStill(listing(place))
                ObservedListing.Absent -> ABSENT.isStill(listing(place))
                ObservedListing.Changed -> PlacesAfterImport.VARIED
            }

        private fun <Found> Found.isStill(now: Found): PlacesAfterImport =
            if (this == now) PlacesAfterImport.AS_FOUND else PlacesAfterImport.OTHER

        private fun kind(entry: Path): String = kindOf(entry).name.lowercase()

        private fun kindOf(entry: Path): PlaceKind =
            when {
                Files.isRegularFile(entry) -> PlaceKind.FILE
                Files.isDirectory(entry) -> PlaceKind.DIRECTORY
                Files.exists(entry) -> PlaceKind.OTHER
                else -> PlaceKind.ABSENT
            }

        /** A build can choose by any name, also by that of a source file. */
        private fun listing(directory: Path): String =
            if (!Files.isDirectory(directory)) ABSENT
            else listing(CheckoutWalk(checkout.top) { false }.entriesOf(directory))

        private fun listing(entries: List<Path>): String =
            entries.filter(checkout::isInput).mapTo(sortedSetOf()) { it.fileName.toString() }.joinToString("/")
    }

    /** Nothing names the places, so each file of the checkout is one. */
    private class Whole(private val checkout: ImportedCheckout) : OtherBuildInputs {
        override fun holds(file: Path): Boolean = checkout.counts(file)

        /** [holds] has each name already. */
        override fun lists(file: Path): Boolean = false

        override fun watched(): BuildLogicSettings {
            val (directories, files) = reading().entries.keys.partition { it.endsWith("/") }
            return BuildLogicSettings(
                files = files.filterNot { it.endsWith("/${CheckoutWalk.SOURCE}") }.mapTo(hashSetOf(), ::place),
                directories = directories.mapTo(hashSetOf(), ::place),
            )
        }

        /** [facts] has them. */
        override fun contents() = emptyList<Path>()

        override fun facts(): RecordedFacts {
            val entries = reading().entries
            return RecordedFacts(
                byName = entries.mapValuesTo(sortedMapOf()) { it.value.content },
                lastChange = entries.values.maxOfOrNull { it.changed } ?: FileTime.fromMillis(0),
            )
        }

        override fun compare(observed: ObservedReads) = PlacesAfterImport.AS_FOUND

        private fun place(name: String): Path = checkout.top.resolve(name.trim('/'))

        private fun reading(): CheckoutReading =
            when (val read = checkout.read()) {
                is Refinement.Refined -> read.value
                is Refinement.Rejected -> throw CheckoutUnfit(read.failure)
            }
    }

    companion object {
        /** No list of names is this text, because no name has a slash. */
        private const val ABSENT = "/"

        fun of(reads: BuildReads, checkout: ImportedCheckout): OtherBuildInputs =
            when (reads) {
                is BuildReads.Recorded -> Read(reads, checkout)
                is BuildReads.Unrecorded -> Whole(checkout)
            }
    }
}

/** What the last import recorded. A model without a record is of an earlier [MANAGED_GRADLE_IMPORT_REVISION]. */
internal var Project.importedBuildReads: BuildReads
    get() =
        when (val saved = PropertiesComponent.getInstance(this).getValue(SavedGradleImport.BUILD_READS)) {
            null -> BuildReads.NONE
            else ->
                try {
                    Json.decodeFromString<BuildReads>(saved)
                } catch (_: SerializationException) {
                    BuildReads.Unrecorded(UnobservedCause.DAMAGED)
                }
        }
    set(reads) =
        PropertiesComponent.getInstance(this)
            .setValue(SavedGradleImport.BUILD_READS, Json.encodeToString<BuildReads>(reads))
