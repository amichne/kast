package io.github.amichne.kast.relation.intellij

import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.search.GlobalSearchScope
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaAnonymousFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolLocation
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelFunctionFqnNameIndex
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.parents

/**
 * A call of a compiled function [name] of [owner] can resolve although its module cannot read the library. K2 then
 * takes a function that it sees, such as an overload in a class of the workspace or `kotlin.io.println`. In a module
 * that reads each library, no class and no import is unread, so no call is open.
 */
internal class KotlinUnreadLibrary(private val owner: FqName, private val name: Name) {
    private val filesWithUnreadImport = hashMapOf<KtFile, Boolean>()

    /** Whether the function can win over the one that K2 selects at [site], which has the explicit [receiver]. */
    fun KaSession.canWinAt(site: KtSimpleNameExpression, receiver: KtExpression?): Boolean {
        val selected = site.mainReference.resolveToSymbols()
        return when {
            selected.any { it.isCopy() } -> false
            receiver != null && isUnread(receiver) -> true
            receiver != null && selected.all { it.isMember() } -> false
            hasUnreadReceiverAround(site) -> true
            // A member and a local function win over each import.
            selected.all { it.isMember() || it.location == KaSymbolLocation.LOCAL } -> false
            else -> hasUnreadImport(site.containingKtFile) || seesOwnerWithoutCopy(site)
        }
    }

    /** Another version of the library can supply the function, and a call of that copy is proven. */
    private fun KaSymbol.isCopy(): Boolean =
        (this as? KaCallableSymbol)?.callableId?.asSingleFqName() == owner.child(name)

    private fun KaSession.hasUnreadImport(file: KtFile): Boolean =
        filesWithUnreadImport.getOrPut(file) { file.importDirectives.any { isUnread(it) } }

    /**
     * The package of the function resolves when the workspace declares it too, so the import of its content is no proof
     * that the module reads the library.
     */
    private fun seesOwnerWithoutCopy(site: KtSimpleNameExpression): Boolean {
        val file = site.containingKtFile
        val sees =
            file.packageFqName == owner || file.importDirectives.any { it.isAllUnder && it.importedFqName == owner }
        return sees && !isReadIn(site.resolveScope, site)
    }

    private fun isReadIn(scope: GlobalSearchScope, site: KtSimpleNameExpression): Boolean =
        JavaPsiFacade.getInstance(site.project).findClass(owner.asString(), scope) != null ||
            KotlinTopLevelFunctionFqnNameIndex[owner.child(name).asString(), site.project, scope].isNotEmpty()
}

private fun KaSession.isUnread(directive: KtImportDirective): Boolean {
    val imported = directive.importedReference?.referencedName()
    return imported != null && imported.mainReference.resolveToSymbols().isEmpty()
}

/** The value or the class that supplies the name. */
private fun KaSession.isUnread(receiver: KtExpression): Boolean =
    receiver.expressionType?.let { isUnread(it) } == true ||
        receiver.referencedName()?.mainReference?.resolveToSymbols().orEmpty().any {
            it is KaClassSymbol && isUnread(it.defaultType)
        }

/** A type that does not resolve, or a type with such a supertype. Its members are not known. */
private fun KaSession.isUnread(type: KaType): Boolean {
    val lower = type.lowerBoundIfFlexible()
    return lower is KaErrorType || lower.allSupertypes.any { it is KaErrorType }
}

/** Whether an implicit receiver at [site] is unread: a class around it, an extension receiver or a lambda receiver. */
private fun KaSession.hasUnreadReceiverAround(site: KtSimpleNameExpression): Boolean =
    site.parents.any { around ->
        when (around) {
            is KtClassOrObject ->
                (listOf(around) + (around as? KtClass)?.companionObjects.orEmpty()).any { declared ->
                    declared.classSymbol?.let { isUnread(it.defaultType) } == true
                }
            is KtFunctionLiteral -> hasUnreadReceiver(around)
            is KtCallableDeclaration -> around.receiverTypeReference?.type?.let { isUnread(it) } == true
            else -> false
        }
    }

/** The function that takes a lambda gives it a receiver. When that function does not resolve, no receiver is known. */
private fun KaSession.hasUnreadReceiver(literal: KtFunctionLiteral): Boolean {
    val receiver = (literal.symbol as? KaAnonymousFunctionSymbol)?.receiverParameter?.returnType
    if (receiver != null) return isUnread(receiver)
    val call = literal.getStrictParentOfType<KtValueArgument>()?.getStrictParentOfType<KtCallElement>()
    val callee = call?.calleeExpression as? KtSimpleNameExpression
    return callee != null && callee.mainReference.resolveToSymbols().isEmpty()
}

private fun KtExpression.referencedName(): KtSimpleNameExpression? =
    when (this) {
        is KtQualifiedExpression -> selectorExpression as? KtSimpleNameExpression
        is KtSimpleNameExpression -> this
        else -> null
    }

/** A member of a class, which an explicit receiver supplies before each extension. */
private fun KaSymbol.isMember(): Boolean =
    this is KaCallableSymbol && location == KaSymbolLocation.CLASS && receiverParameter == null
