package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.relation.contract.RelationReadPosition
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.workspace.contract.UnreadableLibrary
import io.github.amichne.kast.workspace.intellij.read.UnreadableLibraries
import io.github.amichne.kast.workspace.intellij.read.isBinaryDeclaration

/**
 * The libraries through which a module of [searched] can use a compiled subject although no search finds the use. They
 * leave the read open, whatever form the use has. A continuation keeps the limitation of its first page, so only that
 * page looks.
 */
internal fun unreadableLibraries(
    request: RelationRequest,
    plan: IntellijRelationPlan,
    searched: CompiledRelationScope,
): List<UnreadableLibrary> =
    when (request.position) {
        is RelationReadPosition.Resume -> emptyList()
        RelationReadPosition.Start ->
            when (plan) {
                // The declaration itself holds each call and each super.
                is IntellijRelationPlan.Callees,
                is IntellijRelationPlan.Supers -> emptyList()
                is IntellijRelationPlan.Definitions,
                is IntellijRelationPlan.References ->
                    if (!plan.subject.isBinaryDeclaration()) emptyList()
                    else UnreadableLibraries.of(plan.subject.project, searched.searchedModules)
            }
    }
