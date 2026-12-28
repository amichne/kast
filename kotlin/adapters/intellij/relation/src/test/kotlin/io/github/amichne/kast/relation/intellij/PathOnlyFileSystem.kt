package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.vfs.DeprecatedVirtualFileSystem
import com.intellij.openapi.vfs.VirtualFile
import java.nio.file.Path

/** A file system that only maps its files to paths. [path] gives null for a file that has none, as in an archive. */
internal class PathOnlyFileSystem(private val path: () -> Path?) : DeprecatedVirtualFileSystem() {
    override fun getNioPath(file: VirtualFile): Path? = path()

    override fun getProtocol(): String = error("Unexpected protocol")

    override fun findFileByPath(path: String): VirtualFile = error("Unexpected lookup")

    override fun refresh(asynchronous: Boolean) = error("Unexpected filesystem refresh")

    override fun refreshAndFindFileByPath(path: String): VirtualFile = error("Unexpected refresh lookup")
}
