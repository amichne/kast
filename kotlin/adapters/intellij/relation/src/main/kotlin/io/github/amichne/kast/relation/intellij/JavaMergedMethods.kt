package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiMethod

/** The methods that a Java name selects beside the one that Java resolution gives. */
internal sealed interface JavaMergedMethods {
    /** Empty when the name selects one method. */
    data class Proven(val methods: List<PsiMethod>) : JavaMergedMethods

    /** No class is known for the value, so the name can select a method that nothing shows. */
    data object Unproven : JavaMergedMethods
}
