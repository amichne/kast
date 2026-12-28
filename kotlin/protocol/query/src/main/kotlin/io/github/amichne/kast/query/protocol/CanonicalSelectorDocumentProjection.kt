package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.symbol.contract.SymbolSearchScope

internal const val EXACT_FILE_SCOPE = "exact-file"
internal const val WORKSPACE_SCOPE = "workspace"
internal const val WORKSPACE_FILE = "workspace"
internal const val EXTERNAL_FILE = "external"

internal sealed interface SelectorScopeDocumentProjection {
    data class Projected(
        val kind: String,
        val file: String?,
        val libraries: String?,
    ) : SelectorScopeDocumentProjection

    data object Rejected : SelectorScopeDocumentProjection
}

internal data class SelectorFileDocumentProjection(val kind: String, val value: String)

/** Projects only selector-token-supported scope variants into their fixed document fields. */
internal fun SymbolSearchScope.selectorDocumentProjection(): SelectorScopeDocumentProjection =
    when (this) {
        is SymbolSearchScope.ExactFile ->
            SelectorScopeDocumentProjection.Projected(
                kind = EXACT_FILE_SCOPE,
                file = file.value,
                libraries = null,
            )
        is SymbolSearchScope.Workspace ->
            SelectorScopeDocumentProjection.Projected(
                kind = WORKSPACE_SCOPE,
                file = null,
                libraries = libraries.name,
            )
        is SymbolSearchScope.GradleProject,
        is SymbolSearchScope.Module,
        is SymbolSearchScope.SourceSet -> SelectorScopeDocumentProjection.Rejected
    }

/** Projects one closed symbol-file identity into its fixed document discriminator and value. */
internal fun SymbolDiscoveryFileIdentity.selectorDocumentProjection(): SelectorFileDocumentProjection =
    when (this) {
        is SymbolDiscoveryFileIdentity.Workspace ->
            SelectorFileDocumentProjection(
                WORKSPACE_FILE,
                path.value,
            )
        is SymbolDiscoveryFileIdentity.External ->
            SelectorFileDocumentProjection(
                EXTERNAL_FILE,
                url.value,
            )
    }
