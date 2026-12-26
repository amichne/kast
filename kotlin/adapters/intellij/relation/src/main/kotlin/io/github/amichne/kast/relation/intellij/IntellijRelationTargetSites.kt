package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.PsiElement
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCall
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.call
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.resolution.KaSuccessCallInfo
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.idea.references.KtInvokeFunctionReference
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtOperationReferenceExpression

/** An operator that calls no function, such as `a == null`, names no declaration. */
internal fun PsiElement.isOperatorWithoutCall(): Boolean = this is KtOperationReferenceExpression && !callsFunction()

/**
 * An invoke reference without a target belongs to a call that the compiler may still resolve to an ordinary function.
 * That call invokes nothing, so its invoke reference names no declaration. A call that does not resolve keeps the
 * reference unresolved.
 */
internal fun KtReference.callsWithoutInvoke(observation: IntellijReadObservation): Boolean {
    if (this !is KtInvokeFunctionReference) return false
    val call = element as? KtCallExpression ?: return false
    return observation.observedAnalyze(call) { call.resolveToCall() is KaSuccessCallInfo }
}

/**
 * A value of a function type, or of a source type that extends one, calls the `invoke` that the function type declares.
 * A source type gives K2 a member without a declaration, and that member is no source function.
 */
internal fun KtReference.callsFunctionTypeInvoke(observation: IntellijReadObservation): Boolean =
    observation.observedAnalyze(element) {
        resolveToSymbols().let { symbols ->
            symbols.isNotEmpty() && symbols.all { it is KaNamedFunctionSymbol && confirmsBuiltinFunctionInvoke(it) }
        }
    }

/** The live file of a relation subject: a workspace path through the local file system, an external file by URL. */
internal fun IntellijReadObservation.relationSubjectFile(identity: SymbolDiscoveryFileIdentity): VirtualFile? =
    when (identity) {
        is SymbolDiscoveryFileIdentity.Workspace ->
            call(IntellijReadCall.VFS_FIND_FILE) { LocalFileSystem.getInstance().findFileByPath(identity.path.value) }
        is SymbolDiscoveryFileIdentity.External ->
            call(IntellijReadCall.VFS_FIND_FILE) { VirtualFileManager.getInstance().findFileByUrl(identity.url.value) }
    }
