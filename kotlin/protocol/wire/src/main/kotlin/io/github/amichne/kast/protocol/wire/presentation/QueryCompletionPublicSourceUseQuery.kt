@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire.presentation

import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphSubjectDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionCauseDocument
import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryInclusionPolicyDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoverySourcePolicyDocument
import io.github.amichne.kast.protocol.contract.QueryExpansionScopeDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryQuestionDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal enum class QueryCompletionPublicSourceUseRelation {
    REFERENCES
}

@Serializable
internal enum class QueryCompletionPublicSourceUseStepKind {
    EXPAND_RELATION
}

@Serializable
internal data class QueryCompletionPublicSourceUseStep(
    /** Omitted for the default workspace; otherwise the original destination scope, unchanged. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("expansion_scope")
    val expansionScope: QueryCompletionPublicSourceDomain? = null,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val relation: QueryCompletionPublicSourceUseRelation = QueryCompletionPublicSourceUseRelation.REFERENCES,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val type: QueryCompletionPublicSourceUseStepKind = QueryCompletionPublicSourceUseStepKind.EXPAND_RELATION,
)

@Serializable
internal enum class QueryCompletionPublicSourcePolicy {
    PRODUCTION_ONLY,
    TEST_ONLY,
    PRODUCTION_AND_TEST,
}

@Serializable
internal enum class QueryCompletionPublicGeneratedSources {
    EXCLUDE,
    INCLUDE,
}

@Serializable
internal enum class QueryCompletionPublicSourceDomainKind {
    SOURCE_DOMAIN
}

/** The public `SOURCE_DOMAIN` syntax that lowers to exactly the original destination scope. */
@Serializable
internal data class QueryCompletionPublicSourceDomain(
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("source_sets") val sourceSets: List<ProtocolText>? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val directory: ProtocolText? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("include_subdirectories")
    val includeSubdirectories: Boolean? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("package_name") val packageName: ProtocolText? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("include_subpackages") val includeSubpackages: Boolean? = null,
    @SerialName("source_policy") val sourcePolicy: QueryCompletionPublicSourcePolicy,
    @SerialName("generated_sources") val generatedSources: QueryCompletionPublicGeneratedSources,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val type: QueryCompletionPublicSourceDomainKind = QueryCompletionPublicSourceDomainKind.SOURCE_DOMAIN,
)

@Serializable
internal enum class QueryCompletionEvidenceRole {
    PROOF_DEPENDENCY
}

/**
 * Source that a scoped caller question needs for its proof. It is never a destination of the question, and it can lie
 * outside the destination scope.
 */
@Serializable
internal data class QueryCompletionProofDependencyCliDocument(
    val evidence: QueryCallbackGraphSubjectDocument,
    val destination: QueryCompletionPublicSourceDomain,
) {
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val role: QueryCompletionEvidenceRole = QueryCompletionEvidenceRole.PROOF_DEPENDENCY

    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val instruction: String =
        "evidence is a proof dependency, not a destination. It can lie outside destination." +
            " A callback there can be invoked by a declaration inside destination," +
            " so its calls decide caller attribution in destination."
}

/** The one-hop caller step and its destination scope, when the question is a caller question over exact symbols. */
private class CallerQuestion(val source: QueryFromDocument.References, val scope: QueryExpansionScopeDocument)

private fun callerQuestion(question: QueryQuestionDocument): CallerQuestion? {
    val source = question.from as? QueryFromDocument.References ?: return null
    val callers = question.steps.values.singleOrNull() as? QueryStepDocument.Related ?: return null
    if (callers.relation != RelationKindDocument.CALLERS) return null
    return CallerQuestion(source, callers.expansionScope)
}

/**
 * A separate question that never completes the original caller question. Only an exact, one-hop caller question keeps
 * its symbols and its destination scope unchanged: the default workspace, or an explicit source domain.
 */
internal fun completionSourceUseQuery(
    cause: QueryCompletionCauseDocument,
    question: QueryQuestionDocument,
): QueryCompletionPublicSeedQuery? {
    if (cause !is QueryCompletionCauseDocument.CallbackGraphUnproven) return null
    val callers = callerQuestion(question) ?: return null
    val scope =
        when (val destination = callers.scope) {
            QueryExpansionScopeDocument.Workspace -> null
            is QueryExpansionScopeDocument.Sources -> destination.toPublicSourceDomain()
            QueryExpansionScopeDocument.RetainedSeed -> return null
        }
    return QueryCompletionPublicSeedQuery(
        QueryCompletionPublicSeedRequest(
            source = QueryCompletionPublicSeedSource(callers.source.values.values.map { it.token }),
            terminalStep = QueryCompletionPublicSeedTerminal(QueryCompletionPublicReadOutput.Occurrences),
            steps = listOf(QueryCompletionPublicSourceUseStep(scope)),
        )
    )
}

/** Labels the unproven callback of a caller question with an explicit destination scope. */
internal fun completionProofDependency(
    cause: QueryCompletionCauseDocument,
    question: QueryQuestionDocument?,
): QueryCompletionProofDependencyCliDocument? {
    if (cause !is QueryCompletionCauseDocument.CallbackGraphUnproven || question == null) return null
    val scope = callerQuestion(question)?.scope as? QueryExpansionScopeDocument.Sources ?: return null
    return QueryCompletionProofDependencyCliDocument(cause.graphFailure.subject, scope.toPublicSourceDomain())
}

private fun QueryExpansionScopeDocument.Sources.toPublicSourceDomain() =
    QueryCompletionPublicSourceDomain(
        sourceSets = sourceSets?.values,
        directory = directory?.path,
        includeSubdirectories = directory?.containment?.includesNested(),
        packageName = packageName?.name,
        includeSubpackages = packageName?.containment?.includesNested(),
        sourcePolicy =
            when (sourcePolicy) {
                QueryDiscoverySourcePolicyDocument.PRODUCTION_ONLY -> QueryCompletionPublicSourcePolicy.PRODUCTION_ONLY
                QueryDiscoverySourcePolicyDocument.TEST_ONLY -> QueryCompletionPublicSourcePolicy.TEST_ONLY
                QueryDiscoverySourcePolicyDocument.PRODUCTION_AND_TEST ->
                    QueryCompletionPublicSourcePolicy.PRODUCTION_AND_TEST
            },
        generatedSources =
            when (generatedSources) {
                QueryDiscoveryInclusionPolicyDocument.EXCLUDE -> QueryCompletionPublicGeneratedSources.EXCLUDE
                QueryDiscoveryInclusionPolicyDocument.INCLUDE -> QueryCompletionPublicGeneratedSources.INCLUDE
            },
    )

/** Public syntax states containment explicitly, so omission defaults never change the scope. */
private fun QueryContainmentDocument.includesNested(): Boolean =
    when (this) {
        QueryContainmentDocument.DIRECT -> false
        QueryContainmentDocument.DESCENDANTS -> true
    }
