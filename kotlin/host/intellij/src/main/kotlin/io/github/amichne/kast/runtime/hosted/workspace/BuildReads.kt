package io.github.amichne.kast.runtime.hosted.workspace

import java.nio.file.Path
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Why nothing names the files that a build read. Then the whole checkout decides whether its model is current. */
@Serializable
internal enum class UnobservedCause {
    /** Gradle calls its listener an internal class, so a version can lack it. */
    NO_GRADLE_LISTENER,

    /** The Java of the daemon has no flight recorder. */
    NO_FLIGHT_RECORDER,

    /** The import ran without the script that observes the build, or the build did not reach its end. */
    NO_RESULT,

    /** The result has another shape than [ObservedReads]. */
    DAMAGED,
    TOO_MANY,
}

/** More places than a build script names. The IDE saves them in one property of the project. */
private const val MAXIMUM_PLACES = 10_000

/** What was at a place when the build looked at it. */
@Serializable
internal enum class PlaceKind {
    FILE,
    DIRECTORY,
    OTHER,
    ABSENT,

    /** The build looked more than once, and found different things. */
    CHANGED;

    fun merge(later: PlaceKind): PlaceKind = if (this == later) this else CHANGED
}

/** What the build found when it listed a directory. */
@Serializable
internal sealed interface ObservedListing {
    @Serializable @SerialName("NAMES") data class Names(val names: Set<String>) : ObservedListing

    @Serializable @SerialName("ABSENT") data object Absent : ObservedListing

    /** The build listed the directory more than once, and found different names. */
    @Serializable @SerialName("CHANGED") data object Changed : ObservedListing

    fun merge(later: ObservedListing): ObservedListing = if (this == later) this else Changed
}

/** What the init script `build-reads.init.gradle` writes about one build. Each path is absolute. */
@Serializable
internal sealed interface ObservedReads {
    /**
     * The build read the text of [contents], asked what kind of file each of [entries] is, and listed the names in each
     * of [listings]. Each value is what was there at that time.
     */
    @Serializable
    @SerialName("OBSERVED")
    data class Observed(
        val contents: Map<String, PlaceKind>,
        val entries: Map<String, PlaceKind>,
        val listings: Map<String, ObservedListing>,
    ) : ObservedReads

    @Serializable @SerialName("UNOBSERVED") data class Unobserved(val cause: UnobservedCause) : ObservedReads

    /** One import can run several builds. */
    operator fun plus(other: ObservedReads): ObservedReads =
        when (this) {
            is Unobserved -> this
            is Observed ->
                when (other) {
                    is Unobserved -> other
                    is Observed ->
                        Observed(
                            contents.merge(other.contents, PlaceKind::merge),
                            entries.merge(other.entries, PlaceKind::merge),
                            listings.merge(other.listings, ObservedListing::merge),
                        )
                }
        }

    /** The places below [top] that [counts] accepts. Another checkout has them at the same places. */
    fun below(top: Path, counts: (Path) -> Boolean): BuildReads =
        when (this) {
            is Unobserved -> BuildReads.Unrecorded(cause)
            is Observed -> {
                fun Map<String, *>.places() =
                    keys
                        .map {
                            top.fileSystem.getPath(it).normalize()
                        }
                        .filter { it.startsWith(top) && counts(it) }
                        .mapTo(sortedSetOf()) { top.relativize(it).toString() }
                val recorded = BuildReads.Recorded(contents.places(), entries.places(), listings.places())
                if (recorded.size > MAXIMUM_PLACES) BuildReads.Unrecorded(UnobservedCause.TOO_MANY) else recorded
            }
        }
}

private fun <Found : Any> Map<String, Found>.merge(
    other: Map<String, Found>,
    both: (Found, Found) -> Found,
): Map<String, Found> = toMutableMap().also { all -> for ((place, found) in other) all.merge(place, found, both) }

/** What an import shows about the files that its build read. The IDE saves it with the model. */
@Serializable
internal sealed interface BuildReads {
    /** The places of an [ObservedReads.Observed] as paths below the top directory of the checkout. */
    @Serializable
    @SerialName("RECORDED")
    data class Recorded(val contents: Set<String>, val entries: Set<String>, val listings: Set<String>) : BuildReads {
        val size: Int
            get() = contents.size + entries.size + listings.size
    }

    @Serializable @SerialName("UNRECORDED") data class Unrecorded(val cause: UnobservedCause) : BuildReads

    companion object {
        val NONE = Recorded(emptySet(), emptySet(), emptySet())
    }
}
