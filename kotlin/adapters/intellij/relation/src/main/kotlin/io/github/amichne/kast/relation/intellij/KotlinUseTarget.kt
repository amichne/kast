@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.analysis.api.KaIdeApi::class,
)

package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.project.Project
import com.intellij.psi.CommonClassNames
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiField
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiRecordComponent
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.InheritanceUtil
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.isBinaryDeclaration
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaAnonymousFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaLocalVariableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.asJava.toLightClass
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelFunctionFqnNameIndex
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtOperationReferenceExpression
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtPostfixExpression
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtScript
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtValueArgumentName
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.parents

/**
 * How Kotlin source can use one declaration by its name, and which of those names stay open when K2 cannot type the
 * value that supplies the name.
 */
internal sealed interface KotlinUseTarget {
    /** No Kotlin name of this declaration depends on a receiver or on an argument. */
    data object None : KotlinUseTarget

    /** [name] can stand for [declaration] at a site of [form]. */
    class Named(val declaration: PsiNamedElement, val name: Name, private val form: KotlinUseForm) : KotlinUseTarget {
        val project: Project
            get() = declaration.project

        val isCompiled = declaration.isBinaryDeclaration()
        private val unreadLibrary =
            if (isCompiled && form is KotlinUseForm.Call) KotlinUnreadLibrary(form.owner, name) else null

        /** Syntax alone, so that the word index gives few candidates to K2. */
        fun canBeNamedAt(site: KtSimpleNameExpression): Boolean =
            when {
                site.parent is KtValueArgumentName -> declaration is KtParameter && site.namesArgumentOf(declaration)
                site.isImported() -> isCompiled && form is KotlinUseForm.Call && isRenamedBy(site, form)
                else ->
                    when (form) {
                        is KotlinUseForm.Call ->
                            site.argumentCount().let { it == null || form.takes(it) } && site.calls()
                        is KotlinUseForm.Value ->
                            (form.hasReceiver || isCompiled) &&
                                site is KtNameReferenceExpression &&
                                site.canUsePropertySyntax()
                    }
            }

        /**
         * The calls after `import kotlin.io.println as show` do not contain the name, so the import stands for them.
         * Only a member can have another owner there, as in `import acme.Server.serve as work` for a function of a
         * superclass.
         */
        private fun isRenamedBy(site: KtSimpleNameExpression, form: KotlinUseForm.Call): Boolean {
            val directive = site.getStrictParentOfType<KtImportDirective>()
            val isTopLevel = declaration is KtNamedFunction && declaration.isTopLevel
            return directive?.alias != null && (!isTopLevel || directive.importedFqName == form.owner.child(name))
        }

        /**
         * Whether K2 leaves open that [site] names this declaration: its receiver has no type, the name does not
         * resolve where a receiver can be implicit, or an argument without a type decides between overloads. A name
         * that does not resolve can always be a compiled declaration, because its module can lack a readable copy of
         * the library. [KotlinUnreadLibrary] decides when a name that resolves can be one too.
         */
        fun isOpenAt(site: KtSimpleNameExpression, observation: IntellijReadObservation): Boolean =
            site.getReferencedNameAsName() == name &&
                canBeNamedAt(site) &&
                observation.observedAnalyze(site) { isOpen(site) }

        private fun KaSession.isOpen(site: KtSimpleNameExpression): Boolean {
            val receiver = site.explicitReceiver()
            return when {
                isCompiled && site.mainReference.resolveToSymbols().isEmpty() -> true
                site.parent is KtValueArgumentName -> site.mainReference.resolveToSymbols().isEmpty()
                site.isImported() -> false
                unreadLibrary?.run { canWinAt(site, receiver) } == true -> true
                receiver != null -> form.hasReceiver && receiverChainHasError(receiver) || isOverloadOpen(site)
                form.hasReceiver && !site.canHaveImplicitReceiver(declaration) -> false
                else -> form.hasReceiver && isImplicitReceiverOpen(site) || isOverloadOpen(site)
            }
        }

        private fun KaSession.isOverloadOpen(site: KtSimpleNameExpression): Boolean {
            if (form !is KotlinUseForm.Call || !form.hasOverloads) return false
            if (site.valueArguments().none { it !is KtLambdaExpression && it.expressionType is KaErrorType })
                return false
            val selected = site.mainReference.resolveToSymbols()
            return selected.isEmpty() || selected.any { isDeclaredBeside(it) }
        }

        /** An overload is in the same class or package, in a supertype, or in a subtype. */
        private fun KaSession.isDeclaredBeside(selected: KaSymbol): Boolean {
            val callable = selected as? KaCallableSymbol
            if (callable == null) return false
            // A member of a local class or an anonymous object has no name that proves its class a different one.
            val id = callable.callableId ?: return callable.containingDeclaration is KaClassSymbol
            val form = form as? KotlinUseForm.Call
            if (form == null) return false
            val owner = id.classId?.asSingleFqName() ?: return id.packageName == form.owner
            if (owner == form.owner || owner in form.supertypes) return true
            val selectedOwner = selected.containingDeclaration as? KaClassSymbol
            if (selectedOwner == null) return false
            return selectedOwner.defaultType.allSupertypes.any {
                (it as? KaClassType)?.classId?.asSingleFqName() == form.owner
            }
        }
    }

    companion object {
        fun of(subject: PsiNamedElement): KotlinUseTarget {
            val name = subject.name?.takeIf(Name::isValidIdentifier)?.let(Name::identifier) ?: return None
            return when (val form = KotlinUseForm.of(subject)) {
                null -> None
                is KotlinUseForm -> Named(subject, name, form)
            }
        }
    }
}

/** The syntax that uses a declaration, and whether a receiver supplies it. */
internal sealed interface KotlinUseForm {
    val hasReceiver: Boolean

    /** A function, named by a call, an infix operator or a callable reference. */
    class Call(
        override val hasReceiver: Boolean,
        val owner: FqName,
        val supertypes: Set<FqName>,
        private val minimum: Int,
        private val maximum: Int,
        overloads: () -> Boolean,
    ) : KotlinUseForm {
        /** Read only for a call with an argument that has no type. */
        val hasOverloads: Boolean by lazy(overloads)

        fun takes(arguments: Int): Boolean = arguments in minimum..maximum
    }

    /** A property, a field, or an enum entry. */
    data class Value(override val hasReceiver: Boolean) : KotlinUseForm

    companion object {
        fun of(subject: PsiNamedElement): KotlinUseForm? =
            when (subject) {
                is KtNamedFunction -> if (subject.isLocal) null else subject.callForm()
                is KtProperty -> if (subject.isLocal) null else Value(subject.hasReceiver())
                is KtParameter -> Value(subject.hasValOrVar())
                is KtEnumEntry -> Value(hasReceiver = true)
                is PsiMethod -> if (subject.isConstructor) null else subject.callForm()
                is PsiField -> Value(!subject.hasModifierProperty(PsiModifier.STATIC))
                // Property syntax has its own search, as for each other Java accessor.
                is PsiRecordComponent -> subject.calledJavaMethod()?.callForm()
                else -> null
            }

        private fun KtNamedFunction.callForm(): Call {
            val container = containingClassOrObject
            val supertypes = container?.toLightClass().supertypeNames()
            // An override inherits default arguments without writing them.
            val inherits = hasModifier(KtTokens.OVERRIDE_KEYWORD)
            return Call(
                hasReceiver = hasReceiver(),
                owner = container?.fqName ?: containingKtFile.packageFqName,
                supertypes = supertypes,
                minimum = if (inherits) 0 else valueParameters.count { !it.isVarArg && !it.hasDefaultValue() },
                maximum = if (valueParameters.any { it.isVarArg }) Int.MAX_VALUE else valueParameters.size,
                overloads = { hasOverloads() },
            )
        }

        private fun PsiMethod.callForm(): Call {
            val count = parameterList.parametersCount
            return Call(
                hasReceiver = !hasModifierProperty(PsiModifier.STATIC),
                owner = FqName(containingClass?.qualifiedName.orEmpty()),
                supertypes = containingClass.supertypeNames(),
                minimum = if (isVarArgs) count - 1 else count,
                maximum = if (isVarArgs) Int.MAX_VALUE else count,
                overloads = { containingClass.hasOverloads(name) },
            )
        }

        /** A top-level overload can be in another file, and an inherited one in a supertype. */
        private fun KtNamedFunction.hasOverloads(): Boolean {
            val container = containingClassOrObject
            val qualified = fqName
            return when {
                container != null ->
                    container.declarations.count { it is KtNamedFunction && it.name == name } > 1 ||
                        container.toLightClass().hasOverloads(name.orEmpty())
                qualified == null -> false
                else -> {
                    val scope = GlobalSearchScope.allScope(project)
                    KotlinTopLevelFunctionFqnNameIndex[qualified.asString(), project, scope].size > 1
                }
            }
        }

        private fun PsiClass?.hasOverloads(name: String): Boolean =
            this != null &&
                findMethodsByName(name, true)
                    .map { method -> method.parameterList.parameters.map { it.type.canonicalText } }
                    .distinct()
                    .size > 1

        private fun PsiClass?.supertypeNames(): Set<FqName> =
            if (this == null) emptySet()
            else
                InheritanceUtil.getSuperClasses(this)
                    .mapNotNull(PsiClass::getQualifiedName)
                    .filter { it != CommonClassNames.JAVA_LANG_OBJECT }
                    .map(::FqName)
                    .toSet()

        private fun KtCallableDeclaration.hasReceiver(): Boolean =
            receiverTypeReference != null || containingClassOrObject != null
    }
}

/** `copy(label = x)` and `Target(label = x)` name a constructor parameter, and `f(label = x)` one of `f`. */
private fun KtSimpleNameExpression.namesArgumentOf(parameter: KtParameter): Boolean {
    val callee = (getStrictParentOfType<KtCallElement>()?.calleeExpression as? KtSimpleNameExpression)
    val owner = parameter.ownerFunction
    return when (callee?.getReferencedName()) {
        null -> false
        owner?.name -> true
        COPY -> owner is KtPrimaryConstructor && (owner.getContainingClassOrObject() as? KtClass)?.isData() == true
        else -> owner is KtPrimaryConstructor && callee.getReferencedName() == owner.getContainingClassOrObject().name
    }
}

private fun KtSimpleNameExpression.calls(): Boolean =
    this is KtOperationReferenceExpression && isInfixName() ||
        this is KtNameReferenceExpression &&
            ((parent as? KtCallExpression)?.calleeExpression === this ||
                (parent as? KtCallableReferenceExpression)?.callableReference === this)

internal fun KtSimpleNameExpression.isImported(): Boolean = getStrictParentOfType<KtImportDirective>() != null

/** Null for a callable reference, which writes no arguments. */
private fun KtSimpleNameExpression.argumentCount(): Int? =
    when (val owner = parent) {
        is KtCallExpression -> owner.valueArguments.size
        is KtBinaryExpression -> 1
        else -> null
    }

private fun KtSimpleNameExpression.valueArguments(): List<KtExpression> =
    when (val owner = parent) {
        is KtCallExpression -> owner.valueArguments.mapNotNull { it.getArgumentExpression() }
        is KtBinaryExpression -> listOfNotNull(owner.right)
        else -> emptyList()
    }

private fun KtSimpleNameExpression.explicitReceiver(): KtExpression? {
    val used = (parent as? KtCallExpression)?.takeIf { it.calleeExpression === this } ?: this
    return when (val owner = used.parent) {
        is KtQualifiedExpression -> owner.receiverExpression.takeIf { owner.selectorExpression === used }
        is KtCallableReferenceExpression -> owner.receiverExpression.takeIf { owner.callableReference === this }
        is KtBinaryExpression -> owner.left.takeIf { owner.operationReference === this }
        else -> null
    }
}

/**
 * Whether an unqualified name here can be the member [declaration]: a class, a lambda or a receiver type around it can
 * supply the receiver, an import can name a member of an object, and the expected type can supply an enum entry.
 */
private fun KtSimpleNameExpression.canHaveImplicitReceiver(declaration: PsiNamedElement): Boolean =
    declaration is KtEnumEntry ||
        containingKtFile.importDirectives.any { it.importedName == getReferencedNameAsName() } ||
        parents.any { around ->
            around is KtClassOrObject ||
                around is KtFunctionLiteral ||
                around is KtScript ||
                around is KtCallableDeclaration &&
                    (around.receiverTypeReference != null || around.contextReceivers.isNotEmpty())
        }

/**
 * An unqualified name can come from a lambda receiver without a type, as in `missing().apply { flag = true }`. A local
 * variable or a parameter hides each receiver.
 */
private fun KaSession.isImplicitReceiverOpen(site: KtSimpleNameExpression): Boolean {
    val symbols = site.mainReference.resolveToSymbols()
    if (symbols.isEmpty()) return true
    if (symbols.any { it is KaLocalVariableSymbol || it is KaValueParameterSymbol }) return false
    return site.parents.filterIsInstance<KtFunctionLiteral>().any { literal ->
        (literal.symbol as? KaAnonymousFunctionSymbol)?.receiverParameter?.returnType is KaErrorType
    }
}

/**
 * An erroneous receiver can make K2 recover an intermediate call with an unrelated return type. In
 * `box.get().isAlive()`, for example, a missing type for `box` can leave `get()` with a non-error type. Only follow
 * receivers, never arguments or other expressions in the file.
 */
internal fun KaSession.receiverChainHasError(receiver: KtExpression): Boolean =
    generateSequence(receiver) { current ->
            when (current) {
                is KtQualifiedExpression -> current.receiverExpression
                is KtParenthesizedExpression -> current.expression
                is KtPostfixExpression ->
                    if (current.operationToken == KtTokens.EXCLEXCL) current.baseExpression else null
                else -> null
            }
        }
        .any { it.expressionType is KaErrorType }

private const val COPY = "copy"
