@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.analysis.api.KaIdeApi::class,
)

package io.github.amichne.kast.symbol.intellij

import com.intellij.psi.PsiClass
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.PsiNamedElement
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.WorkAllowance
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import io.github.amichne.kast.symbol.contract.LocalDeclarationAddress
import io.github.amichne.kast.symbol.contract.LocalDeclarationProjectionFailure
import io.github.amichne.kast.symbol.contract.LocalPropertyMutability
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySourceOffset
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.JavaMemberIdentity
import io.github.amichne.kast.workspace.intellij.read.javaMemberIdentity
import io.github.amichne.kast.workspace.intellij.read.localIdentityAdmitted
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.containingSymbol
import org.jetbrains.kotlin.analysis.api.javaInterop.callableSymbol
import org.jetbrains.kotlin.analysis.api.javaInterop.namedClassSymbol
import org.jetbrains.kotlin.analysis.api.projectStructure.kaModule
import org.jetbrains.kotlin.analysis.api.symbols.KaAnonymousObjectSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaKotlinPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaLocalVariableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolLocation
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty

internal sealed interface IntellijCompilerSymbolLookupResult {
    data class Found(
        val evidence: CompilerGroundedSymbolEvidence,
        val nameOffset: SymbolDiscoverySourceOffset? = null,
    ) : IntellijCompilerSymbolLookupResult

    data class Rejected(val reason: IntellijSymbolSelectorRejection) : IntellijCompilerSymbolLookupResult
}

internal fun interface IntellijCompilerSymbolLookup {
    /**
     * Proof transition: `(CompiledIntellijSearchScope, IntellijExactDeclarationLookupKey) ->
     * IntellijCompilerSymbolLookupResult`.
     *
     * A found result establishes one scope-contained Kotlin declaration resolved to a detached K2 compiler identity.
     * [IntellijSymbolSelectorRejection] is the closed expected failure. Live PSI, K2 symbols, files, and scopes remain
     * inside this request-local call.
     */
    fun find(
        compiledScope: CompiledIntellijSearchScope,
        key: IntellijExactDeclarationLookupKey,
    ): IntellijCompilerSymbolLookupResult
}

/** Request-local K2 exact-symbol lookup; no analysis-session value crosses [find]. */
internal class IntellijKotlinCompilerSymbolLookup(
    private val psiLookup: IntellijPsiExactDeclarationLookup,
    private val observation: IntellijReadObservation = IntellijReadObservation.None,
    private val capture: IntellijExactRevalidationCapture? = null,
) : IntellijCompilerSymbolLookup {
    /**
     * Proof transition: `(CompiledIntellijSearchScope, IntellijExactDeclarationLookupKey) ->
     * IntellijCompilerSymbolLookupResult`.
     *
     * Establishes that exact scope/name/offset PSI resolution produced one [KtNamedDeclaration], then K2 analysis
     * produced a closed symbol kind, qualified identity state, and overload-aware compiler identity.
     * [IntellijSymbolSelectorRejection] is the closed expected failure. Raw K2 values are detached before the analysis
     * session ends.
     */
    override fun find(
        compiledScope: CompiledIntellijSearchScope,
        key: IntellijExactDeclarationLookupKey,
    ): IntellijCompilerSymbolLookupResult {
        val live =
            when (val lookup = psiLookup.findLive(compiledScope, key)) {
                is IntellijLiveExactDeclarationLookupResult.Found -> lookup
                is IntellijLiveExactDeclarationLookupResult.Rejected ->
                    return IntellijCompilerSymbolLookupResult.Rejected(lookup.reason.toSymbolSelectorRejection())
            }
        val declaration = live.declaration
        if (!declaration.isValid) return rejected(IntellijSymbolSelectorRejection.STALE_LOCATION)
        observation.count(IntellijReadCounter.COMPILER_REFINEMENTS)
        val projection =
            when (val result = compilerProjection(declaration, key.file)) {
                is IntellijCompilerSymbolProjectionResult.Projected -> result.projection
                is IntellijCompilerSymbolProjectionResult.Rejected -> {
                    observation.count(IntellijReadCounter.COMPILER_REFINEMENTS_REJECTED)
                    return rejected(result.reason)
                }
            }
        return when (
            val evidence =
                CompilerGroundedSymbolEvidence.fromBoundary(
                    file = key.file,
                    rawStartInclusive = live.evidence.range.startInclusive,
                    rawEndExclusive = live.evidence.range.endExclusive,
                    rawName = declaration.compilerDeclarationName(),
                    rawQualifiedIdentity = projection.qualifiedIdentity,
                    kind = projection.kind,
                    signature = projection.signature,
                )
        ) {
            is Refinement.Refined -> {
                capture?.capture(key.file, declaration.containingFile)
                IntellijCompilerSymbolLookupResult.Found(
                    evidence.value,
                    declaration.sourceNameOffset(evidence.value.range),
                )
            }
            is Refinement.Rejected -> rejected(IntellijSymbolSelectorRejection.INTERNAL_INVARIANT)
        }
    }

    private fun compilerProjection(
        declaration: PsiNamedElement,
        file: SymbolDiscoveryFileIdentity,
    ): IntellijCompilerSymbolProjectionResult =
        observation.observedAnalyze(declaration.kaModule(null)) {
            when (val member = javaMemberIdentity(declaration)) {
                is JavaMemberIdentity.Proven ->
                    IntellijCompilerSymbolProjectionResult.Projected(
                        IntellijCompilerSymbolProjection(member.kind, member.qualifiedIdentity, member.signature)
                    )
                JavaMemberIdentity.Unavailable -> compilerProjectionRejected()
                JavaMemberIdentity.OfSymbol ->
                    symbolOf(declaration)
                        ?.toCompilerProjection(
                            session = this,
                            observation = observation,
                            file = file,
                            workAllowance = capture?.executionWorkAllowance ?: defaultLocalCompilerTypeAllowance(),
                        ) ?: compilerProjectionRejected()
            }
        }

    private fun KaSession.symbolOf(declaration: PsiNamedElement): KaSymbol? =
        when (declaration) {
            is KtNamedDeclaration -> declaration.symbol
            is PsiClass -> declaration.namedClassSymbol
            is PsiMember -> declaration.callableSymbol
            else -> null
        }
}

/** Only the PSI name token places a declaration name. An implicit name has no source occurrence. */
internal fun PsiNamedElement.sourceNameOffset(range: ExactDeclarationTextRange): SymbolDiscoverySourceOffset? {
    val token = (this as? PsiNameIdentifierOwner)?.nameIdentifier ?: return null
    val start = token.textRange?.startOffset ?: return null
    // In an escaped Kotlin identifier the opening backtick precedes the name itself.
    val offset = if (this is KtNamedDeclaration && token.text == "`$name`") start + 1 else start
    if (offset !in range.startInclusive until range.endExclusive) return null
    return when (val parsed = SymbolDiscoverySourceOffset.parse(offset)) {
        is Refinement.Refined -> parsed.value
        is Refinement.Rejected -> error("An offset within a declaration is non-negative")
    }
}

internal data class IntellijCompilerSymbolProjection(
    val kind: CompilerSymbolKind,
    val qualifiedIdentity: String?,
    val signature: CanonicalCompilerSignature,
)

internal sealed interface IntellijCompilerSymbolProjectionResult {
    data class Projected(val projection: IntellijCompilerSymbolProjection) : IntellijCompilerSymbolProjectionResult

    data class Rejected(val reason: IntellijSymbolSelectorRejection) : IntellijCompilerSymbolProjectionResult
}

/**
 * Proof transition: `KaSymbol -> IntellijCompilerSymbolProjectionResult`.
 *
 * A projected result establishes a closed public kind plus versioned, fixed-size, canonical-signature compiler
 * identity. Rejection is the closed [IntellijSymbolSelectorRejection.COMPILER_IDENTITY_UNAVAILABLE] state. Raw K2
 * values remain inside the analysis-session receiver.
 */
internal fun KaSymbol.toCompilerProjection(
    session: KaSession,
    observation: IntellijReadObservation,
    file: SymbolDiscoveryFileIdentity,
    depth: Int = 0,
    workAllowance: WorkAllowance = defaultLocalCompilerTypeAllowance(),
): IntellijCompilerSymbolProjectionResult {
    com.intellij.openapi.progress.ProgressManager.checkCanceled()
    if (workAllowance is WorkAllowance.Bounded && depth > DEFAULT_LOCAL_OWNER_DEPTH)
        return localProjectionRejected(LocalDeclarationProjectionFailure.OwnerDepthExceeded, observation)
    val primaryProperty = (this as? KaValueParameterSymbol)?.generatedPrimaryConstructorProperty
    if (primaryProperty != null)
        return primaryProperty.toCompilerProjection(session, observation, file, depth, workAllowance)
    if (location == KaSymbolLocation.LOCAL || with(session) { containingSymbol is KaAnonymousObjectSymbol })
        return localCompilerProjection(session, observation, file, depth, workAllowance)
    return qualifiedCompilerProjection(session, observation, file, depth, workAllowance)
}

private fun KaSymbol.localCompilerProjection(
    session: KaSession,
    observation: IntellijReadObservation,
    file: SymbolDiscoveryFileIdentity,
    depth: Int,
    workAllowance: WorkAllowance,
): IntellijCompilerSymbolProjectionResult {
    if (!hasSupportedLocalDeclaration())
        return localProjectionRejected(LocalDeclarationProjectionFailure.UnsupportedDeclaration, observation)
    when (val proof = localDeclarationCompilerTypeProof(workAllowance)) {
        is Refinement.Refined -> Unit
        is Refinement.Rejected -> return localProjectionRejected(proof.failure, observation)
    }
    val address =
        when (val admitted = localAddress(session, observation, file, depth, workAllowance)) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> return localProjectionRejected(admitted.failure, observation)
        }
    val result = localSignatureProjection(address)
    when (result) {
        is IntellijCompilerSymbolProjectionResult.Projected -> observation.localIdentityAdmitted()
        is IntellijCompilerSymbolProjectionResult.Rejected ->
            return localProjectionRejected(LocalDeclarationProjectionFailure.SignatureUnavailable, observation)
    }
    return result
}

private fun KaSymbol.hasSupportedLocalDeclaration(): Boolean {
    val declaration = psi
    return (this is KaAnonymousObjectSymbol &&
        (declaration as? org.jetbrains.kotlin.psi.KtObjectDeclaration)?.isObjectLiteral() == true) ||
        (this is KaNamedFunctionSymbol && declaration is KtNamedFunction && declaration.name != null) ||
        (this is KaLocalVariableSymbol && declaration is KtProperty && declaration.isLocal) ||
        // Only a member of an anonymous object reaches the local projection as a Kotlin property.
        (this is KaKotlinPropertySymbol && declaration is KtProperty && !declaration.isLocal)
}

private fun KaSymbol.localSignatureProjection(
    address: LocalDeclarationAddress
): IntellijCompilerSymbolProjectionResult =
    when (this) {
        is KaAnonymousObjectSymbol ->
            projected(
                CompilerSymbolKind.CLASSLIKE,
                null,
                CanonicalCompilerSignature.anonymousObject(address, superTypes.map { it.toString() }),
            )
        is KaNamedFunctionSymbol ->
            projected(
                CompilerSymbolKind.FUNCTION,
                null,
                CanonicalCompilerSignature.localFunction(
                    address,
                    receiverParameter?.returnType?.toString(),
                    contextReceivers.map { it.type.toString() },
                    valueParameters.map { it.returnType.toString() },
                    typeParameters.size,
                    returnType.toString(),
                ),
            )
        is KaLocalVariableSymbol ->
            projected(
                CompilerSymbolKind.PROPERTY,
                null,
                CanonicalCompilerSignature.localProperty(
                    address,
                    returnType.toString(),
                    if (isVal) LocalPropertyMutability.VAL else LocalPropertyMutability.VAR,
                ),
            )
        is KaKotlinPropertySymbol ->
            projected(
                CompilerSymbolKind.PROPERTY,
                null,
                CanonicalCompilerSignature.localProperty(
                    address,
                    returnType.toString(),
                    if (isVal) LocalPropertyMutability.VAL else LocalPropertyMutability.VAR,
                ),
            )
        else -> compilerProjectionRejected()
    }

private fun rejected(reason: IntellijSymbolSelectorRejection): IntellijCompilerSymbolLookupResult.Rejected =
    IntellijCompilerSymbolLookupResult.Rejected(reason)

private fun IntellijExactDeclarationLookupRejection.toSymbolSelectorRejection(): IntellijSymbolSelectorRejection =
    when (this) {
        IntellijExactDeclarationLookupRejection.STALE_LOCATION -> IntellijSymbolSelectorRejection.STALE_LOCATION
        IntellijExactDeclarationLookupRejection.OUTSIDE_SCOPE -> IntellijSymbolSelectorRejection.OUTSIDE_SCOPE
        IntellijExactDeclarationLookupRejection.AMBIGUOUS_DECLARATION ->
            IntellijSymbolSelectorRejection.AMBIGUOUS_DECLARATION
        IntellijExactDeclarationLookupRejection.UNSUPPORTED_DECLARATION ->
            IntellijSymbolSelectorRejection.UNSUPPORTED_DECLARATION
    }

private fun com.intellij.psi.PsiNamedElement.compilerDeclarationName(): String =
    name
        ?: if (this is org.jetbrains.kotlin.psi.KtObjectDeclaration && isObjectLiteral())
            io.github.amichne.kast.symbol.contract.ANONYMOUS_OBJECT_DECLARATION_NAME
        else ""
