package io.github.amichne.kast.symbol.intellij

import com.intellij.ide.highlighter.JavaClassFileType
import com.intellij.ide.highlighter.JavaFileType
import com.intellij.navigation.NavigationItem
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiEnumConstant
import com.intellij.psi.PsiField
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiRecordComponent
import com.intellij.psi.impl.java.stubs.index.JavaStubIndexKeys
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.stubs.StubIndex
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryMatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryRequest
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryTarget
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.accessorsNamedAsProperty

/** Both exact-name routes feed source declarations into the same bounded admission and compiler projection. */
internal fun collectExactJavaDeclarations(
    project: Project,
    request: SymbolDiscoveryRequest,
    scope: GlobalSearchScope,
    accept: (NavigationItem) -> Boolean,
): Boolean {
    val target = request.target
    if (target !is SymbolDiscoveryTarget.Name || target.match != SymbolDiscoveryMatch.EXACT_NAME) return true
    val name = target.pattern.value
    val kinds = request.requestedDeclarationKinds()
    val javaScope = javaSelectionScope(request, scope)
    fun admit(member: PsiMember): Boolean {
        val membership = request.constraints.packageName.admitPackage(member::indexedPackage)
        return membership == IntellijDiscoveryItemAdmission.FILTERED || accept(member)
    }
    val index = StubIndex.getInstance()
    return kinds.select(CompilerSymbolKind.CLASSLIKE) {
        index.processElements(
            JavaStubIndexKeys.CLASS_SHORT_NAMES,
            name,
            project,
            javaScope,
            PsiClass::class.java,
            ::admit,
        )
    } &&
        kinds.select(CompilerSymbolKind.FUNCTION) {
            index.processElements(JavaStubIndexKeys.METHODS, name, project, javaScope, PsiMethod::class.java) {
                it.isConstructor || admit(it)
            }
        } &&
        kinds.select(CompilerSymbolKind.PROPERTY) {
            index.processElements(
                JavaStubIndexKeys.RECORD_COMPONENTS,
                name,
                project,
                javaScope,
                PsiRecordComponent::class.java,
                ::admit,
            )
        } &&
        // PROPERTY selects a plain field and ENUM_ENTRY an enum constant; another family's field is skipped.
        index.processElements(JavaStubIndexKeys.FIELDS, name, project, javaScope, PsiField::class.java) {
            it.selectionFamily() !in kinds || it.holdsRecordComponent() || admit(it)
        }
}

/** A family that the request does not select reads no index, so it does not stop the search. */
private fun Set<CompilerSymbolKind>.select(kind: CompilerSymbolKind, read: () -> Boolean): Boolean =
    kind !in this || read()

/** A library search also selects compiled Java declarations by their own name. */
private fun javaSelectionScope(request: SymbolDiscoveryRequest, scope: GlobalSearchScope): GlobalSearchScope =
    if (request.scope.scope.libraryPolicy() == SymbolLibraryPolicy.INCLUDE)
        GlobalSearchScope.getScopeRestrictedByFileTypes(scope, JavaFileType.INSTANCE, JavaClassFileType.INSTANCE)
    else GlobalSearchScope.getScopeRestrictedByFileTypes(scope, JavaFileType.INSTANCE)

/** Kotlin reads a Java field as a property and an enum constant as an enum entry. */
private fun PsiField.selectionFamily(): CompilerSymbolKind =
    if (this is PsiEnumConstant) CompilerSymbolKind.ENUM_ENTRY else CompilerSymbolKind.PROPERTY

/**
 * Kotlin source writes the property name for a Java accessor, and no declaration has that name. A compiled accessor
 * that Kotlin reads as the requested name therefore leaves a library search incomplete rather than empty. Kotlin class
 * files have no Java stubs, so this index never reports a Kotlin declaration.
 */
internal fun hasUnselectableJavaDeclaration(
    project: Project,
    scope: CompiledIntellijSearchScope,
    request: SymbolDiscoveryRequest,
): Boolean {
    if (scope.scope.libraryPolicy() != SymbolLibraryPolicy.INCLUDE) return false
    val name = (request.target as? SymbolDiscoveryTarget.Name)?.pattern?.value ?: return false
    val compiled = GlobalSearchScope.getScopeRestrictedByFileTypes(scope.nativeScope, JavaClassFileType.INSTANCE)
    // Processing stops at the first declaration that the package constraint does not exclude.
    fun excluded(member: PsiMember): Boolean =
        request.constraints.packageName.admitPackage(member::indexedPackage) == IntellijDiscoveryItemAdmission.FILTERED
    val index = StubIndex.getInstance()
    return accessorsNamedAsProperty(name).any { accessor ->
        !index.processElements(
            JavaStubIndexKeys.METHODS,
            accessor,
            project,
            compiled,
            PsiMethod::class.java,
            ::excluded,
        )
    }
}

/** The outer class stub supplies its package without a package PSI read inside an index callback. */
private fun PsiMember.indexedPackage(): IntellijPackageEvidence {
    val owner = if (this is PsiClass) this else containingClass
    val qualified = generateSequence(owner) { it.containingClass }.lastOrNull()?.qualifiedName
    return if (qualified == null) IntellijPackageEvidence.Unavailable
    else IntellijPackageEvidence.Known(qualified.substringBeforeLast('.', ""))
}
