package io.github.amichne.kast.distribution.cli

import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * How much indexing work a donor saves its recipient, best first. Every donor already passes the same gates: the same
 * IDE distribution, the same Gradle home and a settled index. The order of the cases is the rank.
 */
@Serializable
internal enum class WorkspaceSeedAffinity {
    /** The donor is an earlier generation of the same workspace, so its Gradle model is reused too. */
    @SerialName("SAME_WORKSPACE") SAME_WORKSPACE,

    /** The Gradle build files are the same, so the donor indexed the same library JARs. */
    @SerialName("SAME_BUILD_INPUTS") SAME_BUILD_INPUTS,

    /** The donor is another checkout of the same Git repository, so most library JARs are likely the same. */
    @SerialName("SAME_REPOSITORY") SAME_REPOSITORY,

    /** Only the gates hold: the JDK indexes and the libraries that the two builds happen to share. */
    @SerialName("COMPATIBLE") COMPATIBLE,

    /** The receipt was written before Kast ranked donors. */
    @SerialName("UNRECORDED") UNRECORDED,
}

/** The Git common directory of a checkout: one value for a main checkout and all of its linked worktrees. */
@JvmInline internal value class GitCommonDirectory(val path: Path)

/** A digest of the Gradle build files of one checkout, by relative path and content. */
@JvmInline internal value class BuildInputDigest(val hex: String)

/** What a checkout shares with another. Each part is absent when the checkout cannot be read. */
internal class WorkspaceSeedIdentity(
    private val repository: GitCommonDirectory?,
    private val buildInputs: BuildInputDigest?,
) {
    /** The rank of [donor] for a recipient with this identity. */
    fun affinity(donor: WorkspaceSeedIdentity): WorkspaceSeedAffinity =
        if (buildInputs != null && buildInputs == donor.buildInputs) WorkspaceSeedAffinity.SAME_BUILD_INPUTS
        else if (repository != null && repository == donor.repository) WorkspaceSeedAffinity.SAME_REPOSITORY
        else WorkspaceSeedAffinity.COMPATIBLE

    /** The same build files alone do not authorize interrupting another checkout. */
    fun matchesIdleDonor(checkout: Path): Boolean {
        if (repository == null || buildInputs == null) return false
        return repository == gitCommonDirectory(checkout) && buildInputs == buildInputDigest(checkout)
    }

    companion object {
        fun of(checkout: Path): WorkspaceSeedIdentity =
            WorkspaceSeedIdentity(gitCommonDirectory(checkout), buildInputDigest(checkout))
    }
}

/**
 * The Git common directory above [checkout]. A `.git` directory is its own common directory. A `.git` file of a linked
 * worktree names its administration directory, whose `commondir` names the common one.
 */
internal fun gitCommonDirectory(checkout: Path): GitCommonDirectory? =
    try {
        generateSequence(checkout) { it.parent }
            .firstOrNull { Files.exists(it.resolve(".git"), NOFOLLOW_LINKS) }
            ?.let { commonDirectory(it.resolve(".git")) }
    } catch (_: IOException) {
        null
    } catch (_: InvalidPathException) {
        null
    }

private fun commonDirectory(marker: Path): GitCommonDirectory? {
    if (Files.isDirectory(marker, NOFOLLOW_LINKS)) return GitCommonDirectory(marker.toRealPath())
    val administration = marker.parent.resolve(gitPointer(marker, "gitdir: ") ?: return null).toRealPath()
    val common = gitPointer(administration.resolve("commondir"), "") ?: return null
    return GitCommonDirectory(administration.resolve(common).toRealPath())
}

/**
 * The digest of every Gradle build file below [checkout]: settings and build scripts, `gradle.properties`, version
 * catalogs and the wrapper properties. Build output, Gradle caches, Git and IDE directories are skipped. A checkout
 * with more than [MAXIMUM_BUILD_DIRECTORIES] directories gives no digest, so ranking never walks a large tree.
 */
internal fun buildInputDigest(checkout: Path): BuildInputDigest? =
    try {
        val files = sortedMapOf<String, Path>()
        var directories = 0
        Files.walkFileTree(
            checkout,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (dir != checkout && dir.fileName.toString() in SKIPPED_DIRECTORIES)
                        return FileVisitResult.SKIP_SUBTREE
                    directories++
                    return if (directories > MAXIMUM_BUILD_DIRECTORIES) FileVisitResult.TERMINATE
                    else FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (attrs.isRegularFile && isBuildInput(file))
                        files[checkout.relativize(file).toString().replace('\\', '/')] = file
                    return FileVisitResult.CONTINUE
                }
            },
        )
        if (directories > MAXIMUM_BUILD_DIRECTORIES || files.isEmpty()) null
        else {
            val digest = MessageDigest.getInstance("SHA-256")
            for ((relative, file) in files) {
                digest.update(relative.toByteArray())
                digest.update(0)
                digest.update(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)))
            }
            BuildInputDigest(digest.digest().joinToString("") { "%02x".format(it) })
        }
    } catch (_: IOException) {
        null
    }

private fun isBuildInput(file: Path): Boolean {
    val name = file.fileName.toString()
    return name in BUILD_INPUT_NAMES ||
        (name.endsWith(".versions.toml") && file.parent?.fileName?.toString() == "gradle")
}

private val BUILD_INPUT_NAMES =
    setOf(
        "settings.gradle",
        "settings.gradle.kts",
        "build.gradle",
        "build.gradle.kts",
        "gradle.properties",
        "gradle-wrapper.properties",
    )

private val SKIPPED_DIRECTORIES = setOf("build", ".gradle", ".git", ".idea", ".kotlin", "node_modules", "out")

internal const val MAXIMUM_BUILD_DIRECTORIES = 20_000
