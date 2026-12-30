@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

private const val MAX_QUERY_PRIMITIVE_VALUE_LENGTH = 512
private const val MAX_QUERY_NAME_LENGTH = 256

internal object QueryRunActionSerializer : KSerializer<QueryRunRequest.Run> {
    private val delegate = QueryRunRequest.Run.generatedSerializer()

    override val descriptor = delegate.descriptor

    override fun serialize(encoder: Encoder, value: QueryRunRequest.Run) {
        delegate.serialize(encoder, value.requireCanonicalSyntax())
    }

    override fun deserialize(decoder: Decoder): QueryRunRequest.Run =
        delegate.deserialize(decoder).requireCanonicalSyntax()
}

private fun QueryRunRequest.Run.requireCanonicalSyntax(): QueryRunRequest.Run =
    if (hasCanonicalRequestSyntax()) this
    else throw SerializationException("QueryRunRequest rejected non-canonical query syntax")

private fun QueryRunRequest.Run.hasCanonicalRequestSyntax(): Boolean {
    if (executionMode == QueryExecutionModeDocument.RUNNER_CONTROLLED && executionBudget?.maxWorkUnits != null)
        return false
    if (!from.hasCanonicalSyntax()) return false
    if (!steps.values.all(QueryStepDocument::hasCanonicalSyntax)) return false
    return when (val projection = output) {
        is QueryOutputDocument.Symbols -> projection.fields.values.isUnique()
        QueryOutputDocument.Occurrences -> true
        QueryOutputDocument.TraversalRecords -> true
        QueryOutputDocument.BindingRows -> true
        QueryOutputDocument.ValuePaths -> true
        is QueryOutputDocument.ImpactWitness -> from is QueryFromDocument.Impact && steps.values.isEmpty()
    }
}

private fun QueryFromDocument.hasCanonicalSyntax(): Boolean =
    when (this) {
        is QueryFromDocument.Impact -> true
        is QueryFromDocument.Location -> file.value.isCanonicalQueryFile()
        is QueryFromDocument.DeclarationKey -> scope.isCanonical()
        is QueryFromDocument.Library ->
            name.value.length <= MAX_QUERY_NAME_LENGTH && QUERY_PACKAGE_NAME.matches(packageName.value)
        is QueryFromDocument.Symbols -> match !is QueryMatchDocument.TextWord && discovery.isCanonical()
        is QueryFromDocument.TextWord ->
            word.isIndexedQueryWord() &&
                QueryDiscoveryDocument(
                        QueryMatchDocument.TextWord(word),
                        scope,
                        declarationKinds,
                    )
                    .isCanonical()
        is QueryFromDocument.References -> values.values.isNotEmpty()
        is QueryFromDocument.Result -> rowIds?.values?.isUnique() ?: true
    }

internal fun String.isCanonicalQueryFile(): Boolean =
    isNotBlank() &&
        !startsWith('/') &&
        !contains('\\') &&
        !Regex("^[A-Za-z]:").containsMatchIn(this) &&
        none(Char::isISOControl) &&
        split('/').none { it.isBlank() || it == "." || it == ".." }

private fun QueryDiscoveryDocument.isCanonical(): Boolean {
    if (!declarationKinds.values.isUniqueNonEmpty()) return false
    // A constructor has no name of its own, so only an enumeration lists constructors.
    if (QueryDeclarationKindDocument.CONSTRUCTOR in declarationKinds.values && match != QueryMatchDocument.All)
        return false
    return match.hasCanonicalMatch() && scope.isCanonical()
}

private fun QueryScopeDocument.isCanonical(): Boolean {
    if (sourceSets?.values?.isUniqueNonEmpty() == false) return false
    val packageName = packageName?.name?.value
    if (packageName != null && !QUERY_PACKAGE_NAME.matches(packageName)) return false
    val directory = directory?.path?.value
    if (directory != null && !directory.isCanonicalQueryDirectory()) return false
    return true
}

private fun String.isCanonicalQueryDirectory(): Boolean {
    if (this == ".") return true
    if (startsWith('/') || any(Char::isISOControl)) return false
    return split('/').none { it.isBlank() || it == "." || it == ".." }
}

private fun QueryMatchDocument.hasCanonicalMatch(): Boolean =
    when (this) {
        QueryMatchDocument.All -> true
        is QueryMatchDocument.Name -> text.value.length <= MAX_QUERY_NAME_LENGTH
        is QueryMatchDocument.TextWord -> word.isIndexedQueryWord()
    }

private fun QueryStepDocument.hasCanonicalSyntax(): Boolean =
    when (this) {
        is QueryStepDocument.Trace,
        is QueryStepDocument.Related,
        is QueryStepDocument.Walk,
        is QueryStepDocument.ProjectBinding,
        QueryStepDocument.Distinct -> true
        is QueryStepDocument.Join ->
            right.hasCanonicalSyntax() &&
                ((mode as? QueryJoinModeDocument.Inner)?.let { it.leftName != it.rightName } ?: true)
        is QueryStepDocument.Concat ->
            when (val source = input) {
                is QueryFromDocument.References -> source.values.values.isNotEmpty()
                is QueryFromDocument.Result -> source.rowIds?.values?.isUnique() ?: true
            }
        is QueryStepDocument.Intersect -> right.hasCanonicalSyntax()
        is QueryStepDocument.Union -> right.hasCanonicalSyntax()
        is QueryStepDocument.Difference -> right.hasCanonicalSyntax()
        is QueryStepDocument.Where ->
            when (val value = predicate) {
                is QueryPredicateDocument.Visibility -> value.values.values.isUniqueNonEmpty()
                is QueryPredicateDocument.Primitive -> value.value.value.length <= MAX_QUERY_PRIMITIVE_VALUE_LENGTH
                is QueryPredicateDocument.Modifier -> value.values.values.isUniqueNonEmpty()
                is QueryPredicateDocument.Modality -> value.values.values.isUniqueNonEmpty()
                // The engine owns the grammar of a class name and of a parameter list.
                is QueryPredicateDocument.Annotation,
                is QueryPredicateDocument.DeclaredType,
                is QueryPredicateDocument.Parameters,
                is QueryPredicateDocument.None,
                is QueryPredicateDocument.NotCalledIn -> true
            }
    }

private fun QuerySetOperandDocument.hasCanonicalSyntax(): Boolean =
    when (this) {
        is QueryFromDocument.Result -> rowIds?.values?.isUnique() ?: true
        is QuerySetOperandDocument.Query ->
            query.from.hasCanonicalSyntax() && query.steps.values.all(QueryStepDocument::hasCanonicalSyntax)
    }

private fun <Value> List<Value>.isUniqueNonEmpty(): Boolean = isNotEmpty() && isUnique()

private fun <Value> List<Value>.isUnique(): Boolean = size == distinct().size

private val QUERY_PACKAGE_NAME = Regex("(?!.*\\.(?:[0-9.]|$))[A-Za-z_][A-Za-z0-9_.]*")
