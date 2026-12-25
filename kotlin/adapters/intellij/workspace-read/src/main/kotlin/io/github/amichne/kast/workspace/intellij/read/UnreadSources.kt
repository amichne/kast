package io.github.amichne.kast.workspace.intellij.read

import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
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
    /** A Kotlin or Java file, because the rows are declarations of these languages. */
    data object Declarations : UnreadSourceEvidence

    /** A Kotlin or Java file with one of [names] as a whole identifier. */
    data class NamedDeclarations(val names: Set<String>) : UnreadSourceEvidence

    /** One of [names] as a whole identifier. Source in each language names each row with one of them. */
    data class Names(val names: Set<String>) : UnreadSourceEvidence

    /** As [Names], or any file of a language with syntax, such as `a + b`, that can call one of [names]. */
    data class NamesOrSyntax(val names: Set<String>) : UnreadSourceEvidence

    /** [text] anywhere, in any letter case, as a text search reads it. */
    data class Text(val text: String) : UnreadSourceEvidence
}

/** One place in an unread file that can hold a row of a read. */
data class UnreadSourceSite(val file: Path, val start: Int, val end: Int)

/**
 * The source of the selected Gradle build for which Kast has no compiler facts: each file in [unreadRoots], such as the
 * source of an Android module, and each Groovy and Scala file in [readRoots]. Kast reads only the text of these files: a
 * file without the name of a declaration holds no use of it, and any other file leaves the answer open. [otherLanguages]
 * gives the Groovy and Scala files of the project.
 */
class UnreadSources(
    unreadRoots: List<ModelOwnedSourceRoot>,
    readRoots: List<ModelOwnedSourceRoot> = emptyList(),
    otherLanguages: () -> List<Path> = { emptyList() },
) {
    private class UnreadFile(val path: Path, val language: SourceLanguage, val owners: List<ModelOwnedSourceRoot>)

    private val files: List<UnreadFile> by lazy {
        val unread = unreadRoots.groupBy { Path.of(it.sourceRoot.value) }
        val read = readRoots.groupBy { Path.of(it.sourceRoot.value) }
        val inUnread = unread.flatMap { (root, owners) -> sourceFiles(root).map { UnreadFile(it.first, it.second, owners) } }
        val inRead =
            otherLanguages().mapNotNull { file ->
                val owners = generateSequence(file.parent) { it.parent }.firstNotNullOfOrNull(read::get)
                owners?.let { UnreadFile(file, SourceLanguage.of(file) ?: return@mapNotNull null, it) }
            }
        (inUnread + inRead).distinctBy(UnreadFile::path)
    }

    val isEmpty: Boolean
        get() = files.isEmpty()

    private val texts = ConcurrentHashMap<Path, String>()

    /** The first site of each file in the selected scope that can hold a row, in path order. */
    fun sites(
        workspace: CanonicalWorkspaceRoot,
        scope: SymbolSearchScope,
        constraints: SymbolDiscoveryConstraints,
        evidence: UnreadSourceEvidence,
    ): List<UnreadSourceSite> =
        files
            .filter { file -> file.owners.any { it.isSelected(scope, constraints.sourceSets) } }
            .filter { constraints.admits(workspace, it.path) }
            .mapNotNull { site(it.path, it.language, evidence) }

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

    private fun site(file: Path, language: SourceLanguage, evidence: UnreadSourceEvidence): UnreadSourceSite? {
        ProgressManager.checkCanceled()
        return when (evidence) {
            UnreadSourceEvidence.Declarations -> if (language.declares) UnreadSourceSite(file, 0, 1) else null
            is UnreadSourceEvidence.NamedDeclarations -> if (language.declares) named(file, evidence.names) else null
            is UnreadSourceEvidence.Names -> named(file, evidence.names)
            is UnreadSourceEvidence.NamesOrSyntax ->
                if (language.callsBySyntax(evidence.names)) UnreadSourceSite(file, 0, 1) else named(file, evidence.names)
            is UnreadSourceEvidence.Text -> {
                val text = text(file) ?: return UnreadSourceSite(file, 0, 1)
                val start = text.indexOf(evidence.text, ignoreCase = true)
                if (start < 0) null else UnreadSourceSite(file, start, start + evidence.text.length)
            }
        }
    }

    private fun named(file: Path, names: Set<String>): UnreadSourceSite? {
        // A file whose text is not available can hold every name.
        val text = text(file) ?: return UnreadSourceSite(file, 0, 1)
        return names
            .mapNotNull { name -> text.identifier(name)?.let { UnreadSourceSite(file, it, it + name.length) } }
            .minByOrNull(UnreadSourceSite::start)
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

/** The files of [project] in a language that Kast has no compiler for. Call it in a read action. */
internal fun otherLanguageFiles(project: Project): List<Path> =
    SourceLanguage.entries
        .filterNot(SourceLanguage::declares)
        .flatMap { FilenameIndex.getAllFilesByExt(project, it.extension, GlobalSearchScope.projectScope(project)) }
        .map { Path.of(it.path) }
        .sorted()

/** A language whose source can name a Kotlin or Java declaration. */
internal enum class SourceLanguage(val extension: String, val declares: Boolean) {
    KOTLIN("kt", declares = true) {
        override fun callsBySyntax(names: Set<String>): Boolean = true
    },
    JAVA("java", declares = true) {
        override fun callsBySyntax(names: Set<String>): Boolean = false
    },
    GROOVY("groovy", declares = false) {
        override fun callsBySyntax(names: Set<String>): Boolean = names.any(GROOVY_OPERATORS::contains)
    },
    SCALA("scala", declares = false) {
        /** `==` calls `equals`. Each other operator of Scala is a method with that name. */
        override fun callsBySyntax(names: Set<String>): Boolean = "equals" in names
    };

    /** Whether source without one of [names] can still call a method with that name. */
    abstract fun callsBySyntax(names: Set<String>): Boolean

    companion object {
        fun of(file: Path): SourceLanguage? =
            entries.firstOrNull { it.extension == file.fileName.toString().substringAfterLast('.', "") }
    }
}

/** The Kotlin operator names that an operator or a loop of Groovy calls too. */
private val GROOVY_OPERATORS =
    setOf(
        "compareTo",
        "div",
        "equals",
        "hasNext",
        "iterator",
        "minus",
        "minusAssign",
        "next",
        "plus",
        "plusAssign",
        "divAssign",
    )

/** Source below [root], without scripts. Generated output below `build` has its own root. */
private fun sourceFiles(root: Path): List<Pair<Path, SourceLanguage>> {
    val files = ArrayList<Pair<Path, SourceLanguage>>()
    if (!Files.isDirectory(root)) return files
    Files.walkFileTree(
        root,
        object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                ProgressManager.checkCanceled()
                val language = SourceLanguage.of(file)
                if (attrs.isRegularFile && language != null) files.add(file to language)
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                // Its text is not available either, so it can hold every name.
                files.add(file to (SourceLanguage.of(file) ?: SourceLanguage.KOTLIN))
                return FileVisitResult.CONTINUE
            }
        },
    )
    return files.sortedBy { it.first }
}
