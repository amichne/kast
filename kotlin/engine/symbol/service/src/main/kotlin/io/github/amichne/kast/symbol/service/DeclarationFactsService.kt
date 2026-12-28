package io.github.amichne.kast.symbol.service

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.DeclarationClassNamesCompilation
import io.github.amichne.kast.symbol.contract.DeclarationClassNamesRequest
import io.github.amichne.kast.symbol.contract.DeclarationClassNamesResult
import io.github.amichne.kast.symbol.contract.DeclarationFactsCompilation
import io.github.amichne.kast.symbol.contract.DeclarationFactsCompilerPort
import io.github.amichne.kast.symbol.contract.DeclarationFactsOperations
import io.github.amichne.kast.symbol.contract.DeclarationFactsResult
import io.github.amichne.kast.symbol.contract.ExactSymbolRequest
import io.github.amichne.kast.symbol.contract.SymbolExactCompilerRejection
import io.github.amichne.kast.symbol.contract.SymbolExactRejection
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import io.github.amichne.kast.workspace.contract.SemanticReadValidationPort

/** Admits a facts read only when its lease is current before and after the compiler work. */
class DeclarationFactsService(
    private val authorities: SemanticReadValidationPort,
    private val compiler: DeclarationFactsCompilerPort,
) : DeclarationFactsOperations {
    override suspend fun read(request: ExactSymbolRequest): DeclarationFactsResult =
        when (
            val facts =
                underCurrentLease(request.selector.lease) {
                    when (val compilation = compiler.read(request)) {
                        is DeclarationFactsCompilation.Read -> Refinement.Refined(compilation.facts)
                        is DeclarationFactsCompilation.Rejected -> Refinement.Rejected(compilation.reason)
                    }
                }
        ) {
            is Refinement.Refined -> DeclarationFactsResult.Read(facts.value)
            is Refinement.Rejected -> DeclarationFactsResult.Rejected(facts.failure)
        }

    override suspend fun classify(request: DeclarationClassNamesRequest): DeclarationClassNamesResult =
        when (
            val names =
                underCurrentLease(request.lease) {
                    when (val compilation = compiler.classify(request)) {
                        is DeclarationClassNamesCompilation.Classified ->
                            if (compilation.names.keys == request.names)
                                Refinement.Refined(DeclarationClassNamesResult.Classified(compilation.names))
                            else Refinement.Rejected(SymbolExactCompilerRejection.INTERNAL_INVARIANT)
                        is DeclarationClassNamesCompilation.Absent ->
                            Refinement.Refined(DeclarationClassNamesResult.Absent(compilation.imported))
                        is DeclarationClassNamesCompilation.SourceRootsNotImported ->
                            Refinement.Refined(DeclarationClassNamesResult.SourceRootsNotImported(compilation.roots))
                        is DeclarationClassNamesCompilation.Rejected -> Refinement.Rejected(compilation.reason)
                    }
                }
        ) {
            is Refinement.Refined -> names.value
            is Refinement.Rejected -> DeclarationClassNamesResult.Rejected(names.failure)
        }

    private suspend fun <Value> underCurrentLease(
        lease: SemanticReadAuthority,
        compile: suspend () -> Refinement<Value, SymbolExactCompilerRejection>,
    ): Refinement<Value, SymbolExactRejection> {
        when (val before = authorities.admitLease(lease, SymbolExactRejection.WORKSPACE_NOT_READY)) {
            SymbolExactLeaseAdmission.Admitted -> Unit
            is SymbolExactLeaseAdmission.Rejected -> return Refinement.Rejected(before.reason)
        }
        val value =
            when (val compiled = compile()) {
                is Refinement.Refined -> compiled.value
                is Refinement.Rejected -> return Refinement.Rejected(compiled.failure.toPublicRejection())
            }
        return when (val after = authorities.admitLease(lease, SymbolExactRejection.STALE_GENERATION)) {
            SymbolExactLeaseAdmission.Admitted -> Refinement.Refined(value)
            is SymbolExactLeaseAdmission.Rejected -> Refinement.Rejected(after.reason)
        }
    }
}
