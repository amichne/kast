package io.github.amichne.kast.distribution.managed

import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

private val ROOT_MARKERS = listOf("settings.gradle.kts", "settings.gradle")

/** A canonical directory proven to own the repository's Gradle settings marker. */
class CanonicalRoot internal constructor(val path: Path) {
    override fun equals(other: Any?): Boolean = other is CanonicalRoot && path == other.path

    override fun hashCode(): Int = path.hashCode()

    override fun toString(): String = "CanonicalRoot(path=$path)"
}

sealed interface CanonicalRootDiscovery {
    data class Discovered(val root: CanonicalRoot) : CanonicalRootDiscovery

    data class Rejected(val failure: CanonicalRootFailure) : CanonicalRootDiscovery
}

@kotlinx.serialization.Serializable
enum class CanonicalRootFailure {
    START_UNAVAILABLE,
    START_NOT_DIRECTORY,
    ROOT_MARKER_NOT_FOUND,
    INVALID_ROOT_MARKER,
}

fun interface CanonicalRootDiscoverer {
    /**
     * Proof transition: `Path -> CanonicalRootDiscovery`.
     *
     * Establishes the nearest canonical, settings-owned repository directory. [CanonicalRootFailure] is the closed
     * expected failure. The canonical path may be extracted only for exact-root process and socket admission.
     */
    fun discover(start: Path): CanonicalRootDiscovery
}

/** Filesystem-backed nearest-owner root discovery. */
object FilesystemCanonicalRootDiscovery : CanonicalRootDiscoverer {
    override fun discover(start: Path): CanonicalRootDiscovery {
        val canonicalStart =
            try {
                start.toRealPath()
            } catch (_: IOException) {
                return CanonicalRootDiscovery.Rejected(CanonicalRootFailure.START_UNAVAILABLE)
            } catch (_: SecurityException) {
                return CanonicalRootDiscovery.Rejected(CanonicalRootFailure.START_UNAVAILABLE)
            }
        if (!Files.isDirectory(canonicalStart, LinkOption.NOFOLLOW_LINKS)) {
            return CanonicalRootDiscovery.Rejected(CanonicalRootFailure.START_NOT_DIRECTORY)
        }

        var candidate = canonicalStart
        while (true) {
            val markers = ROOT_MARKERS.map(candidate::resolve).filter { Files.exists(it, LinkOption.NOFOLLOW_LINKS) }
            if (markers.any { !Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }) {
                return CanonicalRootDiscovery.Rejected(CanonicalRootFailure.INVALID_ROOT_MARKER)
            }
            if (markers.isNotEmpty()) {
                return CanonicalRootDiscovery.Discovered(CanonicalRoot(candidate))
            }
            // A nested checkout or worktree must never inherit another repository's settings.
            if (Files.exists(candidate.resolve(".git"), LinkOption.NOFOLLOW_LINKS)) {
                return CanonicalRootDiscovery.Rejected(CanonicalRootFailure.ROOT_MARKER_NOT_FOUND)
            }
            when (val parent = parentOf(candidate)) {
                is CanonicalParent.Parent -> candidate = parent.path
                CanonicalParent.FilesystemRoot ->
                    return CanonicalRootDiscovery.Rejected(CanonicalRootFailure.ROOT_MARKER_NOT_FOUND)
            }
        }
    }
}

/** The settings-owned directories directly below a folder that has no owner of its own. */
sealed interface CanonicalRootsBelow {
    data object None : CanonicalRootsBelow

    data class One(val root: CanonicalRoot) : CanonicalRootsBelow

    /** At least two roots, in path order. */
    data class Several(val first: CanonicalRoot, val second: CanonicalRoot, val rest: List<CanonicalRoot>) :
        CanonicalRootsBelow {
        val roots: List<CanonicalRoot>
            get() = listOf(first, second) + rest
    }

    /** The folder's entries could not be listed. */
    data object Unreadable : CanonicalRootsBelow
}

/**
 * Finds the projects of a session that starts above its checkouts, such as a cloud session with several repositories.
 * It reads one level only, and follows no symbolic link.
 */
fun canonicalRootsBelow(start: Path): CanonicalRootsBelow {
    val roots =
        try {
            Files.newDirectoryStream(start.toRealPath()) { Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }
                .use { children -> children.sorted().flatMap(::ownRoot) }
        } catch (_: IOException) {
            return CanonicalRootsBelow.Unreadable
        } catch (_: DirectoryIteratorException) {
            return CanonicalRootsBelow.Unreadable
        } catch (_: SecurityException) {
            return CanonicalRootsBelow.Unreadable
        }
    return when (roots.size) {
        0 -> CanonicalRootsBelow.None
        1 -> CanonicalRootsBelow.One(roots[0])
        else -> CanonicalRootsBelow.Several(roots[0], roots[1], roots.drop(2))
    }
}

/** A child that inherits its root from an ancestor owns none. */
private fun ownRoot(child: Path): List<CanonicalRoot> =
    when (val found = FilesystemCanonicalRootDiscovery.discover(child)) {
        is CanonicalRootDiscovery.Discovered -> listOf(found.root).filter { it.path == child }
        is CanonicalRootDiscovery.Rejected -> emptyList()
    }

private sealed interface CanonicalParent {
    data class Parent(val path: Path) : CanonicalParent

    data object FilesystemRoot : CanonicalParent
}

private fun parentOf(path: Path): CanonicalParent =
    path.parent?.let(CanonicalParent::Parent) ?: CanonicalParent.FilesystemRoot
