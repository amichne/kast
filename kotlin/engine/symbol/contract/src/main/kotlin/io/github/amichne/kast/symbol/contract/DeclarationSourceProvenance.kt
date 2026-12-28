package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance

/** The provenance of the innermost source root that holds [file]. A file outside every root has none that is known. */
fun WorkspaceSearchScopeModel.provenanceOf(file: SymbolDiscoveryFileIdentity): WorkspaceSourceRootProvenance =
    when (file) {
        is SymbolDiscoveryFileIdentity.External -> WorkspaceSourceRootProvenance.UNKNOWN
        is SymbolDiscoveryFileIdentity.Workspace ->
            sourceRoots
                .filter { file.path.value.separated().startsWith("${it.sourceRoot.value.separated().trimEnd('/')}/") }
                .maxByOrNull { it.sourceRoot.value.length }
                ?.provenance ?: WorkspaceSourceRootProvenance.UNKNOWN
    }

private fun String.separated(): String = replace('\\', '/')
