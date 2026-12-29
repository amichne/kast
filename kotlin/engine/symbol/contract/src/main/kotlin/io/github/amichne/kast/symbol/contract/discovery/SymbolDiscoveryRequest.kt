package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ModelOwnedSourceRoot
import java.nio.file.Path
import java.util.Collections

private const val MAX_DISCOVERY_PATTERN_LENGTH = 256

enum class SymbolDiscoveryKind {
    FILE,
    CLASS,
    SYMBOL,
    TEXT,
}

enum class SymbolNameDiscoveryKind {
    FILE,
    CLASS,
    SYMBOL,
}

enum class SymbolDiscoveryMatch {
    FUZZY,
    EXACT_NAME,
}

enum class SymbolDiscoveryPatternFailure {
    BLANK,
    TOO_LONG,
    CONTROL_CHARACTER,
}

@JvmInline
value class SymbolDiscoveryPattern private constructor(val value: String) {
    companion object {
        /**
         * Proof transition: String to Refinement<SymbolDiscoveryPattern, SymbolDiscoveryPatternFailure>.
         *
         * Establishes a non-blank, bounded IntelliJ discovery pattern without control characters.
         * [SymbolDiscoveryPatternFailure] is the closed expected failure. Raw text may be extracted only by the
         * request-local native matcher, provider, or indexed-text boundary.
         */
        fun parse(raw: String): Refinement<SymbolDiscoveryPattern, SymbolDiscoveryPatternFailure> =
            when {
                raw.isBlank() -> Refinement.Rejected(SymbolDiscoveryPatternFailure.BLANK)
                raw.length > MAX_DISCOVERY_PATTERN_LENGTH -> Refinement.Rejected(SymbolDiscoveryPatternFailure.TOO_LONG)
                raw.any(Char::isISOControl) -> Refinement.Rejected(SymbolDiscoveryPatternFailure.CONTROL_CHARACTER)
                else -> Refinement.Refined(SymbolDiscoveryPattern(raw))
            }
    }
}

enum class SymbolDiscoveryByteLimitFailure {
    NOT_POSITIVE
}

@JvmInline
value class SymbolDiscoveryByteLimit private constructor(val value: Long) {
    companion object {
        /**
         * Proof transition: Long to Refinement<SymbolDiscoveryByteLimit, SymbolDiscoveryByteLimitFailure>.
         *
         * Establishes a finite, strictly positive byte bound for the canonical detached candidate projection.
         * [SymbolDiscoveryByteLimitFailure] is the closed expected failure. Raw bytes may be extracted only by the
         * request-local bounded projection collector.
         */
        fun parse(raw: Long): Refinement<SymbolDiscoveryByteLimit, SymbolDiscoveryByteLimitFailure> =
            if (raw > 0L) {
                Refinement.Refined(SymbolDiscoveryByteLimit(raw))
            } else {
                Refinement.Rejected(SymbolDiscoveryByteLimitFailure.NOT_POSITIVE)
            }
    }
}

data class SymbolDiscoveryBudget(
    val resources: ResourceBudget,
    val returnedBytes: SymbolDiscoveryByteLimit,
    val pageResults: ResultLimit,
) {
    constructor(
        resources: ResourceBudget.Bounded,
        returnedBytes: SymbolDiscoveryByteLimit,
    ) : this(resources, returnedBytes, resources.resultLimit)

    fun permitsReturnedBytes(bytes: Long): Boolean =
        when (resources) {
            ResourceBudget.RunnerControlled -> true
            is ResourceBudget.Bounded -> bytes <= returnedBytes.value
        }

    fun permitsOutputCount(count: Int): Boolean = resources.permitsResults(count)

    val outputResults: ResultLimit =
        when (resources) {
            is ResourceBudget.Bounded -> resources.resultLimit
            ResourceBudget.RunnerControlled -> pageResults
        }
}

/** Closed domain meaning for the query declaration discovery. */
sealed interface SymbolDiscoveryTarget {
    /** Finite result-kind admission owned by the semantic target. */
    fun admits(candidate: SymbolDiscoveryKind): Boolean

    fun admits(candidate: SymbolDiscoveryCandidate): Boolean =
        admits(candidate.kind) &&
            when (this) {
                is TextDeclarations -> candidate.textMatch?.word == word
                is All,
                is Name,
                is LibraryFunction,
                is Location,
                is Text -> true
            }

    data class Name(
        val kind: SymbolNameDiscoveryKind,
        val pattern: SymbolDiscoveryPattern,
        val match: SymbolDiscoveryMatch,
        val locals: SymbolLocalDeclarationPolicy,
    ) : ConstrainedSymbolDiscoveryTarget {
        val resultKind: SymbolDiscoveryKind =
            when (kind) {
                SymbolNameDiscoveryKind.FILE -> SymbolDiscoveryKind.FILE
                SymbolNameDiscoveryKind.CLASS -> SymbolDiscoveryKind.CLASS
                SymbolNameDiscoveryKind.SYMBOL -> SymbolDiscoveryKind.SYMBOL
            }

        override fun admits(candidate: SymbolDiscoveryKind): Boolean = candidate == resultKind
    }

    /** Explicit scoped enumeration; unlike [Name], it carries no text query. */
    data class All(val kind: SymbolNameDiscoveryKind) : ConstrainedSymbolDiscoveryTarget {
        val resultKind: SymbolDiscoveryKind =
            when (kind) {
                SymbolNameDiscoveryKind.FILE -> SymbolDiscoveryKind.FILE
                SymbolNameDiscoveryKind.CLASS -> SymbolDiscoveryKind.CLASS
                SymbolNameDiscoveryKind.SYMBOL -> SymbolDiscoveryKind.SYMBOL
            }

        override fun admits(candidate: SymbolDiscoveryKind): Boolean = candidate == resultKind
    }

    /** Each compiled declaration that [key] can mean. The search starts at the owner, so a common name is not slow. */
    data class LibraryFunction(val key: DeclarationKey.Library) : ConstrainedSymbolDiscoveryTarget {
        override fun admits(candidate: SymbolDiscoveryKind): Boolean = candidate == SymbolDiscoveryKind.SYMBOL
    }

    data class Location(
        val file: CanonicalWorkspaceFilePath,
        val offset: SymbolDiscoverySourceOffset,
    ) : SupplementalSymbolDiscoveryTarget {
        override fun admits(candidate: SymbolDiscoveryKind): Boolean = candidate.isDeclaration()
    }

    /** Case-sensitive indexed word matches projected into their nearest supported declaration. */
    data class TextDeclarations(val word: SymbolDiscoveryWord) : ConstrainedSymbolDiscoveryTarget {
        override fun admits(candidate: SymbolDiscoveryKind): Boolean = candidate.isDeclaration()
    }

    data class Text(val pattern: SymbolDiscoveryPattern) : SupplementalSymbolDiscoveryTarget {
        override fun admits(candidate: SymbolDiscoveryKind): Boolean = candidate == SymbolDiscoveryKind.TEXT
    }
}

/**
 * Whether a name search reads local declarations: those inside a function body, an initializer, or another local
 * declaration. No name index holds them, so finding one means reading the source of every file that may declare it.
 */
enum class SymbolLocalDeclarationPolicy {
    INCLUDE,
    EXCLUDE,
}

/** Indexed targets whose adapter executes semantic discovery constraints before budget use. */
sealed interface ConstrainedSymbolDiscoveryTarget : SymbolDiscoveryTarget

/** Supplemental targets whose exact file/text scope is fully expressed by the target itself. */
sealed interface SupplementalSymbolDiscoveryTarget : SymbolDiscoveryTarget

enum class SymbolDiscoveryContainment {
    DIRECT,
    DESCENDANTS,
}

enum class SymbolDiscoveryDirectoryFailure {
    BLANK,
    ABSOLUTE,
    CONTROL_CHARACTER,
    NON_CANONICAL,
}

/** Canonical workspace-relative directory restriction evaluated before candidate budget use. */
@JvmInline
value class SymbolDiscoveryDirectory private constructor(val value: String) {
    companion object {
        fun parse(raw: String): Refinement<SymbolDiscoveryDirectory, SymbolDiscoveryDirectoryFailure> =
            when {
                raw.isBlank() -> Refinement.Rejected(SymbolDiscoveryDirectoryFailure.BLANK)
                raw.startsWith('/') -> Refinement.Rejected(SymbolDiscoveryDirectoryFailure.ABSOLUTE)
                raw.any(Char::isISOControl) -> Refinement.Rejected(SymbolDiscoveryDirectoryFailure.CONTROL_CHARACTER)
                raw != "." && raw.split('/').any { it.isBlank() || it == "." || it == ".." } ->
                    Refinement.Rejected(SymbolDiscoveryDirectoryFailure.NON_CANONICAL)
                else -> Refinement.Refined(SymbolDiscoveryDirectory(raw))
            }
    }
}

enum class SymbolDiscoveryPackageFailure {
    BLANK,
    INVALID_SEGMENT,
}

/** Canonical dotted package restriction established from declaration PSI, not file spelling. */
@JvmInline
value class SymbolDiscoveryPackage private constructor(val value: String) {
    companion object {
        private val segment = Regex("[A-Za-z_][A-Za-z0-9_]*")

        fun parse(raw: String): Refinement<SymbolDiscoveryPackage, SymbolDiscoveryPackageFailure> =
            when {
                raw.isBlank() -> Refinement.Rejected(SymbolDiscoveryPackageFailure.BLANK)
                raw.split('.').any { !segment.matches(it) } ->
                    Refinement.Rejected(SymbolDiscoveryPackageFailure.INVALID_SEGMENT)
                else -> Refinement.Refined(SymbolDiscoveryPackage(raw))
            }
    }
}

data class SymbolDiscoveryDirectoryConstraint(
    val directory: SymbolDiscoveryDirectory,
    val containment: SymbolDiscoveryContainment,
) {
    /** The absolute path this restriction names, which [observer] reports as present or absent. */
    fun presence(
        workspace: CanonicalWorkspaceRoot,
        observer: SymbolDiscoveryDirectoryObserver,
    ): SymbolDiscoveryDirectoryPresence = observer.observe(requestedPath(workspace))

    /** The absolute, normalized path this restriction names inside [workspace]. */
    fun requestedPath(workspace: CanonicalWorkspaceRoot): Path =
        Path.of(workspace.value).resolve(directory.value).normalize()

    /**
     * Whether a file under one of [roots] can satisfy this restriction. A restriction that meets no root selects no
     * source, so an empty answer under it would be vacuous rather than a proven absence.
     */
    fun meetsAnyRoot(workspace: CanonicalWorkspaceRoot, roots: List<ModelOwnedSourceRoot>): Boolean {
        val requested = requestedPath(workspace)
        return roots.any { root ->
            val source = Path.of(root.sourceRoot.value)
            when (containment) {
                SymbolDiscoveryContainment.DIRECT -> requested.startsWith(source)
                SymbolDiscoveryContainment.DESCENDANTS -> requested.startsWith(source) || source.startsWith(requested)
            }
        }
    }
}

/** Whether the path a directory restriction names exists, as observed once where the scope is compiled. */
enum class SymbolDiscoveryDirectoryPresence {
    PRESENT,
    ABSENT,
}

/**
 * The one effect a directory restriction needs. A restriction on a path that does not exist selects nothing, so an
 * empty answer under it would not prove an absence; the scope compiler asks before it reads any index.
 */
fun interface SymbolDiscoveryDirectoryObserver {
    fun observe(path: Path): SymbolDiscoveryDirectoryPresence
}

data class SymbolDiscoveryPackageConstraint(
    val packageName: SymbolDiscoveryPackage,
    val containment: SymbolDiscoveryContainment,
)

/** Non-empty compiler declaration-kind restriction applied before candidate work accounting. */
class SymbolDiscoveryDeclarationKinds private constructor(val values: Set<CompilerSymbolKind>) {
    companion object {
        fun from(
            raw: Set<CompilerSymbolKind>
        ): Refinement<SymbolDiscoveryDeclarationKinds, SymbolDiscoveryDeclarationKindsFailure> =
            if (raw.isEmpty()) {
                Refinement.Rejected(SymbolDiscoveryDeclarationKindsFailure.EMPTY)
            } else {
                Refinement.Refined(SymbolDiscoveryDeclarationKinds(Collections.unmodifiableSet(raw.toSet())))
            }
    }

    override fun equals(other: Any?): Boolean = other is SymbolDiscoveryDeclarationKinds && values == other.values

    override fun hashCode(): Int = values.hashCode()
}

enum class SymbolDiscoveryDeclarationKindsFailure {
    EMPTY
}

/** Intersected discovery restrictions applied inside the compiled IntelliJ scope. */
data class SymbolDiscoveryConstraints(
    val directory: SymbolDiscoveryDirectoryConstraint?,
    val packageName: SymbolDiscoveryPackageConstraint?,
    val declarationKinds: SymbolDiscoveryDeclarationKinds? = null,
    val sourceSets: SymbolDiscoverySourceSets = SymbolDiscoverySourceSets.All,
) {
    companion object {
        val None: SymbolDiscoveryConstraints = SymbolDiscoveryConstraints(null, null, null)
    }
}

class SymbolDiscoveryRequest
private constructor(
    val scope: SymbolSearchScopeRequest,
    val target: SymbolDiscoveryTarget,
    val budget: SymbolDiscoveryBudget,
    val constraints: SymbolDiscoveryConstraints,
    val remainder: SymbolDiscoveryRemainder?,
) {
    companion object {
        operator fun invoke(
            scope: SymbolSearchScopeRequest,
            target: ConstrainedSymbolDiscoveryTarget,
            budget: SymbolDiscoveryBudget,
            constraints: SymbolDiscoveryConstraints = SymbolDiscoveryConstraints.None,
            remainder: SymbolDiscoveryRemainder? = null,
        ): SymbolDiscoveryRequest = SymbolDiscoveryRequest(scope, target, budget, constraints, remainder)

        operator fun invoke(
            scope: SymbolSearchScopeRequest,
            target: SupplementalSymbolDiscoveryTarget,
            budget: SymbolDiscoveryBudget,
        ): SymbolDiscoveryRequest =
            SymbolDiscoveryRequest(
                scope,
                target,
                budget,
                SymbolDiscoveryConstraints.None,
                null,
            )
    }

    override fun equals(other: Any?): Boolean =
        other is SymbolDiscoveryRequest &&
            scope == other.scope &&
            target == other.target &&
            budget == other.budget &&
            constraints == other.constraints &&
            remainder == other.remainder

    override fun hashCode(): Int {
        var result = scope.hashCode()
        result = 31 * result + target.hashCode()
        result = 31 * result + budget.hashCode()
        result = 31 * result + constraints.hashCode()
        return 31 * result + (remainder?.hashCode() ?: 0)
    }

    override fun toString(): String =
        "SymbolDiscoveryRequest(scope=$scope, target=$target, budget=$budget, constraints=$constraints)"
}

private fun SymbolDiscoveryKind.isDeclaration(): Boolean =
    when (this) {
        SymbolDiscoveryKind.CLASS,
        SymbolDiscoveryKind.SYMBOL -> true
        SymbolDiscoveryKind.FILE,
        SymbolDiscoveryKind.TEXT -> false
    }

/** Stable contract projection; unrestricted selectors preserve their historic fingerprint bytes. */
fun SymbolDiscoveryConstraints.fingerprintFields(): List<String> =
    if (this == SymbolDiscoveryConstraints.None) emptyList()
    else
        buildList {
            add("discovery-constraints-v1")
            add(directory?.directory?.value ?: "")
            add(directory?.containment?.name ?: "")
            add(packageName?.packageName?.value ?: "")
            add(packageName?.containment?.name ?: "")
            val kinds = declarationKinds?.values?.map { it.name }?.sorted().orEmpty()
            add(kinds.size.toString())
            addAll(kinds)
            when (val selected = sourceSets) {
                SymbolDiscoverySourceSets.All -> add("all-source-sets")
                is SymbolDiscoverySourceSets.Exact -> {
                    add("exact-source-sets")
                    add(selected.values.size.toString())
                    addAll(selected.values.map { it.value }.sorted())
                }
            }
        }
