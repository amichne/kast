package io.github.amichne.kast.distribution.cli

import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Rewrites an artifact's entries in order; a name ending in `/` is a directory. */
internal fun rewritten(
    source: Path,
    target: Path,
    edit: MutableList<Pair<String, String>>.() -> Unit,
): Path {
    val entries =
        ZipFile(source.toFile()).use { zip ->
            zip.entries().toList().map {
                it.name to zip.getInputStream(it).use { input -> String(input.readAllBytes()) }
            }
        }
    val edited = entries.toMutableList().apply(edit)
    Files.deleteIfExists(target)
    ZipOutputStream(Files.newOutputStream(target)).use { output ->
        for ((name, content) in edited) {
            output.putNextEntry(ZipEntry(name))
            output.write(content.toByteArray())
            output.closeEntry()
        }
    }
    return target
}

internal fun snapshots(store: ContainerStore): List<String> {
    val seeds = store.root.resolve("shared/seeds")
    if (Files.notExists(seeds)) return emptyList()
    return Files.list(seeds)
        .use { entries -> entries.map { it.fileName.toString() }.toList() }
        .filter { !it.endsWith(".lock") }
}

internal fun deleteTree(root: Path) {
    if (Files.notExists(root)) return
    Files.walk(root).use { paths -> for (path in paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path) }
}
