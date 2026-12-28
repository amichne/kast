@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.analysis.api.KaIdeApi::class,
)

package io.github.amichne.kast.source.intellij

import com.intellij.psi.PsiClass
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiNamedElement
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.WorkAllowance
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignatureFailure
import io.github.amichne.kast.symbol.contract.CompilerDeclarationAddress
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.DeclarationOverload
import io.github.amichne.kast.symbol.contract.LocalDeclarationProjectionFailure
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.symbol.contract.SymbolSelector
import io.github.amichne.kast.symbol.contract.compilerKind
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.JavaMemberIdentity
import io.github.amichne.kast.workspace.intellij.read.LocalCompilerDeclaration
import io.github.amichne.kast.workspace.intellij.read.declarationOverload
import io.github.amichne.kast.workspace.intellij.read.hasLocalIdentity
import io.github.amichne.kast.workspace.intellij.read.javaMemberIdentity
import io.github.amichne.kast.workspace.intellij.read.localIdentityAdmitted
import io.github.amichne.kast.workspace.intellij.read.localIdentityRejected
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.javaInterop.callableSymbol
import org.jetbrains.kotlin.analysis.api.javaInterop.namedClassSymbol
import org.jetbrains.kotlin.analysis.api.projectStructure.kaModule
import org.jetbrains.kotlin.analysis.api.symbols.KaBackingFieldSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassLikeSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaEnumEntrySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaJavaFieldSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaKotlinPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaLocalVariableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeAliasSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.psi.KtNamedDeclaration

internal fun PsiNamedElement.compilerEvidence(
    selector: SymbolSelector,
    observation: IntellijReadObservation,
    workAllowance: WorkAllowance = defaultLocalSourceCompilerTypeAllowance(),
): Refinement<CompilerGroundedSymbolEvidence, SourceCompilerEvidenceFailure> {
    val (result, overload) = sourceCompilerProjection(selector.file, observation, workAllowance)
    val projection =
        when (result) {
            is SourceCompilerProjectionResult.Projected -> result.projection
            is SourceCompilerProjectionResult.LocalRejected -> {
                observation.localIdentityRejected(result.failure)
                return Refinement.Rejected(result.failure.sourceEvidenceFailure())
            }
            SourceCompilerProjectionResult.Rejected ->
                return Refinement.Rejected(SourceCompilerEvidenceFailure.UNAVAILABLE)
        }
    return when (
        val evidence =
            CompilerGroundedSymbolEvidence.fromBoundary(
                file = selector.file,
                rawStartInclusive = textRange.startOffset,
                rawEndExclusive = textRange.endOffset,
                rawName = this.compilerDeclarationName(),
                rawQualifiedIdentity = projection.qualifiedIdentity,
                kind = projection.kind,
                signature = projection.signature,
                overload = overload,
            )
    ) {
        is Refinement.Refined -> {
            if (projection.signature.declarationAddress is CompilerDeclarationAddress.Local)
                observation.localIdentityAdmitted()
            Refinement.Refined(evidence.value)
        }
        is Refinement.Rejected -> {
            if (projection.signature.declarationAddress is CompilerDeclarationAddress.Local)
                observation.localIdentityRejected(LocalDeclarationProjectionFailure.SignatureUnavailable)
            Refinement.Rejected(SourceCompilerEvidenceFailure.UNAVAILABLE)
        }
    }
}

/** Kotlin declarations analyze in their own file; Java members reach K2 through their Java interop symbols. */
private fun PsiNamedElement.sourceCompilerProjection(
    file: SymbolDiscoveryFileIdentity,
    observation: IntellijReadObservation,
    workAllowance: WorkAllowance,
): Pair<SourceCompilerProjectionResult, DeclarationOverload> =
    when (this) {
        is KtNamedDeclaration ->
            analyze(this) {
                val projected =
                    symbol.sourceProjection(this, file, observation = observation, workAllowance = workAllowance)
                projected to declarationOverload(this@sourceCompilerProjection, file)
            }
        is PsiClass ->
            analyze(kaModule(null)) {
                val projected =
                    namedClassSymbol?.sourceProjection(
                        session = this,
                        file = file,
                        observation = observation,
                        workAllowance = workAllowance,
                    ) ?: SourceCompilerProjectionResult.Rejected
                projected to DeclarationOverload.Unstated
            }
        is PsiMember ->
            analyze(kaModule(null)) {
                val projected =
                    when (val member = javaMemberIdentity(this@sourceCompilerProjection)) {
                        is JavaMemberIdentity.Proven ->
                            SourceCompilerProjectionResult.Projected(
                                SourceCompilerProjection(member.kind, member.qualifiedIdentity, member.signature)
                            )
                        JavaMemberIdentity.Unavailable -> SourceCompilerProjectionResult.Rejected
                        JavaMemberIdentity.OfSymbol ->
                            callableSymbol?.sourceProjection(
                                session = this,
                                file = file,
                                observation = observation,
                                workAllowance = workAllowance,
                            ) ?: SourceCompilerProjectionResult.Rejected
                    }
                projected to declarationOverload(this@sourceCompilerProjection, file)
            }
        else -> SourceCompilerProjectionResult.Rejected to DeclarationOverload.Unstated
    }

private data class SourceCompilerProjection(
    val kind: CompilerSymbolKind,
    val qualifiedIdentity: String?,
    val signature: CanonicalCompilerSignature,
)

private sealed interface SourceCompilerProjectionResult {
    data class Projected(val projection: SourceCompilerProjection) : SourceCompilerProjectionResult

    data class LocalRejected(val failure: LocalDeclarationProjectionFailure) : SourceCompilerProjectionResult

    data object Rejected : SourceCompilerProjectionResult
}

private fun KaSymbol.sourceProjection(
    session: KaSession,
    file: SymbolDiscoveryFileIdentity,
    depth: Int = 0,
    observation: IntellijReadObservation,
    workAllowance: WorkAllowance,
): SourceCompilerProjectionResult {
    if (workAllowance is WorkAllowance.Bounded && depth > DEFAULT_LOCAL_SOURCE_OWNER_DEPTH)
        return SourceCompilerProjectionResult.LocalRejected(LocalDeclarationProjectionFailure.OwnerDepthExceeded)
    // A primary-constructor `val` analyzes as its parameter; the declaration a ref names is the property it generates.
    if (this is KaValueParameterSymbol)
        return generatedPrimaryConstructorProperty?.sourceProjection(session, file, depth, observation, workAllowance)
            ?: SourceCompilerProjectionResult.Rejected
    if (hasLocalIdentity(session)) return localSourceProjection(session, file, depth, observation, workAllowance)
    return qualifiedSourceProjection()
}

private fun KaSymbol.localSourceProjection(
    session: KaSession,
    file: SymbolDiscoveryFileIdentity,
    depth: Int,
    observation: IntellijReadObservation,
    workAllowance: WorkAllowance,
): SourceCompilerProjectionResult {
    val declaration =
        when (val supported = LocalCompilerDeclaration.of(this)) {
            is Refinement.Refined -> supported.value
            is Refinement.Rejected -> return SourceCompilerProjectionResult.LocalRejected(supported.failure)
        }
    when (val proof = declaration.localSourceCompilerTypeProof(workAllowance)) {
        is Refinement.Refined -> Unit
        is Refinement.Rejected -> return SourceCompilerProjectionResult.LocalRejected(proof.failure)
    }
    val address =
        when (
            val admitted =
                declaration.localSourceDeclarationAddress(
                    session = session,
                    file = file,
                    depth = depth,
                    workAllowance = workAllowance,
                ) { owner, ownerDepth ->
                    owner.localSourceOwnerSignature(session, file, ownerDepth, observation, workAllowance)
                }
        ) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> return SourceCompilerProjectionResult.LocalRejected(admitted.failure)
        }
    return when (val result = projected(declaration.kind.compilerKind(), null, declaration.signature(address))) {
        is SourceCompilerProjectionResult.Projected -> result
        is SourceCompilerProjectionResult.LocalRejected -> result
        SourceCompilerProjectionResult.Rejected ->
            SourceCompilerProjectionResult.LocalRejected(LocalDeclarationProjectionFailure.SignatureUnavailable)
    }
}

private fun KaSymbol.localSourceOwnerSignature(
    session: KaSession,
    file: SymbolDiscoveryFileIdentity,
    depth: Int,
    observation: IntellijReadObservation,
    workAllowance: WorkAllowance,
): Refinement<CanonicalCompilerSignature, LocalDeclarationProjectionFailure> {
    if (workAllowance is WorkAllowance.Bounded && depth > DEFAULT_LOCAL_SOURCE_OWNER_DEPTH)
        return Refinement.Rejected(LocalDeclarationProjectionFailure.OwnerDepthExceeded)
    if (hasLocalIdentity(session))
        return sourceProjection(session, file, depth, observation, workAllowance).ownerSignature()
    val projected =
        when (this) {
            is KaNamedFunctionSymbol -> {
                val identity =
                    when (val result = localOwnerCallableIdentity(session).observedLocalOwnerIdentity(observation)) {
                        is Refinement.Refined -> result.value.asString()
                        is Refinement.Rejected -> return result
                    }
                projected(CompilerSymbolKind.FUNCTION, identity, sourceFunctionSignature(identity))
            }
            is KaKotlinPropertySymbol -> {
                val identity =
                    when (val result = localOwnerCallableIdentity(session).observedLocalOwnerIdentity(observation)) {
                        is Refinement.Refined -> result.value.asString()
                        is Refinement.Rejected -> return result
                    }
                projected(CompilerSymbolKind.PROPERTY, identity, sourcePropertySignature(identity))
            }
            else -> qualifiedSourceProjection()
        }
    return projected.ownerSignature()
}

private fun SourceCompilerProjectionResult.ownerSignature():
    Refinement<CanonicalCompilerSignature, LocalDeclarationProjectionFailure> =
    when (this) {
        is SourceCompilerProjectionResult.Projected -> Refinement.Refined(projection.signature)
        is SourceCompilerProjectionResult.LocalRejected -> Refinement.Rejected(failure)
        SourceCompilerProjectionResult.Rejected ->
            Refinement.Rejected(LocalDeclarationProjectionFailure.CompilerOwnerUnavailable)
    }

private fun KaSymbol.qualifiedSourceProjection(): SourceCompilerProjectionResult =
    when (this) {
        is KaCallableSymbol -> callableSourceProjection()
        is KaClassLikeSymbol -> classLikeSourceProjection()
        else -> SourceCompilerProjectionResult.Rejected
    }

private fun KaCallableSymbol.callableSourceProjection(): SourceCompilerProjectionResult {
    return when (this) {
        is KaConstructorSymbol -> {
            val identity =
                containingClassId?.asSingleFqName()?.asString()?.let { "$it.<init>" }
                    ?: return SourceCompilerProjectionResult.Rejected
            projected(CompilerSymbolKind.CONSTRUCTOR, identity, sourceFunctionSignature(identity))
        }
        is KaFunctionSymbol -> {
            val identity = callableId?.asSingleFqName()?.asString() ?: return SourceCompilerProjectionResult.Rejected
            projected(CompilerSymbolKind.FUNCTION, identity, sourceFunctionSignature(identity))
        }
        is KaEnumEntrySymbol -> {
            val identity = callableId?.asSingleFqName()?.asString() ?: return SourceCompilerProjectionResult.Rejected
            projected(CompilerSymbolKind.ENUM_ENTRY, identity, CanonicalCompilerSignature.enumEntry(identity))
        }
        is KaKotlinPropertySymbol -> {
            val identity = callableId?.asSingleFqName()?.asString() ?: return SourceCompilerProjectionResult.Rejected
            projected(
                CompilerSymbolKind.PROPERTY,
                identity,
                sourcePropertySignature(identity),
            )
        }
        is KaJavaFieldSymbol -> {
            val identity = callableId?.asSingleFqName()?.asString() ?: return SourceCompilerProjectionResult.Rejected
            projected(CompilerSymbolKind.PROPERTY, identity, sourceFieldSignature(identity))
        }
        is KaBackingFieldSymbol,
        is KaLocalVariableSymbol,
        is KaParameterSymbol,
        is KaSyntheticJavaPropertySymbol -> SourceCompilerProjectionResult.Rejected
    }
}

private fun KaClassLikeSymbol.classLikeSourceProjection(): SourceCompilerProjectionResult {
    return when (this) {
        is KaTypeAliasSymbol -> {
            val identity = classId?.asSingleFqName()?.asString() ?: return SourceCompilerProjectionResult.Rejected
            projected(
                CompilerSymbolKind.TYPE_ALIAS,
                identity,
                CanonicalCompilerSignature.typeAlias(identity),
            )
        }
        is KaClassLikeSymbol -> {
            val identity = classId?.asSingleFqName()?.asString() ?: return SourceCompilerProjectionResult.Rejected
            projected(
                CompilerSymbolKind.CLASSLIKE,
                identity,
                CanonicalCompilerSignature.classLike(identity),
            )
        }
        else -> SourceCompilerProjectionResult.Rejected
    }
}

private fun KaFunctionSymbol.sourceFunctionSignature(
    identity: String
): Refinement<CanonicalCompilerSignature, CanonicalCompilerSignatureFailure> =
    CanonicalCompilerSignature.function(
        identity,
        receiverParameter?.returnType?.toString(),
        contextReceivers.map { it.type.toString() },
        valueParameters.map { it.returnType.toString() },
        (this as? KaNamedFunctionSymbol)?.typeParameters?.size ?: 0,
    )

private fun KaKotlinPropertySymbol.sourcePropertySignature(
    identity: String
): Refinement<CanonicalCompilerSignature, CanonicalCompilerSignatureFailure> =
    CanonicalCompilerSignature.property(
        identity,
        receiverParameter?.returnType?.toString(),
        contextReceivers.map { it.type.toString() },
        returnType.toString(),
    )

private fun KaJavaFieldSymbol.sourceFieldSignature(
    identity: String
): Refinement<CanonicalCompilerSignature, CanonicalCompilerSignatureFailure> =
    CanonicalCompilerSignature.property(
        rawQualifiedIdentity = identity,
        rawReceiverType = null,
        rawContextReceiverTypes = emptyList(),
        rawReturnType = returnType.toString(),
    )

private fun projected(
    kind: CompilerSymbolKind,
    identity: String?,
    signature: Refinement<CanonicalCompilerSignature, CanonicalCompilerSignatureFailure>,
): SourceCompilerProjectionResult =
    when (signature) {
        is Refinement.Refined ->
            SourceCompilerProjectionResult.Projected(SourceCompilerProjection(kind, identity, signature.value))
        is Refinement.Rejected -> SourceCompilerProjectionResult.Rejected
    }
