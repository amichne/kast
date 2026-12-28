@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.analysis.api.KaIdeApi::class,
)

package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiRecordComponent
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.KaCompoundVariableAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.successfulCallOrNull
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.load.java.propertyNameByGetMethodName
import org.jetbrains.kotlin.load.java.propertyNamesBySetMethodName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtUnaryExpression
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.KtValueArgumentName
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelectorOrThis

/** The Java accessors that one Kotlin property-syntax site calls. K2 selects the case; syntax alone never does. */
internal enum class JavaAccessorUse {
    /** A read, a property reference, or an in-place operator such as `plusAssign` that changes the returned value. */
    GETTER,

    /** A plain assignment. */
    SETTER,

    /** A compound assignment or an increment reads the value and writes the result back. */
    GETTER_AND_SETTER;

    val roles: List<ConventionCallRole>
        get() =
            when (this) {
                GETTER -> listOf(ConventionCallRole.JAVA_GETTER)
                SETTER -> listOf(ConventionCallRole.JAVA_SETTER)
                GETTER_AND_SETTER -> listOf(ConventionCallRole.JAVA_GETTER, ConventionCallRole.JAVA_SETTER)
            }
}

/** What K2 proves about one Kotlin name that can use Java property syntax. */
internal sealed interface JavaPropertySite {
    /** K2 resolves the name to a declaration that is no Java property. */
    data object NotJavaProperty : JavaPropertySite

    /** K2 resolves the name to nothing, so no fact about the site is proven. */
    data object Unresolved : JavaPropertySite

    /** K2 resolves the name to a Java property; [accessors] names the accessor that each role of [use] calls. */
    data class Accessed(val use: JavaAccessorUse, val accessors: List<Name>) : JavaPropertySite
}

/** The accessors that one Kotlin name calls through Java property syntax. */
internal fun IntellijK2RelationProjection.javaPropertySite(site: KtNameReferenceExpression): JavaPropertySite =
    observation.observedAnalyze(site) {
        val symbols = site.mainReference.resolveToSymbols()
        val property = symbols.singleOrNull() as? KaSyntheticJavaPropertySymbol
        when {
            property != null -> {
                val use = accessorUse(site)
                val accessors = use.roles.mapNotNull { accessor(property, it)?.name }
                // A role without an accessor leaves the site's target unproven.
                if (accessors.size == use.roles.size) JavaPropertySite.Accessed(use, accessors)
                else JavaPropertySite.Unresolved
            }
            // An import of overloads selects several declarations, none of which can be a Java property.
            symbols.isNotEmpty() && symbols.none { it is KaSyntheticJavaPropertySymbol } ->
                JavaPropertySite.NotJavaProperty
            else -> JavaPropertySite.Unresolved
        }
    }

/** The accessors that one Kotlin name calls through property syntax in the body of a callee subject. */
internal fun IntellijK2RelationProjection.propertyRoles(site: KtNameReferenceExpression): List<ConventionCallRole> =
    if (!site.canNameProperty()) emptyList()
    else
        when (val property = javaPropertySite(site)) {
            is JavaPropertySite.Accessed -> property.use.roles
            JavaPropertySite.NotJavaProperty ->
                when (resolvePropertyCall(site.mainReference)) {
                    ConventionCallTarget.NoCall -> emptyList()
                    ConventionCallTarget.Binary,
                    is ConventionCallTarget.Selected -> listOf(ConventionCallRole.KOTLIN_PROPERTY)
                }
            JavaPropertySite.Unresolved -> emptyList()
        }

internal fun IntellijK2RelationProjection.resolveJavaAccessor(
    reference: KtReference,
    role: ConventionCallRole,
): ConventionCallTarget =
    observation.observedAnalyze(reference.element) {
        when (val accessor = javaProperty(reference)?.let { accessor(it, role) }) {
            null -> ConventionCallTarget.Selected(IntellijK2ResolvedDeclaration.Unresolved)
            else -> selectedConvention(accessor, role, observation)
        }
    }

/** The declaration of the accessor that [role] selects at a Java property site, compiled or source alike. */
internal fun IntellijK2RelationProjection.javaAccessorDeclaration(
    reference: KtReference,
    role: ConventionCallRole,
): IntellijK2ResolvedDeclaration =
    observation.observedAnalyze(reference.element) {
        when (val accessor = javaProperty(reference)?.let { accessor(it, role) }) {
            null -> IntellijK2ResolvedDeclaration.Unresolved
            else -> resolvedSymbolDeclaration(accessor, observation)
        }
    }

/**
 * The property names through which Kotlin can call [subject]. The compiler's naming rule supplies them for a Java
 * instance accessor and for a Kotlin function that overrides one; every other declaration has none.
 */
internal fun IntellijK2RelationProjection.javaPropertyNames(subject: PsiNamedElement): List<Name> {
    val names = subject.accessorPropertyNames()
    // Kotlin keeps the Java property for a function that overrides one of its accessors.
    return if (subject is KtNamedFunction && names.isNotEmpty() && !overridesJava(subject)) emptyList() else names
}

/** The property names that the compiler's naming rule derives from an accessor's name, before K2 confirms it. */
internal fun PsiNamedElement.accessorPropertyNames(): List<Name> =
    when (this) {
        is PsiMethod ->
            if (isConstructor || hasModifierProperty(PsiModifier.STATIC)) emptyList()
            else componentPropertyNames() + accessorPropertyNames(name, parameterList.parametersCount)
        is PsiRecordComponent -> calledJavaMethod()?.accessorPropertyNames().orEmpty()
        is KtNamedFunction -> accessorPropertyNames(name.orEmpty(), valueParameters.size)
        else -> emptyList()
    }

/** Kotlin reads a record component as a property with the name of the component, and the accessor supplies it. */
private fun PsiMethod.componentPropertyNames(): List<Name> =
    listOfNotNull(accessedComponent()?.name?.takeIf(Name::isValidIdentifier)?.let(Name::identifier))

private fun accessorPropertyNames(method: String, parameters: Int): List<Name> =
    when {
        !Name.isValidIdentifier(method) -> emptyList()
        parameters == 0 -> listOfNotNull(propertyNameByGetMethodName(Name.identifier(method)))
        parameters == 1 -> propertyNamesBySetMethodName(Name.identifier(method))
        else -> emptyList()
    }

private fun IntellijK2RelationProjection.overridesJava(function: KtNamedFunction): Boolean =
    function.hasModifier(KtTokens.OVERRIDE_KEYWORD) &&
        observation.observedAnalyze(function) {
            (function.symbol as? KaNamedFunctionSymbol)?.allOverriddenSymbols.orEmpty().any {
                it.origin == KaSymbolOrigin.JAVA_SOURCE || it.origin == KaSymbolOrigin.JAVA_LIBRARY
            }
        }

/** Syntax excludes names that another callee item owns and names that cannot read or write a property. */
internal fun KtNameReferenceExpression.canNameProperty(): Boolean =
    canUsePropertySyntax() &&
        when (val owner = parent) {
            is KtCallElement -> owner.calleeExpression !== this
            is KtCallableReferenceExpression -> owner.callableReference !== this
            else -> true
        }

/**
 * Syntax excludes only names that can never denote a value: type names, argument names, and operator tokens. The callee
 * of a call and a property reference can name a Java property, whose getter supplies the invoked or referenced value.
 */
internal fun KtNameReferenceExpression.canUsePropertySyntax(): Boolean =
    getReferencedNameElementType() == KtTokens.IDENTIFIER &&
        when (parent) {
            is KtUserType,
            is KtValueArgumentName -> false
            else -> true
        }

private fun KaSession.javaProperty(reference: KtReference): KaSyntheticJavaPropertySymbol? =
    reference.resolveToSymbol() as? KaSyntheticJavaPropertySymbol

/** The accessors of [property] that the use at [site] runs. */
internal fun KaSession.calledAccessors(
    property: KaSyntheticJavaPropertySymbol,
    site: KtNameReferenceExpression,
): List<KaNamedFunctionSymbol> = accessorUse(site).roles.mapNotNull { accessor(property, it) }

private fun accessor(property: KaSyntheticJavaPropertySymbol, role: ConventionCallRole): KaNamedFunctionSymbol? =
    if (role == ConventionCallRole.JAVA_SETTER) property.javaSetterSymbol else property.javaGetterSymbol

private fun KtNameReferenceExpression.accessedExpression(): KtExpression {
    val selected: KtExpression = getQualifiedExpressionForSelectorOrThis()
    return generateSequence(selected) { it.parent as? KtParenthesizedExpression }.last()
}

/** The accessors that a read, an assignment or a compound assignment of the property at [site] runs. */
internal fun KaSession.accessorUse(site: KtNameReferenceExpression): JavaAccessorUse {
    val accessed = site.accessedExpression()
    val operation = accessed.parent
    return when {
        operation is KtBinaryExpression && operation.left === accessed && operation.operationToken == KtTokens.EQ ->
            JavaAccessorUse.SETTER
        writesBack(operation as? KtExpression, accessed) -> JavaAccessorUse.GETTER_AND_SETTER
        else -> JavaAccessorUse.GETTER
    }
}

/** An assignment operator such as `plusAssign` changes the value in place, so only K2 proves that a setter runs. */
private fun KaSession.writesBack(operation: KtExpression?, accessed: KtExpression): Boolean =
    when (operation) {
        is KtBinaryExpression -> operation.left === accessed
        is KtUnaryExpression -> operation.baseExpression === accessed
        else -> false
    } && operation?.resolveToCall()?.successfulCallOrNull<KaCompoundVariableAccessCall>() != null
