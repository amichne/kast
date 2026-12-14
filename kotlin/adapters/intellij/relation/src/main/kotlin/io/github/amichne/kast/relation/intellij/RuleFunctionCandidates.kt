package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.psi.search.ProjectScope
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelFunctionFqnNameIndex
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtNamedFunction

/**
 * The cheap syntactic shape a rule's callable must have: its value-parameter count and whether it declares an extension
 * receiver. Binding and grounding test it before retention, so a function of another shape never uses capacity.
 */
internal data class RuleCandidateShape(val arity: Int, val extension: Boolean) {
    companion object {
        fun of(function: KtNamedFunction) =
            RuleCandidateShape(function.valueParameters.size, function.receiverTypeReference != null)
    }
}

/** Binding and grounding apply the same cheap shape test before retention. K2 runs outside the index callback. */
internal class RuleFunctionCandidates
private constructor(
    val declarations: List<KtNamedFunction>,
    val termination: ProviderTermination,
) {
    companion object {
        const val LIMIT = 64

        fun topLevel(project: Project, fqName: String, shape: RuleCandidateShape, capacity: Int = LIMIT) =
            collect(shape, capacity) { accept ->
                KotlinTopLevelFunctionFqnNameIndex.processElements(
                    fqName,
                    project,
                    ProjectScope.getAllScope(project),
                ) { declaration ->
                    accept(declaration)
                }
            }

        fun members(owner: KtClassOrObject, name: String, shape: RuleCandidateShape) =
            collect(shape, LIMIT) { accept ->
                owner.declarations
                    .asSequence()
                    .filterIsInstance<KtNamedFunction>()
                    .filter { it.name == name }
                    .all(accept)
            }

        private fun collect(
            shape: RuleCandidateShape,
            capacity: Int,
            enumerate: ((KtNamedFunction) -> Boolean) -> Boolean,
        ): RuleFunctionCandidates {
            val declarations = mutableListOf<KtNamedFunction>()
            val exhausted = enumerate { declaration ->
                ProgressManager.checkCanceled()
                if (RuleCandidateShape.of(declaration) != shape) true
                else {
                    // Only the binder can use the stopping declaration, and only as a second witness to ambiguity.
                    declarations += declaration
                    declarations.size <= capacity
                }
            }
            return RuleFunctionCandidates(
                declarations,
                if (exhausted) ProviderTermination.TERMINAL else ProviderTermination.HALTED,
            )
        }
    }
}
