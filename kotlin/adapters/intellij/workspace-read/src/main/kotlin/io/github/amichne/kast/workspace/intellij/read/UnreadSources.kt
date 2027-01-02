package io.github.amichne.kast.workspace.intellij.read

import com.intellij.openapi.progress.ProgressManager
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryContainment
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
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

    /**
     * As [Names], or any file of a language with syntax, such as `a + b`, that calls one of [methods] without its name.
     * [kotlin] is the syntax that Kotlin has for the subject, and [propertyByName] tells if the subject is
     * `get(String)` or `set(String, value)`, which Groovy calls for `a.b`.
     */
    data class NamesOrSyntax(
        val names: Set<String>,
        val methods: Set<String>,
        val kotlin: KotlinCallSyntax,
        val propertyByName: Boolean,
    ) : UnreadSourceEvidence

    /**
     * As [evidence] for a private declaration, which only a language without access checks can use from another file.
     */
    data class OfPrivate(val evidence: UnreadSourceEvidence) : UnreadSourceEvidence

    /** [text] anywhere, in any letter case, as a text search reads it. */
    data class Text(val text: String) : UnreadSourceEvidence
}

/** This evidence for the declarations with one of [selected] only. Evidence without names stays as it is. */
private fun UnreadSourceEvidence.about(selected: Set<String>): UnreadSourceEvidence =
    when (this) {
        UnreadSourceEvidence.Declarations,
        is UnreadSourceEvidence.Text -> this
        is UnreadSourceEvidence.NamedDeclarations -> copy(names = names intersect selected)
        is UnreadSourceEvidence.Names -> copy(names = names intersect selected)
        is UnreadSourceEvidence.NamesOrSyntax -> {
            val called = methods intersect selected
            UnreadSourceEvidence.NamesOrSyntax(
                names = names intersect selected,
                methods = called,
                kotlin = if (called.isEmpty()) KotlinCallSyntax.None else kotlin,
                propertyByName = propertyByName && called.isNotEmpty(),
            )
        }
        is UnreadSourceEvidence.OfPrivate -> copy(evidence = evidence.about(selected))
    }

/** How Kotlin source can call a declaration without its name. */
sealed interface KotlinCallSyntax {
    /** It cannot. */
    data object None : KotlinCallSyntax

    /** Only in a file that contains one of [tokens], such as `+` for `plus`. */
    data class Spelled(val tokens: Set<String>) : KotlinCallSyntax

    /** Each file can, as `value()` calls `invoke`. */
    data object Anywhere : KotlinCallSyntax
}

/** One place in an unread file that can hold a row of a read, or the directory of an absent submodule. */
data class UnreadSourceSite(val file: Path, val start: Int, val end: Int)

/**
 * The source of the selected Gradle build for which Kast has no compiler facts: each file in [unreadRoots], such as the
 * source of a target that Gradle cannot build here, and each Groovy and Scala file in [readRoots]. Kast reads only the
 * text of these files: a file without the name of a declaration holds no use of it, and any other file leaves the
 * answer open. [otherLanguages] gives the Groovy and Scala files of the project.
 *
 * No text shows what [absentSubmodules] hold, so each one in the scope of a read leaves its answer open.
 *
 * Several projects can compile one of [readRoots], and the compiler facts of Kast are those of one project. Thus
 * [sites] also takes the files of such a shared folder, when the caller cannot rely on these facts.
 */
class UnreadSources(
    unreadRoots: List<ModelOwnedSourceRoot>,
    readRoots: List<ModelOwnedSourceRoot> = emptyList(),
    val absentSubmodules: AbsentSubmodules = AbsentSubmodules.None,
    otherLanguages: () -> List<Path> = { emptyList() },
) {
    private val shared: Map<Path, List<ModelOwnedSourceRoot>> by lazy {
        readRoots.groupBy(UnreadSourceFiles::directory).filterValues { owners ->
            owners.distinctBy(ModelOwnedSourceRoot::module).size > 1
        }
    }

    private class Candidate(val file: UnreadFile, val evidence: UnreadSourceEvidence)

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

    /** No file is unread and no submodule is absent. [hasSharedFolders] is a separate fact. */
    val isEmpty: Boolean
        get() = files.isEmpty() && absentSubmodules.directories.isEmpty()

    val hasSharedFolders: Boolean
        get() = shared.isNotEmpty()

    private val texts = ConcurrentHashMap<Path, String>()

    /**
     * The first site of each file in the selected scope that can hold a row, in path order, and then each absent
     * submodule in that scope. [openNames] gives the names that the compiler facts of a shared folder can bind to
     * another declaration than one of its modules does.
     */
    fun sites(
        workspace: CanonicalWorkspaceRoot,
        scope: SymbolSearchScope,
        constraints: SymbolDiscoveryConstraints,
        evidence: UnreadSourceEvidence,
        openNames: (Path) -> Set<String> = { emptySet() },
    ): List<UnreadSourceSite> =
        (files.map { Candidate(it, evidence) } + shared(evidence, openNames))
            .distinctBy { it.file.path }
            .filter { candidate ->
                candidate.file.owners.any { it.isSelected(scope, constraints.sourceSets) } &&
                    scope.admitsFile(workspace, candidate.file.path)
            }
            .filter { constraints.admitsDirectory(workspace, it.file.path) && constraints.admitsPackage(it.file) }
            .mapNotNull { site(it.file.path, it.file.language, it.evidence) } +
            absentSubmodules.sites(workspace, scope, constraints, evidence)

    private fun shared(evidence: UnreadSourceEvidence, openNames: (Path) -> Set<String>): List<Candidate> =
        shared.flatMap { (root, owners) ->
            val names = openNames(root)
            if (names.isEmpty()) emptyList()
            else
                UnreadSourceFiles.below(root).map { (file, language) ->
                    Candidate(UnreadFile(file, language, owners), evidence.about(names))
                }
        }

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
                // An imported module can hold Groovy and Scala source.
                is SymbolSearchScope.Module -> module == scope.module
                is SymbolSearchScope.ExactFile -> true
            } &&
            when (sourceSets) {
                SymbolDiscoverySourceSets.All -> true
                is SymbolDiscoverySourceSets.Exact -> sourceSet in sourceSets.values
            }

    private fun SymbolSearchScope.admitsFile(workspace: CanonicalWorkspaceRoot, path: Path): Boolean =
        when (this) {
            is SymbolSearchScope.ExactFile ->
                when (val named = SymbolDiscoveryFileIdentity.fromBoundary(workspace, path, path.toUri().toString())) {
                    is Refinement.Refined -> named.value == SymbolDiscoveryFileIdentity.Workspace(file)
                    is Refinement.Rejected -> false
                }
            is SymbolSearchScope.Module,
            is SymbolSearchScope.SourceSet,
            is SymbolSearchScope.GradleProject,
            is SymbolSearchScope.Workspace -> true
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
        if (!language.canHold(evidence)) return null
        return when (evidence) {
            UnreadSourceEvidence.Declarations -> UnreadSourceSite(file, 0, 1)
            is UnreadSourceEvidence.NamedDeclarations -> named(file, evidence.names)
            is UnreadSourceEvidence.Names -> named(file, evidence.names)
            is UnreadSourceEvidence.NamesOrSyntax ->
                if (language.callsBySyntax(evidence, text(file).orEmpty())) UnreadSourceSite(file, 0, 1)
                else named(file, evidence.names)
            is UnreadSourceEvidence.OfPrivate -> site(file, language, evidence.evidence)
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
internal fun SymbolSourceKindPolicy.selects(kind: WorkspaceSourceRootKind): Boolean =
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
internal enum class SourceLanguage(val extension: String, val declares: Boolean, val checksAccess: Boolean = true) {
    KOTLIN("kt", declares = true) {
        override fun callsBySyntax(read: UnreadSourceEvidence.NamesOrSyntax, text: String): Boolean =
            when (val syntax = read.kotlin) {
                KotlinCallSyntax.None -> false
                is KotlinCallSyntax.Spelled -> syntax.tokens.any(text::contains)
                KotlinCallSyntax.Anywhere -> true
            }
    },
    JAVA("java", declares = true) {
        override fun callsBySyntax(read: UnreadSourceEvidence.NamesOrSyntax, text: String): Boolean =
            read.methods.any(JAVA_STATEMENTS::contains)
    },
    GROOVY("groovy", declares = false, checksAccess = false) {
        override fun callsBySyntax(read: UnreadSourceEvidence.NamesOrSyntax, text: String): Boolean =
            read.propertyByName || read.methods.any { it in GROOVY_SYNTAX || it.endsWith("Assign") }
    },
    SCALA("scala", declares = false) {
        /** Scala encodes an operator in the name of its method: `a + b` calls `$plus`. */
        override fun callsBySyntax(read: UnreadSourceEvidence.NamesOrSyntax, text: String): Boolean =
            read.methods.any { it in SCALA_SYNTAX || '$' in it }
    };

    /** Whether source of this language can hold a row of a read, whatever its text is. */
    fun canHold(evidence: UnreadSourceEvidence): Boolean =
        when (evidence) {
            UnreadSourceEvidence.Declarations,
            is UnreadSourceEvidence.NamedDeclarations -> declares
            is UnreadSourceEvidence.OfPrivate -> !checksAccess
            is UnreadSourceEvidence.Names,
            is UnreadSourceEvidence.NamesOrSyntax,
            is UnreadSourceEvidence.Text -> true
        }

    /** Whether source with this [text], without one of the names of [read], can still call its subject. */
    abstract fun callsBySyntax(read: UnreadSourceEvidence.NamesOrSyntax, text: String): Boolean

    companion object {
        fun of(file: Path): SourceLanguage? = entries.firstOrNull {
            it.extension == file.fileName.toString().substringAfterLast('.', "")
        }
    }
}

/** The methods that a `for` or a `try` statement of Java calls. */
private val JAVA_STATEMENTS =
    setOf(
        "close",
        "hasNext",
        "iterator",
        "next",
    )

/** The methods that an operator, a call of a value, a property, a cast or a statement of Groovy calls. */
private val GROOVY_SYNTAX =
    setOf(
        "and",
        "asBoolean",
        "asType",
        "bitwiseNegate",
        "call",
        "close",
        "compareTo",
        "div",
        "doCall",
        "equals",
        "getAt",
        "getProperty",
        "hasNext",
        "implies",
        "intdiv",
        "invokeMethod",
        "isCase",
        "isNotCase",
        "iterator",
        "leftShift",
        "methodMissing",
        "minus",
        "mod",
        "multiply",
        "negative",
        "next",
        "or",
        "plus",
        "positive",
        "power",
        "previous",
        "propertyMissing",
        "putAt",
        "remainder",
        "rightShift",
        "rightShiftUnsigned",
        "setProperty",
        "xor",
    )

/** The methods that a call of a value, an assignment, a pattern or a `for` of Scala calls, and `equals` for `==`. */
private val SCALA_SYNTAX =
    setOf(
        "apply",
        "applyDynamic",
        "applyDynamicNamed",
        "equals",
        "flatMap",
        "foreach",
        "map",
        "selectDynamic",
        "unapply",
        "unapplySeq",
        "update",
        "updateDynamic",
        "withFilter",
    )
