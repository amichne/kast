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
import java.nio.file.Path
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
 * source of a target that Gradle cannot build here, and each Groovy and Scala file in [readRoots]. Kast reads only the
 * text of these files: a file without the name of a declaration holds no use of it, and any other file leaves the
 * answer open. [otherLanguages] gives the Groovy and Scala files of the project.
 */
class UnreadSources(
    unreadRoots: List<ModelOwnedSourceRoot>,
    readRoots: List<ModelOwnedSourceRoot> = emptyList(),
    otherLanguages: () -> List<Path> = { emptyList() },
) {
    private class UnreadFile(val path: Path, val language: SourceLanguage, val owners: List<ModelOwnedSourceRoot>)

    private val files: List<UnreadFile> by lazy {
        val unread = unreadRoots.groupBy(UnreadSourceFiles::directory)
        val read = readRoots.groupBy(UnreadSourceFiles::directory)
        val inUnread = unread.flatMap { (root, owners) ->
            UnreadSourceFiles.below(root).map { UnreadFile(it.first, it.second, owners) }
        }
        val inRead =
            otherLanguages().mapNotNull { file ->
                val owners = generateSequence(file.parent) { it.parent }.firstNotNullOfOrNull(read::get)
                val language = SourceLanguage.of(file)
                if (owners == null || language == null) null else UnreadFile(file, language, owners)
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
            .filter { constraints.admitsDirectory(workspace, it.path) && constraints.admitsPackage(it) }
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

    private fun SymbolDiscoveryConstraints.admitsDirectory(workspace: CanonicalWorkspaceRoot, file: Path): Boolean {
        val selected = directory
        if (selected == null) return true
        val requested = selected.requestedPath(workspace)
        return when (selected.containment) {
            SymbolDiscoveryContainment.DIRECT -> file.parent == requested || file == requested
            SymbolDiscoveryContainment.DESCENDANTS -> file.startsWith(requested)
        }
    }

    /** A file whose text is not available can be in every package. */
    private fun SymbolDiscoveryConstraints.admitsPackage(file: UnreadFile): Boolean {
        val selected = packageName
        if (selected == null) return true
        val text = text(file.path)
        return selected.admits(if (text == null) UnreadPackages.Unknown else UnreadPackages.of(text, file.language))
    }

    private fun site(file: Path, language: SourceLanguage, evidence: UnreadSourceEvidence): UnreadSourceSite? {
        ProgressManager.checkCanceled()
        return when (evidence) {
            UnreadSourceEvidence.Declarations -> if (language.declares) UnreadSourceSite(file, 0, 1) else null
            is UnreadSourceEvidence.NamedDeclarations -> if (language.declares) named(file, evidence.names) else null
            is UnreadSourceEvidence.Names -> named(file, evidence.names)
            is UnreadSourceEvidence.NamesOrSyntax ->
                if (language.callsBySyntax(evidence.names)) UnreadSourceSite(file, 0, 1)
                else named(file, evidence.names)
            is UnreadSourceEvidence.Text -> containing(file, evidence.text)
        }
    }

    private fun containing(file: Path, fragment: String): UnreadSourceSite? {
        val text = text(file) ?: return UnreadSourceSite(file, 0, 1)
        val start = text.indexOf(fragment, ignoreCase = true)
        return if (start < 0) null else UnreadSourceSite(file, start, start + fragment.length)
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
            ?: when (val read = UnreadSourceFiles.text(file)) {
                null -> null
                else -> read.also { texts[file] = it }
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
        fun of(file: Path): SourceLanguage? = entries.firstOrNull {
            it.extension == file.fileName.toString().substringAfterLast('.', "")
        }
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
