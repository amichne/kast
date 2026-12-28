@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.analysis.api.KaIdeApi::class,
)

package io.github.amichne.kast.change.intellij

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.change.contract.AddDeclarationKind
import io.github.amichne.kast.change.contract.AddedTextSpan
import io.github.amichne.kast.change.contract.ExpectedAddDeclarationDelta
import io.github.amichne.kast.change.contract.LiveAddDeclarationChangePlan
import io.github.amichne.kast.change.verify.AddedAliasUses
import io.github.amichne.kast.change.verify.AddedImplicitReceiver
import io.github.amichne.kast.change.verify.BindingComparisonScope
import io.github.amichne.kast.change.verify.CompilerReobservedMutationAnchor
import io.github.amichne.kast.change.verify.HostedAddDeclarationSemanticEvidence
import io.github.amichne.kast.change.verify.HostedAddDeclarationSemanticObservation
import io.github.amichne.kast.change.verify.HostedAddDeclarationSemanticObservationFailure
import io.github.amichne.kast.change.verify.IntroducedDeclarations
import io.github.amichne.kast.change.verify.ObservedAddDeclarationDelta
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignatureFailure
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSelector
import io.github.amichne.kast.workspace.contract.LiveSemanticReadAuthority
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import io.github.amichne.kast.workspace.intellij.read.declarationOverload
import java.nio.file.Path
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassLikeSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaEnumEntrySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaKotlinPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeAliasSymbol
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunctionType
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtTypeAlias

internal fun observeLiveAddDeclaration(
    project: Project,
    authority: LiveSemanticReadAuthority,
    plan: LiveAddDeclarationChangePlan,
): HostedAddDeclarationSemanticObservation {
    if (project.isDisposed || DumbService.getInstance(project).isDumb) {
        return rejected(HostedAddDeclarationSemanticObservationFailure.PROJECT_UNAVAILABLE)
    }
    if (
        authority.workspaceRoot != plan.basis.observation.reference.workspaceRoot ||
            authority.reference.host != plan.basis.observation.reference.host
    ) {
        return rejected(HostedAddDeclarationSemanticObservationFailure.ROOT_OR_GENERATION_MISMATCH)
    }
    return try {
        ReadAction.nonBlocking<HostedAddDeclarationSemanticObservation> {
                observeRead(
                    project,
                    authority,
                    HostedSemanticObservationInput(
                        prior = plan.target.evidence,
                        scope = plan.target.scope,
                        constraints = plan.target.constraints,
                        expectedDelta = plan.expectedSemanticDelta,
                        addedText = plan.addedText,
                    ),
                )
            }
            .inSmartMode(project)
            .executeSynchronously()
    } catch (cancellation: ProcessCanceledException) {
        throw cancellation
    } catch (_: Exception) {
        rejected(HostedAddDeclarationSemanticObservationFailure.EVIDENCE_REJECTED)
    }
}

private data class HostedSemanticObservationInput(
    val prior: CompilerGroundedSymbolEvidence,
    val scope: SymbolSearchScope,
    val constraints: SymbolDiscoveryConstraints,
    val expectedDelta: ExpectedAddDeclarationDelta,
    val addedText: AddedTextSpan,
)

private fun observeRead(
    project: Project,
    authority: SemanticReadAuthority,
    input: HostedSemanticObservationInput,
): HostedAddDeclarationSemanticObservation {
    val prior = input.prior
    val expectedDelta = input.expectedDelta
    val virtual =
        LocalFileSystem.getInstance()
            .findFileByNioFile(
                Path.of(
                    (prior.file as? SymbolDiscoveryFileIdentity.Workspace)?.path?.value
                        ?: return rejected(HostedAddDeclarationSemanticObservationFailure.TARGET_UNAVAILABLE)
                )
            ) ?: return rejected(HostedAddDeclarationSemanticObservationFailure.TARGET_UNAVAILABLE)
    val file =
        PsiManager.getInstance(project).findFile(virtual) as? KtFile
            ?: return rejected(HostedAddDeclarationSemanticObservationFailure.TARGET_UNAVAILABLE)
    val declarations = PsiTreeUtil.collectElementsOfType(file, KtNamedDeclaration::class.java)
    val anchor =
        declarations.singleOrNull { declaration ->
            declaration.name == prior.name.value && declaration.textRange.startOffset == prior.range.startInclusive
        } ?: return rejected(HostedAddDeclarationSemanticObservationFailure.DECLARATION_MISSING_OR_AMBIGUOUS)
    val added =
        file.addedDeclaration(expectedDelta, input.addedText)
            ?: return rejected(HostedAddDeclarationSemanticObservationFailure.DECLARATION_MISSING_OR_AMBIGUOUS)
    if (file.packageFqName.asString() != expectedDelta.packageName || added.name == null) {
        return rejected(HostedAddDeclarationSemanticObservationFailure.EVIDENCE_REJECTED)
    }
    val currentFile =
        when (
            val admitted =
                SymbolDiscoveryFileIdentity.fromBoundary(
                    authority.workspaceRoot,
                    Path.of(virtual.path),
                    virtual.url,
                )
        ) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> return rejected(HostedAddDeclarationSemanticObservationFailure.EVIDENCE_REJECTED)
        }
    val evidence =
        anchor.compilerEvidence(currentFile)
            ?: return rejected(HostedAddDeclarationSemanticObservationFailure.EVIDENCE_REJECTED)
    val introduced =
        when (val observed = added.introducedDeclarations(authority, currentFile)) {
            is Refinement.Refined -> observed.value
            is Refinement.Rejected -> return rejected(observed.failure)
        }
    val reobserved =
        when (val admitted = CompilerReobservedMutationAnchor.admit(prior, evidence)) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> return rejected(HostedAddDeclarationSemanticObservationFailure.EVIDENCE_REJECTED)
        }
    val delta =
        when (
            val admitted =
                ObservedAddDeclarationDelta.fromCompilerBoundary(
                    packageName = file.packageFqName.asString(),
                    declarationName = checkNotNull(added.name),
                    declarationKind = checkNotNull(added.addDeclarationKind()),
                    matchingDeclarationCount = 1,
                )
        ) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> return rejected(HostedAddDeclarationSemanticObservationFailure.EVIDENCE_REJECTED)
        }
    return HostedAddDeclarationSemanticObservation.Observed(
        HostedAddDeclarationSemanticEvidence(
            SymbolSelector.issue(
                lease = authority,
                scope = input.scope,
                evidence = reobserved.evidence,
                constraints = input.constraints,
            ),
            delta,
            introduced,
        )
    )
}

/**
 * The declaration that the edit wrote at [text]. An overload elsewhere in the file, or a declaration inside the added
 * one, can have the same name and kind, so the place of the text identifies the declaration.
 */
private fun KtFile.addedDeclaration(expected: ExpectedAddDeclarationDelta, text: AddedTextSpan): KtNamedDeclaration? {
    val matching =
        PsiTreeUtil.collectElementsOfType(this, KtNamedDeclaration::class.java).filter { declaration ->
            text.startInclusive <= declaration.textRange.startOffset &&
                declaration.textRange.endOffset <= text.endExclusive &&
                declaration.name == expected.declarationName &&
                declaration.addDeclarationKind() == expected.declarationKind
        }
    return matching.singleOrNull { declaration ->
        matching.none { it !== declaration && it.textRange.contains(declaration.textRange) }
    }
}

/**
 * The selectors that the binding comparison reads for the declaration that [expected] names at [text] in [source], as
 * the verification of an applied edit observes them. [file] is the parsed source at [source]. Call it in a read action,
 * in smart mode, on committed documents.
 *
 * A caller outside the verification uses it to run the same comparison on source that already holds the declaration.
 */
fun observeIntroducedDeclarations(
    authority: SemanticReadAuthority,
    file: KtFile,
    source: SymbolDiscoveryFileIdentity.Workspace,
    expected: ExpectedAddDeclarationDelta,
    text: AddedTextSpan,
): Refinement<IntroducedDeclarations, HostedAddDeclarationSemanticObservationFailure> {
    val added =
        file.addedDeclaration(expected, text)
            ?: return Refinement.Rejected(
                HostedAddDeclarationSemanticObservationFailure.DECLARATION_MISSING_OR_AMBIGUOUS
            )
    return added.introducedDeclarations(authority, source)
}

/** The selector that the binding comparison reads, and whether the declaration is a new implicit receiver. */
private fun KtNamedDeclaration.introducedDeclarations(
    authority: SemanticReadAuthority,
    file: SymbolDiscoveryFileIdentity,
): Refinement<IntroducedDeclarations, HostedAddDeclarationSemanticObservationFailure> =
    compilerEvidence(file)?.let { evidence ->
        Refinement.Refined(
            IntroducedDeclarations(
                added =
                    SymbolSelector.issue(
                        lease = authority,
                        scope = BindingComparisonScope.WORKSPACE_SOURCES.search,
                        evidence = evidence,
                        constraints = SymbolDiscoveryConstraints.None,
                    ),
                receiver =
                    if (this is KtObjectDeclaration && isCompanion()) AddedImplicitReceiver.COMPANION_OBJECT
                    else AddedImplicitReceiver.NONE,
                aliasUses = aliasUses(),
            )
        )
    } ?: Refinement.Rejected(HostedAddDeclarationSemanticObservationFailure.EVIDENCE_REJECTED)

/**
 * Only an alias of a function type certainly has no constructor and is no value. Kotlin permits a constructor call
 * through an alias of a nullable class type.
 */
private fun KtNamedDeclaration.aliasUses(): AddedAliasUses {
    val alias = this as? KtTypeAlias ?: return AddedAliasUses.LISTED
    val aliased = alias.getTypeReference()?.typeElement
    return if (aliased is KtFunctionType) AddedAliasUses.LISTED else AddedAliasUses.CONSTRUCTION_UNLISTED
}

internal fun KtNamedDeclaration.compilerEvidence(file: SymbolDiscoveryFileIdentity): CompilerGroundedSymbolEvidence? {
    val (projected, overload) =
        analyze(this) { symbol.compilerProjection() to declarationOverload(this@compilerEvidence, file) }
    val projection = projected ?: return null
    return CompilerGroundedSymbolEvidence.fromBoundary(
            file = file,
            rawStartInclusive = textRange.startOffset,
            rawEndExclusive = textRange.endOffset,
            rawName = name.orEmpty(),
            rawQualifiedIdentity = projection.qualifiedIdentity,
            kind = projection.kind,
            signature = projection.signature,
            overload = overload,
        )
        .valueOrNull()
}

private data class CompilerProjection(
    val kind: CompilerSymbolKind,
    val qualifiedIdentity: String,
    val signature: CanonicalCompilerSignature,
)

private fun KaSymbol.compilerProjection(): CompilerProjection? =
    when (this) {
        is KaCallableSymbol -> callableProjection()
        is KaClassLikeSymbol -> classLikeProjection()
        else -> null
    }

private fun KaCallableSymbol.callableProjection(): CompilerProjection? =
    when (this) {
        is KaConstructorSymbol -> {
            val owner = containingClassId?.asSingleFqName()?.asString() ?: return null
            projected(CompilerSymbolKind.CONSTRUCTOR, "$owner.<init>", functionSignature("$owner.<init>"))
        }
        is KaFunctionSymbol -> {
            val callable = callableId?.asSingleFqName()?.asString() ?: return null
            projected(CompilerSymbolKind.FUNCTION, callable, functionSignature(callable))
        }
        is KaEnumEntrySymbol -> {
            val entry = callableId?.asSingleFqName()?.asString() ?: return null
            projected(CompilerSymbolKind.ENUM_ENTRY, entry, CanonicalCompilerSignature.enumEntry(entry))
        }
        is KaKotlinPropertySymbol -> {
            val callable = callableId?.asSingleFqName()?.asString() ?: return null
            projected(
                CompilerSymbolKind.PROPERTY,
                callable,
                CanonicalCompilerSignature.property(
                    rawQualifiedIdentity = callable,
                    rawReceiverType = receiverParameter?.returnType?.toString(),
                    rawContextReceiverTypes = contextReceivers.map { it.type.toString() },
                    rawReturnType = returnType.toString(),
                ),
            )
        }
        else -> null
    }

private fun KaClassLikeSymbol.classLikeProjection(): CompilerProjection? =
    when (this) {
        is KaTypeAliasSymbol -> {
            val identity = classId?.asSingleFqName()?.asString() ?: return null
            projected(CompilerSymbolKind.TYPE_ALIAS, identity, CanonicalCompilerSignature.typeAlias(identity))
        }
        is KaClassLikeSymbol -> {
            val identity = classId?.asSingleFqName()?.asString() ?: return null
            projected(CompilerSymbolKind.CLASSLIKE, identity, CanonicalCompilerSignature.classLike(identity))
        }
        else -> null
    }

private fun KaFunctionSymbol.functionSignature(
    qualifiedIdentity: String
): Refinement<CanonicalCompilerSignature, CanonicalCompilerSignatureFailure> =
    CanonicalCompilerSignature.function(
        rawQualifiedIdentity = qualifiedIdentity,
        rawReceiverType = receiverParameter?.returnType?.toString(),
        rawContextReceiverTypes = contextReceivers.map { it.type.toString() },
        rawValueParameterTypes = valueParameters.map { it.returnType.toString() },
        rawTypeParameterCount = (this as? KaNamedFunctionSymbol)?.typeParameters?.size ?: 0,
    )

private fun projected(
    kind: CompilerSymbolKind,
    qualifiedIdentity: String,
    signature: Refinement<CanonicalCompilerSignature, CanonicalCompilerSignatureFailure>,
): CompilerProjection? =
    when (signature) {
        is Refinement.Refined -> CompilerProjection(kind, qualifiedIdentity, signature.value)
        is Refinement.Rejected -> null
    }

private fun <Value, Failure> Refinement<Value, Failure>.valueOrNull(): Value? =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> null
    }

private fun KtDeclaration.addDeclarationKind(): AddDeclarationKind? =
    when (this) {
        is KtClass ->
            when {
                isInterface() -> AddDeclarationKind.INTERFACE
                isEnum() -> AddDeclarationKind.ENUM_CLASS
                isAnnotation() -> AddDeclarationKind.ANNOTATION_CLASS
                else -> AddDeclarationKind.CLASS
            }
        is KtObjectDeclaration -> AddDeclarationKind.OBJECT
        is KtNamedFunction -> AddDeclarationKind.FUNCTION
        is KtProperty -> AddDeclarationKind.PROPERTY
        is KtTypeAlias -> AddDeclarationKind.TYPE_ALIAS
        else -> null
    }

private fun rejected(
    failure: HostedAddDeclarationSemanticObservationFailure
): HostedAddDeclarationSemanticObservation.Rejected = HostedAddDeclarationSemanticObservation.Rejected(failure)
