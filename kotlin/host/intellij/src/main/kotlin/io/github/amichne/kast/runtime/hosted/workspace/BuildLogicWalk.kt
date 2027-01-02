package io.github.amichne.kast.runtime.hosted.workspace

import java.io.IOException
import java.io.OutputStream
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemLoopException
import java.nio.file.FileVisitOption
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat

/** Finds the files of [ImportedBuildLogic] on the disk and reads them. */
internal class BuildLogicWalk(private val isOutput: (Path) -> Boolean) {
    val found = hashSetOf<Path>()

    /** The directories in which each new, moved or deleted entry is a change of build logic. */
    private val watched = hashSetOf<Path>()

    /** Each directory of the settings and the sources, in which a new file can appear. */
    val directories = hashSetOf<Path>()

    /**
     * The scripts below [workspace] and outside the directories [tracked]. The walk does not follow a link, which can
     * lead out of the workspace.
     */
    fun scripts(workspace: Path, tracked: Set<Path>) =
        walk(workspace, links = emptySet(), skips = { isOutput(it) || isLinkedWorktree(it) }) { file ->
            if (file.parent !in tracked && isScript(file)) found.add(file)
        }

    /** The files of a `gradle` directory. It can hold a build, whose output changes the times of its directories. */
    fun settings(directory: Path) =
        walk(start = directory, links = FOLLOW, skips = isOutput, enter = { directories.add(it) }) { found.add(it) }

    /** The files of a source [directory], which shows by its own time that it lost one. */
    fun sources(directory: Path) =
        walk(start = directory, links = FOLLOW, skips = isOutput, enter = ::watch) { found.add(it) }

    private fun watch(directory: Path) {
        directories.add(directory)
        watched.add(directory)
    }

    /** [skips] does not apply to [start], which a build can hide from the IDE. */
    private fun walk(
        start: Path,
        links: Set<FileVisitOption>,
        skips: (Path) -> Boolean,
        enter: (Path) -> Unit = {},
        visit: (Path) -> Unit,
    ) {
        if (Files.exists(start))
            Files.walkFileTree(
                start,
                links,
                Int.MAX_VALUE,
                object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (dir != start && skips(dir)) return FileVisitResult.SKIP_SUBTREE
                        enter(dir)
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        // Not a link without a target, such as the lock of an editor.
                        if (Files.isRegularFile(file)) visit(file)
                        return FileVisitResult.CONTINUE
                    }

                    // Gradle runs as the same user, so it cannot read such a file either.
                    override fun visitFileFailed(file: Path, failure: IOException): FileVisitResult =
                        when (failure) {
                            is AccessDeniedException,
                            is FileSystemLoopException,
                            is NoSuchFileException -> FileVisitResult.CONTINUE
                            else -> throw failure
                        }
                },
            )
    }

    /** Another checkout of the repository below this one, which has its own model. A submodule belongs to this one. */
    fun isLinkedWorktree(directory: Path): Boolean {
        val pointer = directory.resolve(".git")
        return Files.isRegularFile(pointer, NOFOLLOW_LINKS) &&
            LINKED_WORKTREE.containsMatchIn(Files.readString(pointer).trim())
    }

    /** [name] must be the same for the same file of two checkouts. [facts] are what else decides the model, by name. */
    fun read(facts: RecordedFacts, name: (Path) -> String): BuildLogicReading {
        val digest = MessageDigest.getInstance(SHA_256)
        // In the order of the names: the order of the paths depends on where the checkout lies.
        for ((named, file) in found.associateByTo(sortedMapOf(), name)) {
            digest.update(named.toByteArray())
            digest.update(0)
            digest.update(contentDigest(file))
        }
        for ((named, fact) in facts.byName) digest.update("$named\u0000$fact\u0000".toByteArray())
        return BuildLogicReading(
            digest = BuildLogicDigest(HexFormat.of().formatHex(digest.digest())),
            files = found,
            // After the content, so that a change before or during the read has its time here. This is the time of the
            // last change, which a tool cannot set back as it can the time of the last write.
            lastChange = maxOf(facts.lastChange, (found + watched).maxOfOrNull(::changeTime) ?: facts.lastChange),
        )
    }

    private fun changeTime(path: Path): FileTime =
        Files.readAttributes(path, "unix:ctime")["ctime"] as? FileTime
            ?: throw UnsupportedOperationException("No time of the last change")

    private fun contentDigest(file: Path): ByteArray {
        val content = MessageDigest.getInstance(SHA_256)
        Files.newInputStream(file).use { DigestInputStream(it, content).transferTo(OutputStream.nullOutputStream()) }
        return content.digest()
    }

    companion object {
        private const val SHA_256 = "SHA-256"
        private val FOLLOW = setOf(FileVisitOption.FOLLOW_LINKS)
        private val LINKED_WORKTREE = Regex("/worktrees/[^/]+$")
        private val SCRIPT_ENDINGS = listOf(".gradle", ".gradle.kts")

        fun isScript(file: Path): Boolean = SCRIPT_ENDINGS.any(file.fileName.toString()::endsWith)
    }
}
