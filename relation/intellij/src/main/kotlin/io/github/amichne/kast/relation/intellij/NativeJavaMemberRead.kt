@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiClass
import com.intellij.psi.PsiCompiledElement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiParenthesizedExpression
import com.intellij.psi.PsiReferenceExpression
import com.intellij.psi.PsiReturnStatement
import com.intellij.psi.PsiThisExpression
import com.intellij.psi.PsiTypes
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.JavaAccessorBody
import io.github.amichne.kast.relation.contract.JavaDispatch
import io.github.amichne.kast.relation.contract.JavaFieldMutability
import io.github.amichne.kast.relation.contract.JavaMemberAccess
import io.github.amichne.kast.relation.contract.JavaMemberReadDecision
import io.github.amichne.kast.relation.contract.ValueField
import io.github.amichne.kast.relation.contract.ValueFlowRequest
import io.github.amichne.kast.relation.contract.ValueFlowSemantics
import io.github.amichne.kast.relation.contract.ValueFlowUnsupportedCause
import io.github.amichne.kast.relation.contract.ValueReceiverKind
import io.github.amichne.kast.relation.contract.readDecision
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaJavaFieldSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtUnaryExpression

/** How a qualified selector on the traced value continues when K2 resolves it to a Java member. */
internal sealed interface NativeJavaMemberRead {
    /** K2 resolved the selector to no Java member that this reader owns; the Kotlin readers decide. */
    data object NotJava : NativeJavaMemberRead

    /** The selector reads a field of the traced value, directly or through an accessor that returns it. */
    data class Field(val read: Refinement<NativeValueFieldRead, ValueFlowUnsupportedCause>) : NativeJavaMemberRead

    /** The selector is a resolved Java member that the flow cannot follow, for this reason. */
    data class Stopped(val cause: ValueFlowUnsupportedCause) : NativeJavaMemberRead
}

/**
 * A Kotlin property access such as `value.name` resolves through K2 to the Java getter `getName()`, and a read of a
 * Java field to that field. Both are calls or reads that K2 resolved, so neither becomes an unresolved reference.
 */
internal fun nativeJavaMemberRead(
    request: ValueFlowRequest,
    expression: KtExpression,
    qualified: KtQualifiedExpression,
    scope: CompiledRelationScope,
    projection: IntellijK2RelationProjection,
): NativeJavaMemberRead {
    if (qualified.receiverExpression !== expression) return NativeJavaMemberRead.NotJava
    val selector = qualified.selectorExpression ?: return NativeJavaMemberRead.NotJava
    val member =
        projection.observation.observedAnalyze(selector) { javaMember(selector, expression) }
            ?: return NativeJavaMemberRead.NotJava
    val access =
        when (member) {
            is NativeJavaMember.Field -> member.access()
            is NativeJavaMember.Method -> member.access()
            NativeJavaMember.KotlinAccessor ->
                return NativeJavaMemberRead.Stopped(ValueFlowUnsupportedCause.UNSUPPORTED_PROPERTY)
        }
    return when (val decision = access.readDecision(request.semantics)) {
        is JavaMemberReadDecision.Stop -> NativeJavaMemberRead.Stopped(decision.cause)
        JavaMemberReadDecision.ReadField -> {
            val field =
                member.readField() ?: return NativeJavaMemberRead.Stopped(ValueFlowUnsupportedCause.UNMODELED_CALL)
            NativeJavaMemberRead.Field(readJavaField(request, qualified, field, scope, projection))
        }
    }
}

private sealed interface NativeJavaMember {
    data class Field(val field: PsiField) : NativeJavaMember

    /** [direct] records that the receiver's static class is final, so no override can run. */
    data class Method(val method: PsiMethod, val writes: Boolean, val direct: Boolean) : NativeJavaMember

    /** Java property syntax that K2 resolved to a Kotlin accessor. */
    data object KotlinAccessor : NativeJavaMember
}

private fun KaSession.javaMember(selector: KtExpression, receiver: KtExpression): NativeJavaMember? =
    when (selector) {
        is KtCallElement -> javaCall(selector, receiver)
        is KtNameReferenceExpression ->
            when (val symbol = selector.mainReference.resolveToSymbol()) {
                is KaSyntheticJavaPropertySymbol -> {
                    val getter = symbol.javaGetterSymbol.psi
                    if (getter is PsiMethod)
                        NativeJavaMember.Method(getter, selector.isWritten(), hasFinalStaticClass(receiver))
                    else NativeJavaMember.KotlinAccessor
                }
                is KaJavaFieldSymbol -> (symbol.psi as? PsiField)?.let { NativeJavaMember.Field(it) }
                else -> null
            }
        else -> null
    }

private fun KaSession.javaCall(call: KtCallElement, receiver: KtExpression): NativeJavaMember? {
    val resolved = call.resolveCall() ?: return null
    val method = (resolved.signature.symbol as? KaNamedFunctionSymbol)?.psi as? PsiMethod ?: return null
    // A compiled method called by name keeps the existing external and reviewed library readers.
    if (method is PsiCompiledElement) return null
    if (
        nativeExplicitReceiverKind(receiver, resolved.extensionReceiver, resolved.dispatchReceiver) !=
            ValueReceiverKind.DISPATCH
    )
        return null
    return NativeJavaMember.Method(method, writes = false, direct = hasFinalStaticClass(receiver))
}

/** A final static receiver class selects the resolved body, as the Kotlin body selection does. */
private fun KaSession.hasFinalStaticClass(expression: KtExpression): Boolean =
    ((expression.expressionType as? KaClassType)?.symbol as? KaClassSymbol)?.modality == KaSymbolModality.FINAL

private fun KtNameReferenceExpression.isWritten(): Boolean {
    val accessed = generateSequence(parent as KtExpression) { it.parent as? KtParenthesizedExpression }.last()
    return when (val operation = accessed.parent) {
        is KtBinaryExpression -> operation.left === accessed && operation.operationToken in KtTokens.ALL_ASSIGNMENTS
        is KtUnaryExpression ->
            operation.baseExpression === accessed &&
                (operation.operationToken == KtTokens.PLUSPLUS || operation.operationToken == KtTokens.MINUSMINUS)
        else -> false
    }
}

private fun NativeJavaMember.Field.access(): JavaMemberAccess =
    if (field is PsiCompiledElement) JavaMemberAccess.Compiled else JavaMemberAccess.Field(field.mutability())

private fun NativeJavaMember.Method.access(): JavaMemberAccess {
    if (method is PsiCompiledElement || method.body == null) return JavaMemberAccess.Compiled
    if (writes || !method.isAccessorShaped()) return JavaMemberAccess.Method
    val dispatch = if (direct || method.cannotBeOverridden()) JavaDispatch.DIRECT else JavaDispatch.OVERRIDABLE
    return JavaMemberAccess.Accessor(method.accessorBody(), dispatch)
}

private fun NativeJavaMember.readField(): PsiField? =
    when (this) {
        is NativeJavaMember.Field -> field
        is NativeJavaMember.Method -> method.returnedField()
        NativeJavaMember.KotlinAccessor -> null
    }

private fun PsiField.mutability(): JavaFieldMutability =
    if (hasModifierProperty(PsiModifier.FINAL)) JavaFieldMutability.FINAL else JavaFieldMutability.REASSIGNABLE

private fun PsiMethod.isAccessorShaped(): Boolean =
    !isConstructor &&
        !hasModifierProperty(PsiModifier.STATIC) &&
        parameterList.parametersCount == 0 &&
        returnType.let { it != null && it != PsiTypes.voidType() }

private fun PsiMethod.cannotBeOverridden(): Boolean =
    hasModifierProperty(PsiModifier.FINAL) ||
        hasModifierProperty(PsiModifier.PRIVATE) ||
        containingClass.let { it != null && it.isFinalClass() }

private fun PsiClass.isFinalClass(): Boolean = hasModifierProperty(PsiModifier.FINAL) || isRecord

private fun PsiMethod.accessorBody(): JavaAccessorBody {
    val field = returnedField() ?: return JavaAccessorBody.OTHER
    return when (field.mutability()) {
        JavaFieldMutability.FINAL -> JavaAccessorBody.FINAL_FIELD_RETURN
        JavaFieldMutability.REASSIGNABLE -> JavaAccessorBody.REASSIGNABLE_FIELD_RETURN
    }
}

/** The instance field of this method's own class that its only statement returns unchanged, if any. */
private fun PsiMethod.returnedField(): PsiField? {
    val returned = (body?.statements?.singleOrNull() as? PsiReturnStatement)?.returnValue ?: return null
    var value = returned
    while (value is PsiParenthesizedExpression) value = value.expression ?: return null
    val reference = value as? PsiReferenceExpression ?: return null
    val qualifier = reference.qualifierExpression
    if (qualifier != null && (qualifier !is PsiThisExpression || qualifier.qualifier != null)) return null
    val field = reference.resolve() as? PsiField ?: return null
    if (field.hasModifierProperty(PsiModifier.STATIC) || field.containingClass != containingClass) return null
    return field.takeIf { it.type == returnType }
}

private fun readJavaField(
    request: ValueFlowRequest,
    qualified: KtQualifiedExpression,
    field: PsiField,
    scope: CompiledRelationScope,
    projection: IntellijK2RelationProjection,
): Refinement<NativeValueFieldRead, ValueFlowUnsupportedCause> {
    val endpoint =
        when (
            val admitted =
                nativeValueCallableEndpoint(
                    declaration = field,
                    enclosing = request.source.enclosing,
                    scope = scope,
                    projection = projection,
                    semantics = ValueFlowSemantics.KOTLIN_JAVA_FORWARD_V2,
                )
        ) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> return admitted
        }
    val value =
        when (val admitted = ValueField.fromCompiler(endpoint)) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> return Refinement.Rejected(ValueFlowUnsupportedCause.UNSUPPORTED_PROPERTY)
        }
    return sourceQualifiedFieldTarget(request.source, qualified, value, projection)
}
