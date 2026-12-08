package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationCompilerRejection
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import java.util.concurrent.ConcurrentHashMap

/**
 * Relation scopes compiled under one read authority and project model. Each relation read of a reference search compiles
 * its search and subject scopes; equal inputs under the same authority need only the first compilation.
 */
internal sealed interface IntellijRelationScopeReuse<Scope> {
    fun compiled(
        request: RelationRequest,
        selected: SymbolSearchScope,
        constraints: SymbolDiscoveryConstraints,
        compile: () -> Refinement<Scope, RelationCompilerRejection>,
    ): Refinement<Scope, RelationCompilerRejection>

    class Disabled<Scope> : IntellijRelationScopeReuse<Scope> {
        override fun compiled(
            request: RelationRequest,
            selected: SymbolSearchScope,
            constraints: SymbolDiscoveryConstraints,
            compile: () -> Refinement<Scope, RelationCompilerRejection>,
        ): Refinement<Scope, RelationCompilerRejection> = compile()
    }

    /**
     * Owned by one port, whose authority and project model never change. [rebind] gives a retained scope to a later
     * request with the same authority. A rejection is never retained.
     */
    class Retained<Scope>(
        private val observation: IntellijReadObservation,
        private val rebind: (Scope, RelationRequest) -> Scope,
    ) : IntellijRelationScopeReuse<Scope> {
        private data class Key(
            val authority: SemanticReadAuthority,
            val selected: SymbolSearchScope,
            val constraints: SymbolDiscoveryConstraints,
        )

        private val scopes = ConcurrentHashMap<Key, Scope & Any>()

        override fun compiled(
            request: RelationRequest,
            selected: SymbolSearchScope,
            constraints: SymbolDiscoveryConstraints,
            compile: () -> Refinement<Scope, RelationCompilerRejection>,
        ): Refinement<Scope, RelationCompilerRejection> {
            val key = Key(request.subject.lease, selected, constraints)
            val retained = scopes[key]
            if (retained != null) {
                observation.count(IntellijReadCounter.RELATION_SCOPES_REUSED)
                return Refinement.Refined(rebind(retained, request))
            }
            val result = compile()
            if (result is Refinement.Refined) result.value?.let { scopes.putIfAbsent(key, it) }
            return result
        }
    }
}
