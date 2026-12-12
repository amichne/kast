package io.github.amichne.kast.symbol.intellij

import com.intellij.ide.highlighter.JavaFileType
import com.intellij.openapi.project.Project
import com.intellij.psi.search.FileTypeIndex
import com.intellij.psi.search.GlobalSearchScope
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryMatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryOutcome
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryProgress
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryQualification
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryQualifications
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryRequest
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryTarget
import io.github.amichne.kast.symbol.contract.SymbolNameDiscoveryKind

/** Whether a compiled scope holds Java source. Only the workspace's own source counts, never a library's. */
internal fun interface IntellijJavaSourcePresence {
    fun holdsJavaSource(scope: GlobalSearchScope): Boolean
}

/** One file-type index lookup inside the compiled scope. It reads no PSI and stops at the first Java file. */
internal class NativeIntellijJavaSourcePresence(private val project: Project) : IntellijJavaSourcePresence {
    override fun holdsJavaSource(scope: GlobalSearchScope): Boolean =
        FileTypeIndex.containsFileOfType(
            JavaFileType.INSTANCE,
            GlobalSearchScope.projectScope(project).intersectWith(scope),
        )
}

/**
 * A selection that reads Kotlin declarations only cannot prove the absence of a Java declaration. A fuzzy name reads
 * the Kotlin name indexes, so Java source in its scope leaves the answer qualified; its Kotlin rows stand. An ALL
 * selection and an exact name read Java source themselves and need no such check.
 */
internal class IntellijJavaDeclarationUniverse(private val presence: IntellijJavaSourcePresence) {
    /** Decides from the file-type index before [enumerate] starts any declaration work. */
    fun discover(
        scope: CompiledIntellijSearchScope,
        request: SymbolDiscoveryRequest,
        enumerate: () -> IntellijNativeDiscoveryExecution,
    ): IntellijNativeDiscoveryExecution {
        val unread =
            request.omitsJavaDeclarations() &&
                scope.population != IntellijScopePopulation.KNOWN_EMPTY &&
                presence.holdsJavaSource(scope.nativeScope)
        val execution = enumerate()
        return if (unread) execution.qualifiedBy(SymbolDiscoveryQualification.JAVA_DECLARATIONS_UNREAD) else execution
    }
}

/** Whether the selection reads Kotlin declarations only while a requested kind can come from Java source. */
internal fun SymbolDiscoveryRequest.omitsJavaDeclarations(): Boolean {
    val name = target as? SymbolDiscoveryTarget.Name ?: return false
    return name.kind != SymbolNameDiscoveryKind.FILE &&
        name.match == SymbolDiscoveryMatch.FUZZY &&
        requestedDeclarationKinds().any { it in JAVA_DECLARATION_KINDS }
}

private fun IntellijNativeDiscoveryExecution.qualifiedBy(
    qualification: SymbolDiscoveryQualification
): IntellijNativeDiscoveryExecution =
    when (this) {
        is IntellijNativeDiscoveryExecution.Rejected -> this
        is IntellijNativeDiscoveryExecution.Produced ->
            IntellijNativeDiscoveryExecution.Produced(
                when (val produced = outcome) {
                    is SymbolDiscoveryOutcome.Complete ->
                        SymbolDiscoveryOutcome.Qualified(
                            produced.batch,
                            SymbolDiscoveryQualifications.from(setOf(qualification)).discoveryRefined(),
                            SymbolDiscoveryProgress.Exhausted,
                        )
                    is SymbolDiscoveryOutcome.Qualified ->
                        SymbolDiscoveryOutcome.Qualified(
                            produced.batch,
                            SymbolDiscoveryQualifications.from(produced.qualifications.values + qualification)
                                .discoveryRefined(),
                            produced.progress,
                        )
                }
            )
    }
