@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.symbol.intellij

import com.intellij.openapi.application.readAction
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.project.Project
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiRecordComponent
import com.intellij.psi.search.GlobalSearchScope
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.DeclarationClassName
import io.github.amichne.kast.symbol.contract.DeclarationClassNamesRequest
import io.github.amichne.kast.symbol.contract.DeclarationClassPresence
import io.github.amichne.kast.symbol.contract.DeclarationFacts
import io.github.amichne.kast.symbol.contract.ExactSymbolRequest
import io.github.amichne.kast.symbol.contract.SymbolSearchScopeRequest
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCall
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadStage
import io.github.amichne.kast.workspace.intellij.read.IntellijReadUnexpectedFailure
import io.github.amichne.kast.workspace.intellij.read.bodiedConstant
import io.github.amichne.kast.workspace.intellij.read.call
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import java.util.concurrent.CancellationException
import org.jetbrains.kotlin.analysis.api.projectStructure.kaModule
import org.jetbrains.kotlin.builtins.jvm.JavaToKotlinClassMap
import org.jetbrains.kotlin.idea.stubindex.KotlinFullClassNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinFullTypeAliasNameIndex
import org.jetbrains.kotlin.name.FqName

internal typealias IntellijFactsRead<Value> = Refinement<Value, IntellijSymbolSelectorRejection>

/** Reads detached declaration facts. Live PSI, scopes and compiler values stay inside one read action. */
internal class IntellijDeclarationFactsReader(
    private val scopeQuery: IntellijSearchScopeQueryAdapter,
    private val plugins: IntellijCompilerPluginCoverage,
    private val observation: IntellijReadObservation = IntellijReadObservation.None,
    private val limits: ReadLimits = ReadLimits.Default,
) {
    /**
     * The lease of the selector is the lease of this read, so the text and the range of the declaration are the ones
     * that the selector proves. The read finds that declaration again and does not compile its identity a second time.
     */
    suspend fun read(
        project: Project,
        currentLease: SemanticReadAuthority,
        request: ExactSymbolRequest,
        modelCompilation: WorkspaceSearchScopeModelCompilation,
    ): IntellijFactsRead<DeclarationFacts> {
        val selector = request.selector
        when (val admission = admitSymbolSelectorLease(selector.lease, currentLease)) {
            IntellijSymbolSelectorLeaseAdmission.Admitted -> Unit
            is IntellijSymbolSelectorLeaseAdmission.Rejected -> return Refinement.Rejected(admission.reason)
        }
        return readAction {
            val scoped =
                scopeQuery.execute(
                    project = project,
                    request = SymbolSearchScopeRequest(selector.lease, selector.scope),
                    modelCompilation = modelCompilation,
                ) { compiled ->
                    project.admitted {
                        val lookup = IntellijPsiExactDeclarationLookup(project, observation)
                        when (val live = lookup.findLive(compiled, selector.lookupKey())) {
                            is IntellijLiveExactDeclarationLookupResult.Found -> facts(live.declaration)
                            is IntellijLiveExactDeclarationLookupResult.Rejected ->
                                Refinement.Rejected(live.reason.toSymbolSelectorRejection())
                        }
                    }
                }
            when (scoped) {
                is IntellijScopedQueryResult.Completed -> scoped.value
                is IntellijScopedQueryResult.Rejected ->
                    Refinement.Rejected(IntellijSymbolSelectorRejection.SCOPE_REJECTED)
            }
        }
    }

    /** A requested name without an entry is in no index; the caller owns the claim that no class has it. */
    suspend fun classify(
        project: Project,
        currentLease: SemanticReadAuthority,
        request: DeclarationClassNamesRequest,
    ): IntellijFactsRead<Map<DeclarationClassName, DeclarationClassPresence>> {
        when (val admission = admitSymbolSelectorLease(request.lease, currentLease)) {
            IntellijSymbolSelectorLeaseAdmission.Admitted -> Unit
            is IntellijSymbolSelectorLeaseAdmission.Rejected -> return Refinement.Rejected(admission.reason)
        }
        return readAction {
            project.admitted { Refinement.Refined(request.names.known { project.presence(it) }) }
        }
    }

    private fun facts(declaration: PsiNamedElement): IntellijFactsRead<DeclarationFacts> {
        val coverage = plugins.of(declaration)
        return observation.observedAnalyze(declaration.kaModule(null)) {
            val facts =
                if (declaration is PsiMember && declaration.hasNoSymbol()) javaMemberFacts(declaration, coverage)
                else symbolOf(declaration)?.let { declarationFacts(declaration, it, coverage) }
            if (facts == null) Refinement.Rejected(IntellijSymbolSelectorRejection.COMPILER_IDENTITY_UNAVAILABLE)
            else Refinement.Refined(facts)
        }
    }

    private fun Project.presence(name: DeclarationClassName): DeclarationClassPresence? {
        val everywhere = GlobalSearchScope.allScope(this)
        val fqName = FqName(name.value)
        return observation.call(IntellijReadCall.NAMED_DECLARATION_INDEX) {
            when {
                KotlinFullTypeAliasNameIndex[name.value, this, everywhere].isNotEmpty() ||
                    JavaToKotlinClassMap.mapJavaToKotlin(fqName) != null -> DeclarationClassPresence.OTHER_NAME
                KotlinFullClassNameIndex[name.value, this, everywhere].isNotEmpty() ||
                    JavaToKotlinClassMap.mapKotlinToJava(fqName.toUnsafe()) != null ||
                    JavaPsiFacade.getInstance(this).findClass(name.value, everywhere) != null ->
                    DeclarationClassPresence.CLASS
                else -> null
            }
        }
    }

    /** The project must be open and indexed on both sides of the work, or the work proves nothing. */
    private fun <Value> Project.admitted(work: () -> IntellijFactsRead<Value>): IntellijFactsRead<Value> =
        environmentRejection()?.let { before -> Refinement.Rejected(before) } ?: caught(work).stillAdmitted(this)

    private fun <Value> IntellijFactsRead<Value>.stillAdmitted(project: Project): IntellijFactsRead<Value> =
        project.environmentRejection()?.let { after -> Refinement.Rejected(after) } ?: this

    private fun Project.environmentRejection(): IntellijSymbolSelectorRejection? {
        ProgressManager.checkCanceled()
        return when (discoveryEnvironmentState()) {
            IntellijDiscoveryEnvironmentState.READY -> null
            IntellijDiscoveryEnvironmentState.DUMB -> IntellijSymbolSelectorRejection.DUMB_MODE
            IntellijDiscoveryEnvironmentState.DISPOSED -> IntellijSymbolSelectorRejection.PROJECT_DISPOSED
        }
    }

    @Suppress("TooGenericExceptionCaught") // The platform can throw any runtime failure; this boundary names it.
    private fun <Value> caught(work: () -> IntellijFactsRead<Value>): IntellijFactsRead<Value> =
        try {
            work()
        } catch (cancelled: ProcessCanceledException) {
            throw cancelled
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IndexNotReadyException) {
            Refinement.Rejected(IntellijSymbolSelectorRejection.DUMB_MODE)
        } catch (failure: RuntimeException) {
            observation.unexpected(
                IntellijReadUnexpectedFailure.capture(IntellijReadStage.EXACT_REFINEMENT, failure, limits)
            )
            Refinement.Rejected(IntellijSymbolSelectorRejection.NATIVE_FAILURE)
        }
}

private fun PsiMember.hasNoSymbol(): Boolean = this is PsiRecordComponent || bodiedConstant() != null

private fun Set<DeclarationClassName>.known(
    presence: (DeclarationClassName) -> DeclarationClassPresence?
): Map<DeclarationClassName, DeclarationClassPresence> = buildMap {
    for (name in this@known) presence(name)?.let { put(name, it) }
}
