package io.github.amichne.kast.cli.bootstrap

import io.github.amichne.kast.cli.generatedOutputSchema
import io.github.amichne.kast.cli.unionSchema
import io.github.amichne.kast.protocol.wire.presentation.CanonicalCallReplacementPlanCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.CanonicalDeclaredEffectsCheckCliDocuments
import kotlinx.serialization.json.JsonObject

/** Reads of the whole workspace answer with one result document or one rejection document. */
internal fun declaredEffectsCheckDocumentSchema(): JsonObject =
    unionSchema(
        generatedOutputSchema(CanonicalDeclaredEffectsCheckCliDocuments.listedSerializer),
        generatedOutputSchema(CanonicalDeclaredEffectsCheckCliDocuments.rejectedSerializer),
    )

internal fun callReplacementPlanDocumentSchema(): JsonObject =
    unionSchema(
        generatedOutputSchema(CanonicalCallReplacementPlanCliDocuments.plannedSerializer),
        generatedOutputSchema(CanonicalCallReplacementPlanCliDocuments.rejectedSerializer),
    )
