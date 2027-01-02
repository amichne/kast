package io.github.amichne.kast.runtime.hosted.workspace

import io.github.amichne.kast.distribution.contract.baseline.BaselinePolicy
import java.io.IOException
import java.io.OutputStream
import java.nio.file.FileVisitOption
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat

/** The content of one name in a checkout, and the time of its last change, which a tool cannot set back. */
internal data class CheckoutEntry(val content: String, val changed: FileTime) {
    companion object {
        /** A fact without a time, such as a name. */
        fun untimed(content: String) = CheckoutEntry(content, FileTime.fromMillis(0))
    }
}

/** Reads the files of an [ImportedCheckout] from the disk. It follows no link. */
internal class CheckoutWalk(private val top: Path, private val skips: (Path) -> Boolean) {
    private val entries = sortedMapOf<String, CheckoutEntry>()
    private var bytes = 0L

    /**
     * Every file and directory below [top], but for Kotlin and Java source only the directories that hold it: a script
     * can look for them. The file `.git` of a linked worktree counts as little as the directory. An installed
     * `node_modules` counts by its presence, because the lock file beside it names the content. The policy of each
     * Gradle root counts without the reference of its baseline.
     */
    fun read(): Map<String, CheckoutEntry> {
        walk(top) { path, attributes ->
            when {
                attributes.isDirectory ->
                    entries["${top.relativize(path)}/"] =
                        CheckoutEntry.untimed(if (isInstalled(path)) INSTALLED else DIRECTORY)
                path.fileName.toString() == GIT -> Unit
                isSource(path) -> entries["${top.relativize(path.parent)}/$SOURCE"] = CheckoutEntry.untimed(SOURCE)
                attributes.isSymbolicLink -> record(path, link(path), attributes)
                attributes.isRegularFile && path.fileName.toString() == BaselinePolicy.FILE ->
                    record(path, digest(BaselinePolicyFile(path.parent).withoutReference()), attributes)
                attributes.isRegularFile -> record(path, contentDigest(path, attributes.size()), attributes)
                else -> Unit
            }
            if (attributes.isDirectory && isInstalled(path)) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE
        }
        return entries
    }

    /** One value for all of [content], which has the order of its names. */
    fun digest(content: Map<String, CheckoutEntry>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for ((name, entry) in content) digest.update("$name\u0000${entry.content}\u0000".toByteArray())
        return HexFormat.of().formatHex(digest.digest())
    }

    private fun digest(text: String): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray()))

    /** Whether [root], which can be absent, holds a source file. */
    fun holdsSource(root: Path): Boolean {
        var found = false
        if (Files.isDirectory(root))
            walk(root) { path, attributes ->
                found = attributes.isRegularFile && isSource(path)
                if (found) FileVisitResult.TERMINATE else FileVisitResult.CONTINUE
            }
        return found
    }

    /** The entries of [directory], which can be a link. An entry that nothing can read has a name too. */
    fun entriesOf(directory: Path): List<Path> = buildList {
        Files.walkFileTree(
            directory,
            setOf(FileVisitOption.FOLLOW_LINKS),
            1,
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult = keep(file)

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult =
                    if (file == directory) throw exc else keep(file)

                private fun keep(file: Path): FileVisitResult {
                    add(file)
                    return FileVisitResult.CONTINUE
                }
            },
        )
    }

    private fun walk(start: Path, visit: (Path, BasicFileAttributes) -> FileVisitResult) {
        Files.walkFileTree(
            start,
            emptySet(),
            Int.MAX_VALUE,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
                    when {
                        dir == start -> FileVisitResult.CONTINUE
                        skips(dir) -> FileVisitResult.SKIP_SUBTREE
                        else -> visit(dir, attrs)
                    }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult = visit(file, attrs)
            },
        )
    }

    private fun record(path: Path, content: String, attributes: BasicFileAttributes) {
        bytes += attributes.size()
        if (bytes > MAXIMUM_BYTES || entries.size > MAXIMUM_ENTRIES) throw CheckoutUnfit(CheckoutFailure.TOO_LARGE)
        entries[top.relativize(path).toString()] = CheckoutEntry(content, changeTime(path))
    }

    /** A build can read through a link, and nothing here compares what lies outside the checkout. */
    private fun link(path: Path): String {
        val target = Files.readSymbolicLink(path)
        val place = path.resolveSibling(target).normalize()
        if (!place.startsWith(top) || (Files.exists(path) && !path.toRealPath().startsWith(top)))
            throw CheckoutUnfit(CheckoutFailure.LINK_LEAVES_CHECKOUT)
        return "$LINK$target"
    }

    private fun contentDigest(file: Path, size: Long): String {
        if (size > MAXIMUM_BYTES) throw CheckoutUnfit(CheckoutFailure.TOO_LARGE)
        val content = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(file, NOFOLLOW_LINKS).use {
            DigestInputStream(it, content).transferTo(OutputStream.nullOutputStream())
        }
        return HexFormat.of().formatHex(content.digest())
    }

    private fun changeTime(path: Path): FileTime =
        Files.readAttributes(path, "unix:ctime", NOFOLLOW_LINKS)["ctime"] as? FileTime
            ?: throw UnsupportedOperationException("No time of the last change")

    companion object {
        /** The name of the source in one directory, which no file has. */
        const val SOURCE = "*"
        private const val INSTALLED = "installed"
        private const val DIRECTORY = "directory"
        private const val GIT = ".git"
        private const val LINK = "link "
        private const val NODE_MODULES = "node_modules"
        private const val MAXIMUM_BYTES = 512L shl 20
        private const val MAXIMUM_ENTRIES = 200_000

        private fun isInstalled(path: Path): Boolean = path.fileName.toString() == NODE_MODULES

        fun isSource(path: Path): Boolean = path.fileName.toString().let { it.endsWith(".kt") || it.endsWith(".java") }
    }
}

/** Ends a walk that cannot give a digest. Only [ImportedCheckout] catches it. */
internal class CheckoutUnfit(val failure: CheckoutFailure) : IOException(failure.name)
