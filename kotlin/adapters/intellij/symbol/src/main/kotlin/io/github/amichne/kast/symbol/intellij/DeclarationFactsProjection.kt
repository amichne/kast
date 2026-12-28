@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.analysis.api.KaIdeApi::class,
)

package io.github.amichne.kast.symbol.intellij

import com.intellij.psi.PsiCompiledElement
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiEllipsisType
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiModifierListOwner
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiType
import com.intellij.psi.PsiVariable
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.DeclarationAnnotationResolution
import io.github.amichne.kast.symbol.contract.DeclarationAnnotations
import io.github.amichne.kast.symbol.contract.DeclarationClassName
import io.github.amichne.kast.symbol.contract.DeclarationFacts
import io.github.amichne.kast.symbol.contract.DeclarationModality
import io.github.amichne.kast.symbol.contract.DeclarationModalityFact
import io.github.amichne.kast.symbol.contract.DeclarationModifier
import io.github.amichne.kast.symbol.contract.DeclarationParameter
import io.github.amichne.kast.symbol.contract.DeclarationParameterArity
import io.github.amichne.kast.symbol.contract.DeclarationReceiver
import io.github.amichne.kast.symbol.contract.DeclarationType
import io.github.amichne.kast.symbol.contract.DeclarationTypes
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotated
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotation
import org.jetbrains.kotlin.analysis.api.javaInterop.asKaType
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassInitializerSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassifierSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDestructuringDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaEnumEntrySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaKotlinPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaScriptSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtModifierListOwner

/** Detaches the facts of [symbol], which the compiler gives for [declaration]. */
internal fun KaSession.declarationFacts(
    declaration: PsiNamedElement,
    symbol: KaDeclarationSymbol,
    plugins: CompilerPluginCoverage,
): DeclarationFacts {
    // A `val` parameter of a primary constructor is a property and a parameter at once.
    val subject = (symbol as? KaValueParameterSymbol)?.primaryConstructorProperty ?: symbol
    val names =
        if (declaration is PsiMember && declaration !is KtModifierListOwner)
            declaration.annotationNames() + kotlinNames(subject)
        else subject.annotated().flatMap { it.annotations }.map { annotationNames(it) }
    return DeclarationFacts(
        annotations = annotations(names),
        modifiers = subject.compilerModifiers() + declaration.keywordModifiers(),
        modality = modality(subject.modality.declared(), plugins),
        types = types(subject),
    )
}

/** Facts of a Java member that has no compiler symbol of its own. */
internal fun KaSession.javaMemberFacts(member: PsiMember, plugins: CompilerPluginCoverage): DeclarationFacts {
    val modality =
        if (member.hasModifierProperty(PsiModifier.FINAL)) DeclarationModality.FINAL else DeclarationModality.OPEN
    return DeclarationFacts(
        annotations = annotations(member.annotationNames()),
        modifiers = member.keywordModifiers(),
        modality = modality(if (member is PsiVariable) DeclarationModality.FINAL else modality, plugins),
        types =
            when (member) {
                is PsiMethod ->
                    DeclarationTypes.Function(
                        DeclarationReceiver.Absent,
                        member.parameterList.parameters.map { declared ->
                            parameter(
                                declared.type.element().asKaType(member)?.let { declarationType(it) },
                                declared.isVarArgs,
                            )
                        },
                        member.returnType?.asKaType(member)?.let { declarationType(it) } ?: DeclarationType.Unresolved,
                    )
                is PsiVariable ->
                    DeclarationTypes.Variable(
                        DeclarationReceiver.Absent,
                        member.type.asKaType(member)?.let { declarationType(it) } ?: DeclarationType.Unresolved,
                    )
                else -> DeclarationTypes.NotCallable
            },
    )
}

private fun PsiType.element(): PsiType = (this as? PsiEllipsisType)?.componentType ?: this

private fun parameter(type: DeclarationType?, vararg: Boolean) =
    DeclarationParameter(
        type ?: DeclarationType.Unresolved,
        if (vararg) DeclarationParameterArity.VARARG else DeclarationParameterArity.SINGLE,
    )

private fun KaSession.types(symbol: KaDeclarationSymbol): DeclarationTypes =
    when (symbol) {
        is KaClassifierSymbol,
        is KaClassInitializerSymbol,
        is KaDestructuringDeclarationSymbol,
        is KaEnumEntrySymbol,
        is KaScriptSymbol -> DeclarationTypes.NotCallable
        is KaFunctionSymbol ->
            DeclarationTypes.Function(
                receiver(symbol),
                symbol.valueParameters.map { parameter(declarationType(it.returnType), it.isVararg) },
                declarationType(symbol.returnType),
            )
        is KaCallableSymbol -> DeclarationTypes.Variable(receiver(symbol), declarationType(symbol.returnType))
    }

private fun KaSession.receiver(symbol: KaCallableSymbol): DeclarationReceiver =
    when (val receiver = symbol.receiverParameter) {
        null -> DeclarationReceiver.Absent
        else -> DeclarationReceiver.Present(declarationType(receiver.returnType))
    }

/** Kotlin writes an annotation of the field, an accessor or the constructor parameter on the property. */
private fun KaDeclarationSymbol.annotated(): List<KaAnnotated> =
    when (this) {
        is KaKotlinPropertySymbol ->
            listOfNotNull(this, backingFieldSymbol, getter, setter, setter?.parameter, primaryConstructorParameter)
        is KaPropertySymbol -> listOfNotNull(this, getter, setter)
        is KaCallableSymbol,
        is KaClassifierSymbol,
        is KaClassInitializerSymbol,
        is KaDestructuringDeclarationSymbol,
        is KaScriptSymbol -> listOf(this)
    }

/** The class of one annotation, with the alias that the source writes. An empty set has no resolved class. */
private fun KaSession.annotationNames(annotation: KaAnnotation): Set<DeclarationClassName> {
    val name = annotation.classId?.declarationClassName()
    val written = (annotation.psi as? KtAnnotationEntry)?.typeReference?.type?.abbreviation?.classId
    return if (name == null) emptySet() else setOfNotNull(name, written?.declarationClassName())
}

/**
 * Java resolves its own annotations. The compiler guesses the class of a Java annotation that does not resolve, so its
 * answer never closes a gap here.
 */
private fun PsiModifierListOwner.annotationNames(): List<Set<DeclarationClassName>> = annotations.map { annotation ->
    val name =
        if (annotation is PsiCompiledElement) annotation.qualifiedName
        else annotation.resolveAnnotationType()?.qualifiedName
    when (val parsed = name?.let(DeclarationClassName::parse)) {
        is Refinement.Refined -> setOf(parsed.value)
        is Refinement.Rejected,
        null -> emptySet()
    }
}

/** The names that Kotlin gives to Java annotations, such as `kotlin.Deprecated` for `java.lang.Deprecated`. */
private fun KaSession.kotlinNames(symbol: KaDeclarationSymbol): List<Set<DeclarationClassName>> =
    symbol
        .annotated()
        .flatMap { it.annotations }
        .mapNotNull { annotation -> annotation.classId?.takeIf { findClass(it) != null }?.declarationClassName() }
        .map(::setOf)

private fun annotations(names: List<Set<DeclarationClassName>>): DeclarationAnnotations =
    DeclarationAnnotations.of(
        names.flatten().toSet(),
        if (names.any { it.isEmpty() }) DeclarationAnnotationResolution.INCOMPLETE
        else DeclarationAnnotationResolution.COMPLETE,
    )

private fun modality(modality: DeclarationModality, plugins: CompilerPluginCoverage): DeclarationModalityFact =
    when (plugins) {
        CompilerPluginCoverage.APPLIED -> DeclarationModalityFact.Effective(modality)
        CompilerPluginCoverage.NOT_APPLIED -> DeclarationModalityFact.PluginNotApplied
    }

private fun KaSymbolModality.declared(): DeclarationModality =
    when (this) {
        KaSymbolModality.FINAL -> DeclarationModality.FINAL
        KaSymbolModality.OPEN -> DeclarationModality.OPEN
        KaSymbolModality.ABSTRACT -> DeclarationModality.ABSTRACT
        KaSymbolModality.SEALED -> DeclarationModality.SEALED
    }

private fun KaDeclarationSymbol.compilerModifiers(): Set<DeclarationModifier> = buildSet {
    addIf(isExpect, DeclarationModifier.EXPECT)
    addIf(isActual, DeclarationModifier.ACTUAL)
    addIf(isExternal, DeclarationModifier.EXTERNAL)
    when (val symbol = this@compilerModifiers) {
        is KaNamedFunctionSymbol -> {
            addIf(symbol.isSuspend, DeclarationModifier.SUSPEND)
            addIf(symbol.isInline, DeclarationModifier.INLINE)
            addIf(symbol.isOperator, DeclarationModifier.OPERATOR)
            addIf(symbol.isInfix, DeclarationModifier.INFIX)
            addIf(symbol.isOverride, DeclarationModifier.OVERRIDE)
        }
        is KaNamedClassSymbol -> {
            addIf(symbol.isData, DeclarationModifier.DATA)
            addIf(symbol.isInline, DeclarationModifier.VALUE)
        }
        is KaKotlinPropertySymbol -> {
            addIf(symbol.isConst, DeclarationModifier.CONST)
            addIf(symbol.isOverride, DeclarationModifier.OVERRIDE)
            addIf(symbol.getter?.isInline == true || symbol.setter?.isInline == true, DeclarationModifier.INLINE)
        }
        else -> Unit
    }
}

private fun MutableSet<DeclarationModifier>.addIf(present: Boolean, modifier: DeclarationModifier) {
    if (present) add(modifier)
}

private fun PsiElement.keywordModifiers(): Set<DeclarationModifier> =
    when (this) {
        is KtModifierListOwner -> KOTLIN_KEYWORDS.filterValues(::hasModifier).keys
        is PsiModifierListOwner -> JAVA_KEYWORDS.filterValues { modifierList?.hasExplicitModifier(it) == true }.keys
        else -> emptySet()
    }

private val KOTLIN_KEYWORDS =
    mapOf(
        DeclarationModifier.OPEN to KtTokens.OPEN_KEYWORD,
        DeclarationModifier.ABSTRACT to KtTokens.ABSTRACT_KEYWORD,
        DeclarationModifier.SEALED to KtTokens.SEALED_KEYWORD,
    )

private val JAVA_KEYWORDS =
    mapOf(
        DeclarationModifier.ABSTRACT to PsiModifier.ABSTRACT,
        DeclarationModifier.SEALED to PsiModifier.SEALED,
    )
