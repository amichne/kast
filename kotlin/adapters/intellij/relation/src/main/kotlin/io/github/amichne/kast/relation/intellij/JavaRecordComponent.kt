package io.github.amichne.kast.relation.intellij

import com.intellij.ide.highlighter.JavaFileType
import com.intellij.openapi.fileTypes.FileType
import com.intellij.psi.PsiDeconstructionList
import com.intellij.psi.PsiDeconstructionPattern
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiPattern
import com.intellij.psi.PsiRecordComponent
import com.intellij.psi.PsiReference
import com.intellij.psi.SyntheticElement
import com.intellij.psi.impl.light.LightRecordCanonicalConstructor
import com.intellij.psi.impl.light.LightRecordMember
import com.intellij.psi.util.JavaPsiRecordUtil
import com.intellij.psi.util.PsiUtil

/**
 * The method through which source calls this declaration: a Java method itself, or the accessor of a record component.
 * A record has an accessor for each component, whether it writes the accessor or not.
 */
internal fun PsiNamedElement.calledJavaMethod(): PsiMethod? =
    when (this) {
        is PsiMethod -> this
        is PsiRecordComponent -> JavaPsiRecordUtil.getAccessorForRecordComponent(this)
        else -> null
    }

/**
 * The accessor of this component, when a search for the component does not find each call of it. That is so for an
 * accessor that the record writes, and for a record that only its package sees: the search then reads the directories
 * of the package, and [KotlinPackageUseScope] adds Kotlin files to a search for the accessor alone.
 */
internal fun PsiRecordComponent.accessorSearchedApart(): PsiMethod? =
    JavaPsiRecordUtil.getAccessorForRecordComponent(this)?.takeIf { it !is SyntheticElement || isSeenThroughPackage() }

/** The component that this declaration is, or whose value this accessor returns. */
internal fun PsiNamedElement.accessedComponent(): PsiRecordComponent? =
    when (this) {
        is PsiRecordComponent -> this
        is PsiMethod -> JavaPsiRecordUtil.getRecordComponentForAccessor(this)
        else -> null
    }

/**
 * The source that states this declaration. A record that does not write an accessor or its canonical constructor has a
 * light one, which the record component or the record header states.
 */
internal fun PsiElement.statedInSource(): PsiElement =
    when (this) {
        is LightRecordMember -> recordComponent
        is LightRecordCanonicalConstructor -> containingClass ?: this
        else -> this
    }

/** The place of this component in the record header, from zero. */
internal fun PsiRecordComponent.position(): Int = containingClass?.recordComponents?.indexOf(this) ?: -1

/** The record pattern that holds this one, as `Point(...)` holds `int x`. */
internal fun PsiPattern.deconstruction(): PsiDeconstructionPattern? =
    (parent as? PsiDeconstructionList)?.parent as? PsiDeconstructionPattern

/** The place of this pattern in the record pattern that holds it, from zero. */
internal fun PsiPattern.deconstructedPosition(): Int =
    (parent as? PsiDeconstructionList)?.deconstructionComponents?.indexOf(this) ?: -1

/** Java calls the accessor of a component before it matches the pattern for it, also when that pattern is `_`. */
internal fun PsiPattern.readsComponent(): Boolean = deconstruction() != null

/** The component whose accessor a record pattern calls to match this pattern. Null when the record does not resolve. */
internal fun PsiPattern.matchedComponent(): PsiRecordComponent? =
    PsiUtil.resolveClassInType(deconstruction()?.typeElement?.type)
        ?.recordComponents
        ?.getOrNull(deconstructedPosition())

/**
 * `case Point(int a, int b)` calls the accessor of each component. The pattern names the [record], and the place of a
 * pattern in it selects the component at [position].
 */
internal data class RecordPattern(val record: String, val position: Int) : ConventionSiteSyntax {
    override val spellings = listOf(record)
    override val fileType: FileType
        get() = JavaFileType.INSTANCE

    override fun admits(element: PsiElement): Boolean =
        element is PsiPattern &&
            element.readsComponent() &&
            element.deconstructedPosition() == position &&
            element.deconstruction()?.typeElement?.innermostComponentReferenceElement?.referenceName == record

    override fun references(element: PsiElement): List<PsiReference> = element.javaImplicitCalls()
}
