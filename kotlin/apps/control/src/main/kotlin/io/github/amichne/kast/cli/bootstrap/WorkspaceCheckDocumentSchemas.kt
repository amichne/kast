package io.github.amichne.kast.cli.bootstrap

import io.github.amichne.kast.cli.generatedOutputSchema
import io.github.amichne.kast.cli.unionSchema
import io.github.amichne.kast.protocol.wire.presentation.CanonicalCallReplacementPlanCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.CanonicalChangeRestoreCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.CanonicalDeclaredEffectsCheckCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.CanonicalInspectionCliDocuments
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

/** A restore answers with how the edit ended, or with why it did not end. */
internal fun changeRestoreDocumentSchema(): JsonObject =
    unionSchema(
        generatedOutputSchema(CanonicalChangeRestoreCliDocuments.endedSerializer),
        generatedOutputSchema(CanonicalChangeRestoreCliDocuments.rejectedSerializer),
    )

internal fun inspectionRunDocumentSchema(): JsonObject =
    unionSchema(
        generatedOutputSchema(CanonicalInspectionCliDocuments.inspectedSerializer),
        generatedOutputSchema(CanonicalInspectionCliDocuments.inspectionRejectedSerializer),
    )

/** A cleanup answers with what it applied and what remains, or with why it changed no file. */
internal fun changeCleanupDocumentSchema(): JsonObject =
    unionSchema(
        generatedOutputSchema(CanonicalInspectionCliDocuments.cleanedSerializer),
        generatedOutputSchema(CanonicalInspectionCliDocuments.cleanupRejectedSerializer),
    )
