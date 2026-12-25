package io.github.amichne.kast.symbol.intellij

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryMatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryOutcome
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryPackageConstraint
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryRequest
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryTarget
import io.github.amichne.kast.symbol.contract.SymbolLocalDeclarationPolicy
import io.github.amichne.kast.symbol.contract.SymbolNameDiscoveryKind
import java.nio.file.Path
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtSuperTypeCallEntry

/** The source shape of a class that decides which members the Kotlin compiler generates for it. */
internal data class IntellijGeneratedMemberOwner(
    val data: Boolean,
    val enum: Boolean,
    val primaryProperties: Int,
    val extendsClass: Boolean = false,
) {
    /**
     * The kind of the member named [name] that the compiler generates for this owner, or null when it generates none. A
     * data class gets `componentN` for each primary constructor property, `copy`, `equals`, `hashCode` and `toString`;
     * a data object gets the last three; an enum class gets `values`, `valueOf` and `entries`. A member the source
     * declares itself is a source declaration, so callers ask only after selection found none. A data class that
     * extends a class may inherit a final `equals`, `hashCode` or `toString`, and then the compiler generates none of
     * them; without the superclass, the probe does not claim them.
     */
    fun generatedKind(name: String): CompilerSymbolKind? =
        when {
            enum && name in ENUM_FUNCTIONS -> CompilerSymbolKind.FUNCTION
            enum && name == ENUM_ENTRIES -> CompilerSymbolKind.PROPERTY
            data && !extendsClass && name in DATA_FUNCTIONS -> CompilerSymbolKind.FUNCTION
            data && primaryProperties > 0 && name == "copy" -> CompilerSymbolKind.FUNCTION
            data && name.componentIndex()?.let { it in 1..primaryProperties } == true -> CompilerSymbolKind.FUNCTION
            else -> null
        }

    private companion object {
        /**
         * Only the canonical spelling `componentN`, N a positive decimal without a leading zero or sign, is generated.
         */
        fun String.componentIndex(): Int? =
            removePrefix("component").takeIf { it != this && it.matches(CANONICAL_INDEX) }?.toIntOrNull()

        val CANONICAL_INDEX = Regex("[1-9][0-9]*")
    }
}

/** Whether a class declared in one file gets a compiler-generated member with a name and one of the kinds. */
internal fun interface IntellijGeneratedMemberProbe {
    fun generates(
        scope: CompiledIntellijSearchScope,
        file: Path,
        name: String,
        kinds: Set<CompilerSymbolKind>,
        locals: SymbolLocalDeclarationPolicy,
        packageName: SymbolDiscoveryPackageConstraint?,
    ): Boolean
}

/** Reads the PSI of one file inside the compiled scope. It reads no index and no other file. */
internal class NativeIntellijGeneratedMemberProbe(private val project: Project) : IntellijGeneratedMemberProbe {
    override fun generates(
        scope: CompiledIntellijSearchScope,
        file: Path,
        name: String,
        kinds: Set<CompilerSymbolKind>,
        locals: SymbolLocalDeclarationPolicy,
        packageName: SymbolDiscoveryPackageConstraint?,
    ): Boolean {
        val virtualFile = LocalFileSystem.getInstance().findFileByNioFile(file) ?: return false
        if (virtualFile.isDirectory || !scope.nativeScope.contains(virtualFile)) return false
        val source = PsiManager.getInstance(project).findFile(virtualFile) ?: return false
        // Ordinary discovery filters a file outside the requested package, so its owners cannot change the answer.
        val admission = packageName.admitPackage { source.packageEvidence() }
        if (admission != IntellijDiscoveryItemAdmission.ADMITTED) return false
        return when (source) {
            is KtFile ->
                PsiTreeUtil.collectElementsOfType(source, KtClassOrObject::class.java).any { owner ->
                    (locals == SymbolLocalDeclarationPolicy.INCLUDE || !owner.isLocal) &&
                        owner.generatedMemberOwner().generatedKind(name) in kinds
                }
            is PsiJavaFile ->
                source.isJavaSource() &&
                    PsiTreeUtil.collectElementsOfType(source, PsiClass::class.java).any { owner ->
                        owner.javaLocationKind() != null && owner.javaGeneratedKind(name) in kinds
                    }
            else -> false
        }
    }
}

/**
 * The kind of the member named [name] that Java adds to this enum or record. An enum gets `values` and `valueOf`, and
 * Kotlin reads its `entries`. A record gets an accessor for each component, `equals`, `hashCode` and `toString`.
 */
private fun PsiClass.javaGeneratedKind(name: String): CompilerSymbolKind? =
    when {
        isEnum && name in ENUM_FUNCTIONS -> CompilerSymbolKind.FUNCTION
        isEnum && name == ENUM_ENTRIES -> CompilerSymbolKind.PROPERTY
        isRecord && (name in DATA_FUNCTIONS || recordComponents.any { it.name == name }) -> CompilerSymbolKind.FUNCTION
        else -> null
    }

private const val ENUM_ENTRIES = "entries"

private val ENUM_FUNCTIONS = setOf("values", "valueOf")

private val DATA_FUNCTIONS = setOf("equals", "hashCode", "toString")

private fun KtClassOrObject.generatedMemberOwner(): IntellijGeneratedMemberOwner =
    IntellijGeneratedMemberOwner(
        data = hasModifier(KtTokens.DATA_KEYWORD),
        enum = (this as? KtClass)?.isEnum() == true,
        primaryProperties = primaryConstructorParameters.count { it.hasValOrVar() },
        extendsClass = superTypeListEntries.any { it is KtSuperTypeCallEntry },
    )

/**
 * An exact name that selects no declaration in one file may still name a member the compiler generates for a class
 * declared there, such as a data class `component1`. That member exists, so an empty answer would read as "no such
 * member". Selection is rejected with a reason that says the member is compiler-generated instead.
 */
internal class IntellijGeneratedMemberSelection(private val probe: IntellijGeneratedMemberProbe) {
    /** Runs [enumerate] first; only its complete empty answer for an exact name in one file reaches the probe. */
    fun discover(
        scope: CompiledIntellijSearchScope,
        request: SymbolDiscoveryRequest,
        enumerate: () -> IntellijNativeDiscoveryExecution,
    ): IntellijNativeDiscoveryExecution {
        val execution = enumerate()
        val outcome = (execution as? IntellijNativeDiscoveryExecution.Produced)?.outcome
        if (outcome !is SymbolDiscoveryOutcome.Complete || outcome.batch.candidates.isNotEmpty()) return execution
        val name = request.target as? SymbolDiscoveryTarget.Name ?: return execution
        val directory = request.constraints.directory ?: return execution
        val generated =
            name.match == SymbolDiscoveryMatch.EXACT_NAME &&
                name.kind == SymbolNameDiscoveryKind.SYMBOL &&
                request.remainder == null &&
                probe.generates(
                    scope,
                    directory.requestedPath(request.scope.lease.workspaceRoot),
                    name.pattern.value,
                    request.requestedDeclarationKinds(),
                    name.locals,
                    request.constraints.packageName,
                )
        return if (generated) {
            IntellijNativeDiscoveryExecution.Rejected(IntellijNativeDiscoveryRejection.NAME_COMPILER_GENERATED)
        } else {
            execution
        }
    }
}
