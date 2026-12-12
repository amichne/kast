package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.psi.search.ProjectScope
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelFunctionFqnNameIndex
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtNamedFunction

/** Binding and grounding apply the same cheap arity test before retention. K2 runs outside the index callback. */
internal class RuleFunctionCandidates
private constructor(
    val declarations: List<KtNamedFunction>,
    val termination: ProviderTermination,
) {
    companion object {
        const val LIMIT = 64

        fun topLevel(project: Project, fqName: String, arity: Int, capacity: Int = LIMIT) =
            collect(arity, capacity) { accept ->
                KotlinTopLevelFunctionFqnNameIndex.processElements(
                    fqName,
                    project,
                    ProjectScope.getAllScope(project),
                ) { declaration ->
                    accept(declaration)
                }
            }

        fun members(owner: KtClassOrObject, name: String, arity: Int) =
            collect(arity, LIMIT) { accept ->
                owner.declarations
                    .asSequence()
                    .filterIsInstance<KtNamedFunction>()
                    .filter { it.name == name }
                    .all(accept)
            }

        private fun collect(
            arity: Int,
            capacity: Int,
            enumerate: ((KtNamedFunction) -> Boolean) -> Boolean,
        ): RuleFunctionCandidates {
            val declarations = mutableListOf<KtNamedFunction>()
            val exhausted = enumerate { declaration ->
                ProgressManager.checkCanceled()
                if (declaration.valueParameters.size != arity) true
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
