package io.github.amichne.kast.symbol.intellij

import com.intellij.navigation.NavigationItem
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.SingleRootFileViewProvider
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryContainment
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryMatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryQualification
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryRequest
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryTarget
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolLocalDeclarationPolicy
import io.github.amichne.kast.symbol.contract.SymbolNameDiscoveryKind
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCall
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadSearch
import io.github.amichne.kast.workspace.intellij.read.call
import io.github.amichne.kast.workspace.intellij.read.search
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil

/** Cheap retained constraints choose the index and declaration families before any native work. */
internal fun SymbolDiscoveryRequest.requestedDeclarationKinds(): Set<CompilerSymbolKind> =
    constraints.declarationKinds?.values?.toSet()
        ?: when (target.discoveryKind()) {
            SymbolNameDiscoveryKind.CLASS -> setOf(CompilerSymbolKind.CLASSLIKE)
            SymbolNameDiscoveryKind.SYMBOL ->
                setOf(
                    CompilerSymbolKind.CLASSLIKE,
                    CompilerSymbolKind.ENUM_ENTRY,
                    CompilerSymbolKind.FUNCTION,
                    CompilerSymbolKind.PROPERTY,
                    CompilerSymbolKind.TYPE_ALIAS,
                )
            SymbolNameDiscoveryKind.FILE -> emptySet()
        }

internal fun SymbolDiscoveryRequest.usesScopedDeclarationEnumeration(): Boolean =
    when (val selected = target) {
        is SymbolDiscoveryTarget.All -> false
        is SymbolDiscoveryTarget.Name ->
            selected.kind != SymbolNameDiscoveryKind.FILE && scope.scope.libraryPolicy() == SymbolLibraryPolicy.EXCLUDE
        else -> false
    }

/** Prune provider families before their project-wide key scans when library/file policy requires contributors. */
internal fun SymbolDiscoveryRequest.admitsContributorName(name: String): Boolean {
    val kind = target.discoveryKind()
    if (!kind.isAdmittedContributorName(name)) return false
    if (kind == SymbolNameDiscoveryKind.FILE) return true
    // The class contributors read the class-name index, which also carries enum entries.
    val families =
        when (name) {
            "org.jetbrains.kotlin.idea.goto.KotlinGotoClassContributor",
            "org.jetbrains.kotlin.idea.goto.KotlinGotoClassSymbolContributor" ->
                setOf(CompilerSymbolKind.CLASSLIKE, CompilerSymbolKind.ENUM_ENTRY)
            "org.jetbrains.kotlin.idea.goto.KotlinGotoFunctionSymbolContributor" -> setOf(CompilerSymbolKind.FUNCTION)
            "org.jetbrains.kotlin.idea.goto.KotlinGotoPropertySymbolContributor" -> setOf(CompilerSymbolKind.PROPERTY)
            "org.jetbrains.kotlin.idea.goto.KotlinGotoTypeAliasContributor" -> setOf(CompilerSymbolKind.TYPE_ALIAS)
            else -> return false
        }
    return families.any(requestedDeclarationKinds()::contains)
}

/** Ranked fuzzy-name enumeration retains its global name ranking; ALL uses the detached partition producer. */
internal fun collectScopedKotlinDeclarations(
    project: Project,
    scope: CompiledIntellijSearchScope,
    request: SymbolDiscoveryRequest,
    callbacks: ScopedDeclarationCallbacks,
    limits: io.github.amichne.kast.kernel.ReadLimits = io.github.amichne.kast.kernel.ReadLimits.Default,
    walk: ScopedDeclarationWalk = request.declarationWalk(),
    indexes: IntellijDeclarationIndexes = NativeIntellijDeclarationIndexes(project),
): Boolean {
    val fileLimit =
        (io.github.amichne.kast.kernel.WorkUnitLimit.parse(
                limits[io.github.amichne.kast.kernel.ReadLimitParameter.DISCOVERY_FILES].value.toLong()
            ) as io.github.amichne.kast.kernel.Refinement.Refined)
            .value
    val files =
        ScopedKotlinFileCollection(
            scope = scope,
            workLimit = fileLimit,
            observe = callbacks.observe,
            qualify = callbacks.qualify,
            observation = callbacks.observation,
            walk = walk,
        )
    val complete = supplyScopedFiles(scope, request, callbacks, indexes, files)
    if (!complete && files.stop == ScopedFileCollectionStop.NONE)
        callbacks.qualify(SymbolDiscoveryQualification.PROVIDER_FAILURE)
    if (walk == ScopedDeclarationWalk.UNINDEXED && files.values.isNotEmpty()) {
        // The platform builds no Kotlin PSI for a file too large to index, so no name can be proven absent from it.
        callbacks.qualify(SymbolDiscoveryQualification.PROVIDER_FAILURE)
        return false
    }
    // Native callbacks have ended before any PSI package inspection or declaration traversal.
    val visitor =
        ScopedKotlinDeclarationVisitor(
            manager = PsiManager.getInstance(project),
            constraints = request.constraints,
            kinds = request.requestedDeclarationKinds(),
            observe = callbacks.observe,
            qualify = callbacks.qualify,
            observation = callbacks.observation,
            accept = callbacks.accept,
            walk = walk,
        )
    val reader =
        if (walk != ScopedDeclarationWalk.LOCALS && request.usesExactClasslikeAstTraversal())
            visitor::readExactClasslikes
        else visitor::read
    return files.values.sortedBy { it.path }.all(reader)
}

/** Supplies the scoped Kotlin files to [files]; whether the native index completed its supply. */
private fun supplyScopedFiles(
    scope: CompiledIntellijSearchScope,
    request: SymbolDiscoveryRequest,
    callbacks: ScopedDeclarationCallbacks,
    indexes: IntellijDeclarationIndexes,
    files: ScopedKotlinFileCollection,
): Boolean {
    val packageConstraint = request.constraints.packageName
    return if (packageConstraint?.containment == SymbolDiscoveryContainment.DIRECT) {
        // Exact package membership is authoritative index evidence before file capacity; no package PSI in callbacks.
        callbacks.observation.search(IntellijReadSearch.EXACT_PACKAGE_FILES) { search ->
            indexes.packageFiles(packageConstraint.packageName.value, scope.nativeScope) { file ->
                search.callbackEntered()
                files.accept(file)
            }
        }
    } else
        callbacks.observation.search(IntellijReadSearch.SCOPED_FILES) { search ->
            indexes.kotlinFiles(scope.nativeScope) { file ->
                search.callbackEntered()
                files.accept(file)
            }
        }
}

internal fun SymbolDiscoveryRequest.usesExactClasslikeAstTraversal(): Boolean {
    val name = target as? SymbolDiscoveryTarget.Name ?: return false
    return name.match == SymbolDiscoveryMatch.EXACT_NAME &&
        scope.scope.libraryPolicy() == SymbolLibraryPolicy.EXCLUDE &&
        requestedDeclarationKinds() == setOf(CompilerSymbolKind.CLASSLIKE)
}

/**
 * Which files a declaration walk reads and which of their declarations it admits. The Kotlin name indexes hold every
 * declaration except local ones and those in files too large for the platform to index.
 */
internal enum class ScopedDeclarationWalk {
    /** Every declaration of every scoped file. */
    ALL,

    /** Every declaration that is not local, in every scoped file. */
    NON_LOCAL,

    /** Local functions and properties of workspace source files: what the name indexes omit by design. */
    LOCALS,

    /** Scoped files too large for the platform to index. It reads none of them, so any one fails the search. */
    UNINDEXED,
}

/** A name search that excludes local declarations admits none from a source walk; any other search admits them all. */
internal fun SymbolDiscoveryRequest.declarationWalk(): ScopedDeclarationWalk =
    when ((target as? SymbolDiscoveryTarget.Name)?.locals) {
        SymbolLocalDeclarationPolicy.EXCLUDE -> ScopedDeclarationWalk.NON_LOCAL
        SymbolLocalDeclarationPolicy.INCLUDE,
        null -> ScopedDeclarationWalk.ALL
    }

internal enum class ScopedFileCollectionStop {
    NONE,
    TIME_OR_ENVIRONMENT,
    WORK_LIMIT,
}

/** Capacity is spent only after authoritative file membership, before PSI is acquired. */
internal class ScopedKotlinFileCollection(
    private val scope: CompiledIntellijSearchScope,
    private val workLimit: io.github.amichne.kast.kernel.WorkUnitLimit,
    private val observe: () -> Boolean,
    private val qualify: (SymbolDiscoveryQualification) -> Unit,
    private val walk: ScopedDeclarationWalk = ScopedDeclarationWalk.ALL,
    private val observation: IntellijReadObservation = IntellijReadObservation.None,
) {
    val values = ArrayList<VirtualFile>()
    var stop = ScopedFileCollectionStop.NONE
        private set

    fun accept(file: VirtualFile): Boolean =
        observation.call(IntellijReadCall.SCOPED_FILE_CALLBACK) {
            observation.count(IntellijReadCounter.DISCOVERY_FILE_ENTRIES_SUPPLIED)
            when {
                !observe() -> {
                    stop = ScopedFileCollectionStop.TIME_OR_ENVIRONMENT
                    false
                }
                !scope.nativeScope.contains(file) -> true
                !admitsFile(file) -> true
                values.size.toLong() >= workLimit.value -> {
                    stop = ScopedFileCollectionStop.WORK_LIMIT
                    qualify(SymbolDiscoveryQualification.WORK_LIMIT_REACHED)
                    false
                }
                else -> {
                    observation.count(IntellijReadCounter.DISCOVERY_FILE_CANDIDATES)
                    observation.count(IntellijReadCounter.DISCOVERY_RETAINED_PARTITIONS)
                    observation.count(IntellijReadCounter.DISCOVERY_BYTES_CHARGED, amount = 768 + 2 * file.path.length)
                    values += file
                    true
                }
            }
        }

    private fun admitsFile(file: VirtualFile): Boolean =
        when (walk) {
            ScopedDeclarationWalk.ALL,
            ScopedDeclarationWalk.NON_LOCAL -> true
            ScopedDeclarationWalk.LOCALS -> admittedLocalSource(file)
            ScopedDeclarationWalk.UNINDEXED -> SingleRootFileViewProvider.isTooLargeForIntelligence(file)
        }

    private fun admittedLocalSource(file: VirtualFile): Boolean =
        when (val path = nativePath(file)) {
            is IntellijVirtualFilePath.Absolute ->
                scope.sourceRoots.any { path.value.startsWith(java.nio.file.Path.of(it.sourceRoot.value)) }
            IntellijVirtualFilePath.Relative,
            IntellijVirtualFilePath.Unavailable -> false
        }
}

internal class ScopedKotlinDeclarationVisitor(
    private val manager: PsiManager,
    private val constraints: SymbolDiscoveryConstraints,
    private val kinds: Set<CompilerSymbolKind>,
    private val observe: () -> Boolean,
    private val qualify: (SymbolDiscoveryQualification) -> Unit,
    private val accept: (NavigationItem) -> Boolean,
    private val walk: ScopedDeclarationWalk = ScopedDeclarationWalk.ALL,
    private val observation: IntellijReadObservation = IntellijReadObservation.None,
) {
    fun read(file: VirtualFile): Boolean = read(file, ::visit)

    fun readExactClasslikes(file: VirtualFile): Boolean = read(file, ::visitExactClasslikes)

    fun readSource(file: KtFile, exactClasslikes: Boolean): Boolean {
        if (!observe()) return false
        return readSource(file, if (exactClasslikes) ::visitExactClasslikes else ::visit)
    }

    private fun read(file: VirtualFile, traverse: (KtFile) -> Boolean): Boolean {
        if (!observe()) return false
        val ktFile = observation.call(IntellijReadCall.PSI_FIND_FILE) { manager.findFile(file) } as? KtFile
        if (ktFile == null) {
            qualify(SymbolDiscoveryQualification.UNSUPPORTED_ITEM)
            return true
        }
        return readSource(ktFile, traverse)
    }

    private fun readSource(ktFile: KtFile, traverse: (KtFile) -> Boolean): Boolean {
        return when (
            constraints.packageName.admitPackage { IntellijPackageEvidence.Known(ktFile.packageFqName.asString()) }
        ) {
            IntellijDiscoveryItemAdmission.ADMITTED ->
                observation.call(IntellijReadCall.DECLARATION_PSI_SCAN) { traverse(ktFile) }
            IntellijDiscoveryItemAdmission.FILTERED -> true
            IntellijDiscoveryItemAdmission.UNSUPPORTED -> {
                qualify(SymbolDiscoveryQualification.UNSUPPORTED_ITEM)
                true
            }
        }
    }

    private fun visitExactClasslikes(file: KtFile): Boolean {
        if (!supportsExactClasslikeAst(file)) return legacyVisit(file)
        val binding =
            observation.call(IntellijReadCall.DECLARATION_AST_BINDING) {
                IntellijClasslikeAstBinding.acquire(observe, observation)
            }
        return when (binding) {
            IntellijClasslikeAstBinding.Halted -> false
            IntellijClasslikeAstBinding.Unsupported -> legacyVisit(file)
            IntellijClasslikeAstBinding.UnsupportedParser -> {
                observation.count(IntellijReadCounter.DECLARATION_AST_PARSER_FALLBACKS)
                legacyVisit(file)
            }
            IntellijClasslikeAstBinding.StartupAgent -> {
                observation.count(IntellijReadCounter.DECLARATION_AST_STARTUP_AGENT_FALLBACKS)
                legacyVisit(file)
            }
            is IntellijClasslikeAstBinding.Supported ->
                IntellijClasslikeAstTraversal(binding, observe, observation, ::admit).visit(file)
        }
    }

    private fun supportsExactClasslikeAst(file: KtFile): Boolean =
        when {
            !file.isPhysical || file.isScript() || file.isCompiled -> false
            walk == ScopedDeclarationWalk.LOCALS || kinds != setOf(CompilerSymbolKind.CLASSLIKE) -> false
            else -> true
        }

    private fun legacyVisit(file: KtFile): Boolean {
        observation.count(IntellijReadCounter.DECLARATION_AST_LEGACY_FALLBACKS)
        return visit(file)
    }

    private fun visit(file: KtFile): Boolean {
        var current = file.firstChild
        while (current != null) {
            if (!observe()) return false
            observation.count(IntellijReadCounter.DECLARATION_PSI_NODES_VISITED)
            if (current is KtNamedDeclaration && !admit(current)) return false
            current = current.firstChild ?: nextSiblingWithin(current, file)
        }
        return true
    }

    private fun admit(declaration: KtNamedDeclaration): Boolean {
        if (!walkAdmits(declaration)) return true
        val kind = declaration.discoveryCompilerKind() ?: return true
        return kind !in kinds || accept(declaration)
    }

    private fun walkAdmits(declaration: KtNamedDeclaration): Boolean =
        when (walk) {
            ScopedDeclarationWalk.ALL -> true
            ScopedDeclarationWalk.LOCALS -> declaration.isSupportedLocal()
            ScopedDeclarationWalk.NON_LOCAL,
            ScopedDeclarationWalk.UNINDEXED -> !KtPsiUtil.isLocal(declaration)
        }

    private fun KtNamedDeclaration.isSupportedLocal(): Boolean =
        when (this) {
            is KtNamedFunction -> isLocal
            is KtProperty -> isLocal
            else -> false
        }

    private fun nextSiblingWithin(element: PsiElement, root: KtFile): PsiElement? {
        var current = element
        while (current !== root) {
            if (!observe()) return null
            current.nextSibling?.let {
                return it
            }
            current = current.parent ?: return null
        }
        return null
    }
}

internal data class ScopedDeclarationCallbacks(
    val observe: () -> Boolean,
    val qualify: (SymbolDiscoveryQualification) -> Unit,
    val accept: (NavigationItem) -> Boolean,
    val observation: IntellijReadObservation = IntellijReadObservation.None,
    val consume: () -> Boolean = { true },
    val block: (io.github.amichne.kast.symbol.contract.SymbolDiscoveryBlockCause) -> Unit = {},
    val acceptIndexed: (NavigationItem) -> Boolean = accept,
)
