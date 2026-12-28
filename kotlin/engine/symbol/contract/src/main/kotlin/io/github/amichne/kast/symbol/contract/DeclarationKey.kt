package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement

private const val KEY_VERSION = "v1"
private const val KEY_SEPARATOR = ':'
private const val KEY_FIELDS = 4
private const val TYPE_SEPARATOR = ";"
private const val CONSTRUCTOR_SUFFIX = ".<init>"

/** Characters that no Kotlin or Java name on the JVM contains, so they can delimit names and types. */
private const val DELIMITERS = ":;[]<>/\\"

enum class DeclarationKeyFailure {
    MALFORMED,
    UNSUPPORTED_VERSION,
    UNKNOWN_KIND,
    INVALID_QUALIFIED_NAME,
    INVALID_SIGNATURE,
}

/** Why a declaration has no [DeclarationKey]. */
enum class DeclarationKeyAbsence {
    /** The declaration is in a function body, so only its position tells it from another one. */
    LOCAL_DECLARATION,
    /** The declaration comes from a dependency, and the key does not name the artifact. */
    LIBRARY_DECLARATION,
}

sealed interface DeclarationKeyAvailability {
    data class Available(val key: DeclarationKey) : DeclarationKeyAvailability

    data class Unavailable(val reason: DeclarationKeyAbsence) : DeclarationKeyAvailability
}

/** What a declaration search looks for before it compares keys. */
sealed interface DeclarationKeySearch {
    /** The declaration has this simple name. */
    data class Named(val simpleName: String, val kind: CompilerSymbolKind) : DeclarationKeySearch

    /** A constructor has no name to search for, so the search starts at the class that [owner] names. */
    data class ConstructorOf(val owner: DeclarationKey) : DeclarationKeySearch
}

/**
 * The identity of a source declaration without a location, a snapshot or a workspace.
 *
 * The text is `v1:<kind>:<qualified name>`, and a callable adds `:<signature>`. The signature is `<type parameter
 * count>`, `context[types]`, `[receiver type]` and `(parameter types)`, in that order. Each part but the parameter list
 * is left out when it is empty, and `;` separates types. A property has a signature only when it has a receiver or a
 * context, and never states its own type.
 *
 * The key is an equality token. [parse] admits its shape, and does not claim that a declaration has it.
 */
@ConsistentCopyVisibility
data class DeclarationKey
private constructor(
    val value: String,
    val kind: CompilerSymbolKind,
    val qualifiedName: String,
) {
    val search: DeclarationKeySearch
        get() =
            when (kind) {
                CompilerSymbolKind.CONSTRUCTOR ->
                    DeclarationKeySearch.ConstructorOf(create(CompilerSymbolKind.CLASSLIKE, qualifiedName, ""))
                CompilerSymbolKind.CLASSLIKE,
                CompilerSymbolKind.ENUM_ENTRY,
                CompilerSymbolKind.FUNCTION,
                CompilerSymbolKind.PROPERTY,
                CompilerSymbolKind.TYPE_ALIAS -> DeclarationKeySearch.Named(qualifiedName.substringAfterLast('.'), kind)
            }

    override fun toString(): String = value

    companion object {
        /** Projects the key from the compiler signature that the selector already proved. */
        fun of(selector: SymbolSelector): DeclarationKeyAvailability =
            when (selector.file) {
                is SymbolDiscoveryFileIdentity.External ->
                    DeclarationKeyAvailability.Unavailable(DeclarationKeyAbsence.LIBRARY_DECLARATION)
                is SymbolDiscoveryFileIdentity.Workspace -> of(selector.kind, selector.signature)
            }

        internal fun of(kind: CompilerSymbolKind, signature: CanonicalCompilerSignature): DeclarationKeyAvailability =
            when (signature) {
                is CanonicalCompilerSignature.Function ->
                    available(
                        kind,
                        signature.qualifiedIdentity.value.removeSuffix(CONSTRUCTOR_SUFFIX),
                        prefixText(signature.typeParameterCount, signature.contextReceivers, signature.receiver) +
                            signature.valueParameters.joinToString(TYPE_SEPARATOR, "(", ")") { it.keyText() },
                    )
                is CanonicalCompilerSignature.Property ->
                    available(
                        kind,
                        signature.qualifiedIdentity.value,
                        prefixText(CanonicalTypeParameterCount(0), signature.contextReceivers, signature.receiver),
                    )
                is CanonicalCompilerSignature.TypeAlias -> available(kind, signature.qualifiedIdentity.value, "")
                is CanonicalCompilerSignature.ClassLike -> available(kind, signature.qualifiedIdentity.value, "")
                is CanonicalCompilerSignature.EnumEntry -> available(kind, signature.qualifiedIdentity.value, "")
                is CanonicalCompilerSignature.LocalFunction,
                is CanonicalCompilerSignature.LocalProperty,
                is CanonicalCompilerSignature.AnonymousObject,
                is CanonicalCompilerSignature.LocalClass ->
                    DeclarationKeyAvailability.Unavailable(DeclarationKeyAbsence.LOCAL_DECLARATION)
            }

        fun parse(raw: String): Refinement<DeclarationKey, DeclarationKeyFailure> {
            val fields = raw.split(KEY_SEPARATOR, limit = KEY_FIELDS)
            if (fields.size < KEY_FIELDS - 1 || raw.any(Char::isISOControl))
                return Refinement.Rejected(DeclarationKeyFailure.MALFORMED)
            if (fields[0] != KEY_VERSION) return Refinement.Rejected(DeclarationKeyFailure.UNSUPPORTED_VERSION)
            val kind =
                CompilerSymbolKind.entries.singleOrNull { it.keySpelling() == fields[1] }
                    ?: return Refinement.Rejected(DeclarationKeyFailure.UNKNOWN_KIND)
            val name = fields[2]
            if (name.split('.').any { segment -> segment.isBlank() || segment.any(DELIMITERS::contains) })
                return Refinement.Rejected(DeclarationKeyFailure.INVALID_QUALIFIED_NAME)
            val signature = fields.getOrNull(KEY_FIELDS - 1)
            return if (kind.admitsSignature(signature)) Refinement.Refined(DeclarationKey(raw, kind, name))
            else Refinement.Rejected(DeclarationKeyFailure.INVALID_SIGNATURE)
        }

        private fun available(kind: CompilerSymbolKind, name: String, signature: String): DeclarationKeyAvailability =
            DeclarationKeyAvailability.Available(create(kind, name, signature))

        private fun create(kind: CompilerSymbolKind, name: String, signature: String): DeclarationKey {
            val fields = listOf(KEY_VERSION, kind.keySpelling(), name) + listOf(signature).filter(String::isNotEmpty)
            return DeclarationKey(fields.joinToString(KEY_SEPARATOR.toString()), kind, name)
        }
    }
}

private fun prefixText(
    typeParameters: CanonicalTypeParameterCount,
    contexts: List<CanonicalCompilerType>,
    receiver: CanonicalCompilerReceiver,
): String = buildString {
    if (typeParameters.value > 0) append("<${typeParameters.value}>")
    if (contexts.isNotEmpty()) append(contexts.joinToString(TYPE_SEPARATOR, "context[", "]") { it.keyText() })
    when (receiver) {
        CanonicalCompilerReceiver.Absent -> Unit
        is CanonicalCompilerReceiver.Present -> append('[').append(receiver.type.keyText()).append(']')
    }
}

private fun CompilerSymbolKind.keySpelling(): String =
    when (this) {
        CompilerSymbolKind.CLASSLIKE -> "class"
        CompilerSymbolKind.CONSTRUCTOR -> "constructor"
        CompilerSymbolKind.ENUM_ENTRY -> "enum_entry"
        CompilerSymbolKind.FUNCTION -> "function"
        CompilerSymbolKind.PROPERTY -> "property"
        CompilerSymbolKind.TYPE_ALIAS -> "type_alias"
    }

private fun CompilerSymbolKind.admitsSignature(signature: String?): Boolean =
    when (this) {
        CompilerSymbolKind.CLASSLIKE,
        CompilerSymbolKind.ENUM_ENTRY,
        CompilerSymbolKind.TYPE_ALIAS -> signature == null
        CompilerSymbolKind.PROPERTY -> signature == null || PROPERTY_SIGNATURE.matches(signature)
        CompilerSymbolKind.CONSTRUCTOR,
        CompilerSymbolKind.FUNCTION -> signature != null && CALLABLE_SIGNATURE.matches(signature)
    }

private const val TYPES = """[^\s;]+(?:;[^\s;]+)*"""
private const val RECEIVERS = """(?:context\[$TYPES])?(?:\[[^\s;]+])?"""
private val CALLABLE_SIGNATURE = Regex("""(?:<[1-9][0-9]*>)?$RECEIVERS\((?:$TYPES)?\)""")
private val PROPERTY_SIGNATURE = Regex("""(?=.)$RECEIVERS""")
