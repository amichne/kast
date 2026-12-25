package io.github.amichne.kast.workspace.intellij.read

import com.intellij.openapi.progress.ProgressManager
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryContainment
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySourceSets
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ModelOwnedSourceRoot
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import java.io.IOException
import java.nio.charset.MalformedInputException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ConcurrentHashMap

/** What an unread file must contain before a row of a read can be in it. */
sealed interface UnreadSourceEvidence {
    /** Any source file. The rows need no name, such as the calls of an operator or the subtypes of a class. */
    data object AnySource : UnreadSourceEvidence

    /** One of [names] as a whole identifier. Kotlin and Java source names each row with one of them. */
    data class Names(val names: Set<String>) : UnreadSourceEvidence

    /** [text] anywhere, in any letter case, as a text search reads it. */
    data class Text(val text: String) : UnreadSourceEvidence
}

/** One place in an unread file that can hold a row of a read. */
data class UnreadSourceSite(val file: Path, val start: Int, val end: Int)

/**
 * The source of the selected Gradle build that no import can read, such as the source of an Android module. Kast has no
 * compiler facts for these files, so it reads only their text: a file without the name of a declaration holds no use of
 * it, and any other file leaves the answer open.
 */
class UnreadSources(private val roots: List<ModelOwnedSourceRoot>) {
    val isEmpty: Boolean
        get() = roots.isEmpty()

    private val texts = ConcurrentHashMap<Path, String>()

    /** The first site of each file in the selected scope that can hold a row, in path order. */
    fun sites(
        workspace: CanonicalWorkspaceRoot,
        scope: SymbolSearchScope,
        constraints: SymbolDiscoveryConstraints,
        evidence: UnreadSourceEvidence,
    ): List<UnreadSourceSite> =
        roots
            .filter { it.isSelected(scope, constraints.sourceSets) }
            .flatMap { sourceFiles(Path.of(it.sourceRoot.value)) }
            .filter { constraints.admits(workspace, it) }
            .distinct()
            .mapNotNull { site(it, evidence) }

    private fun ModelOwnedSourceRoot.isSelected(
        scope: SymbolSearchScope,
        sourceSets: SymbolDiscoverySourceSets,
    ): Boolean =
        scope.sourceKinds.selects(sourceKind) &&
            scope.generatedSources.selects(provenance) &&
            when (scope) {
                is SymbolSearchScope.Workspace -> true
                is SymbolSearchScope.GradleProject -> project == scope.project
                is SymbolSearchScope.SourceSet -> project == scope.project && sourceSet == scope.sourceSet
                // A module and a file of the imported model hold no unread source.
                is SymbolSearchScope.Module,
                is SymbolSearchScope.ExactFile -> false
            } &&
            when (sourceSets) {
                SymbolDiscoverySourceSets.All -> true
                is SymbolDiscoverySourceSets.Exact -> sourceSet in sourceSets.values
            }

    private fun SymbolDiscoveryConstraints.admits(workspace: CanonicalWorkspaceRoot, file: Path): Boolean {
        val selected = directory ?: return true
        val requested = selected.requestedPath(workspace)
        return when (selected.containment) {
            SymbolDiscoveryContainment.DIRECT -> file.parent == requested || file == requested
            SymbolDiscoveryContainment.DESCENDANTS -> file.startsWith(requested)
        }
    }

    private fun site(file: Path, evidence: UnreadSourceEvidence): UnreadSourceSite? {
        ProgressManager.checkCanceled()
        return when (evidence) {
            UnreadSourceEvidence.AnySource -> UnreadSourceSite(file, 0, 1)
            is UnreadSourceEvidence.Names -> {
                // A file whose text is not available can hold every name.
                val text = text(file) ?: return UnreadSourceSite(file, 0, 1)
                evidence.names
                    .mapNotNull { name -> text.identifier(name)?.let { UnreadSourceSite(file, it, it + name.length) } }
                    .minByOrNull(UnreadSourceSite::start)
            }
            is UnreadSourceEvidence.Text -> {
                val text = text(file) ?: return UnreadSourceSite(file, 0, 1)
                val start = text.indexOf(evidence.text, ignoreCase = true)
                if (start < 0) null else UnreadSourceSite(file, start, start + evidence.text.length)
            }
        }
    }

    /** The text of one file that [sites] returned; null when it is not available. */
    fun text(file: Path): String? =
        texts[file]
            ?: try {
                Files.readString(file).also { texts[file] = it }
            } catch (_: MalformedInputException) {
                null
            } catch (_: IOException) {
                null
            }

    companion object {
        /** The import read all source of the build. */
        val None: UnreadSources = UnreadSources(emptyList())
    }
}

/** A root of unknown kind can hold either kind, so each policy selects it. */
private fun SymbolSourceKindPolicy.selects(kind: WorkspaceSourceRootKind): Boolean =
    when (this) {
        SymbolSourceKindPolicy.PRODUCTION_ONLY -> kind != WorkspaceSourceRootKind.TEST
        SymbolSourceKindPolicy.TEST_ONLY -> kind != WorkspaceSourceRootKind.PRODUCTION
        SymbolSourceKindPolicy.PRODUCTION_AND_TEST -> true
    }

private fun SymbolGeneratedSourcePolicy.selects(provenance: WorkspaceSourceRootProvenance): Boolean =
    when (this) {
        SymbolGeneratedSourcePolicy.EXCLUDE -> provenance != WorkspaceSourceRootProvenance.GENERATED
        SymbolGeneratedSourcePolicy.INCLUDE -> true
    }

/** The offset of the first whole-identifier occurrence of [name]. */
private fun String.identifier(name: String): Int? =
    generateSequence(indexOf(name)) { indexOf(name, it + 1) }
        .takeWhile { it >= 0 }
        .firstOrNull { start ->
            val end = start + name.length
            (start == 0 || !this[start - 1].isJavaIdentifierPart()) &&
                (end == length || !this[end].isJavaIdentifierPart())
        }

/** Kotlin and Java source below [root], without scripts. Generated output below `build` has its own root. */
private fun sourceFiles(root: Path): List<Path> {
    val files = ArrayList<Path>()
    if (!Files.isDirectory(root)) return files
    Files.walkFileTree(
        root,
        object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                ProgressManager.checkCanceled()
                val name = file.fileName.toString()
                if (attrs.isRegularFile && (name.endsWith(".kt") || name.endsWith(".java"))) files.add(file)
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                // Its text is not available either, so it can hold every name.
                files.add(file)
                return FileVisitResult.CONTINUE
            }
        },
    )
    return files.sorted()
}
