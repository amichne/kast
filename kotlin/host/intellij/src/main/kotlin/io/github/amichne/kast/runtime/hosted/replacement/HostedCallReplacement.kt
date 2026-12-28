package io.github.amichne.kast.runtime.hosted.replacement

import com.intellij.openapi.project.Project
import io.github.amichne.kast.change.intellij.replacement.bindCallReplacementCompiler
import io.github.amichne.kast.change.protocol.replacement.CallReplacementReads
import io.github.amichne.kast.change.protocol.replacement.CanonicalCallReplacementProtocol
import io.github.amichne.kast.kernel.AdmittedExecutionBudget
import io.github.amichne.kast.protocol.contract.CallReplacementPlanRequest
import io.github.amichne.kast.protocol.contract.QueryExecutionModeDocument
import io.github.amichne.kast.protocol.wire.CanonicalOperationWireBindings
import io.github.amichne.kast.query.protocol.CanonicalQueryProtocol
import io.github.amichne.kast.query.protocol.evidenceBasis
import io.github.amichne.kast.query.service.QueryService
import io.github.amichne.kast.runtime.hosted.HostedReadClock
import io.github.amichne.kast.runtime.hosted.HostedResponse
import io.github.amichne.kast.runtime.hosted.HostedSemanticServices
import io.github.amichne.kast.runtime.hosted.hostedSymbolInvocationPolicy
import io.github.amichne.kast.runtime.hosted.hostedTraversalOperations
import io.github.amichne.kast.source.contract.SourceReadContinuationPort
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedSemanticReadContext
import kotlinx.coroutines.currentCoroutineContext

/** Plans one call replacement on the current read. It reaches no writer, so no file can change. */
internal suspend fun planHostedCallReplacement(
    project: Project,
    services: HostedSemanticServices,
    context: HostedSemanticReadContext,
    request: CallReplacementPlanRequest,
): HostedResponse {
    val declarations =
        QueriedRecipeDeclarations(
            protocol = CanonicalQueryProtocol(services.declarationQueries(context), services.readReferences),
            references = services.readReferences,
            authority = context.authority,
            queries =
                RecipeDeclarationQueries(
                    services.budgets.hostedQueryBudget,
                    hostedSymbolInvocationPolicy(context, currentCoroutineContext()),
                    when (context.executionBudget) {
                        is AdmittedExecutionBudget.Bounded -> QueryExecutionModeDocument.BOUNDED
                        is AdmittedExecutionBudget.RunnerControlled -> QueryExecutionModeDocument.RUNNER_CONTROLLED
                    },
                ),
        )
    val reads =
        CallReplacementReads(
            declarations = declarations,
            relations = services.relations,
            budget = services.budgets.hostedRelationBudget,
            compiler = bindCallReplacementCompiler(project, context.model),
            validation = context.validation,
        )
    return HostedResponse.Canonical.encode(
        CanonicalOperationWireBindings.callReplacementPlan,
        CanonicalCallReplacementProtocol(reads).execute(request, context.authority, context.authority.evidenceBasis()),
        context.limits,
    )
}

private fun HostedSemanticServices.declarationQueries(context: HostedSemanticReadContext) =
    QueryService(
        discovery = discovery,
        exact = exact,
        source = source(SourceReadContinuationPort.Cursorless),
        relations = relations,
        traversal = hostedTraversalOperations(relations, context.observation),
        traversalCeiling = budgets.hostedTraversalBudget,
        clock = HostedReadClock,
        facts = facts,
    )
