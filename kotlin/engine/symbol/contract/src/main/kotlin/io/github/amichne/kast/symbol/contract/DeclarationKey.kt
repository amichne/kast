package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance

private const val KEY_VERSION = "v1"
private const val KEY_SEPARATOR = ':'
private const val KEY_FIELDS = 4
private const val CONSTRUCTOR_SUFFIX = ".<init>"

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
    /** No authored source root of the build holds the file, and a search for a key reads only those roots. */
    NOT_AUTHORED_SOURCE,
    /** The compiler does not resolve a type of the declaration, or the JVM does not permit its name. */
    UNSUPPORTED_SIGNATURE,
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
 * The text is `v1:<kind>:<qualified name>`, and a callable adds `:<overload>` in the grammar of
 * [DeclarationOverloadSyntax]. A property has an overload only when it has a receiver, a context or a hidden twin.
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
        /**
         * Projects the key from the compiler facts that the selector already proved. [root] is the provenance of the
         * source root that holds the declaration.
         */
        fun of(selector: SymbolSelector, root: WorkspaceSourceRootProvenance): DeclarationKeyAvailability =
            when (selector.file) {
                is SymbolDiscoveryFileIdentity.External -> unavailable(DeclarationKeyAbsence.LIBRARY_DECLARATION)
                is SymbolDiscoveryFileIdentity.Workspace ->
                    when (root) {
                        WorkspaceSourceRootProvenance.AUTHORED -> ofAuthored(selector)
                        WorkspaceSourceRootProvenance.GENERATED,
                        WorkspaceSourceRootProvenance.UNKNOWN -> unavailable(DeclarationKeyAbsence.NOT_AUTHORED_SOURCE)
                    }
            }

        private fun ofAuthored(selector: SymbolSelector): DeclarationKeyAvailability =
            when (val address = selector.signature.declarationAddress) {
                is CompilerDeclarationAddress.Local -> unavailable(DeclarationKeyAbsence.LOCAL_DECLARATION)
                is CompilerDeclarationAddress.Qualified -> of(selector.kind, address.identity.value, selector.overload)
            }

        private fun of(
            kind: CompilerSymbolKind,
            identity: String,
            overload: DeclarationOverload,
        ): DeclarationKeyAvailability =
            when (kind) {
                CompilerSymbolKind.CLASSLIKE,
                CompilerSymbolKind.ENUM_ENTRY,
                CompilerSymbolKind.TYPE_ALIAS -> available(kind, identity, "")
                CompilerSymbolKind.CONSTRUCTOR,
                CompilerSymbolKind.FUNCTION,
                CompilerSymbolKind.PROPERTY ->
                    when (overload) {
                        is DeclarationOverload.Stated ->
                            available(kind, identity.removeSuffix(CONSTRUCTOR_SUFFIX), overload.text)
                        DeclarationOverload.Unstated -> unavailable(DeclarationKeyAbsence.UNSUPPORTED_SIGNATURE)
                    }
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
            if (!name.split('.').all(::isDeclarationName))
                return Refinement.Rejected(DeclarationKeyFailure.INVALID_QUALIFIED_NAME)
            val signature = fields.getOrNull(KEY_FIELDS - 1)
            return if (kind.admitsSignature(signature)) Refinement.Refined(DeclarationKey(raw, kind, name))
            else Refinement.Rejected(DeclarationKeyFailure.INVALID_SIGNATURE)
        }

        /** A key that leaves Kast always parses, so its text answers through [parse]. */
        private fun available(kind: CompilerSymbolKind, name: String, overload: String): DeclarationKeyAvailability =
            when (val parsed = parse(create(kind, name, overload).value)) {
                is Refinement.Refined -> DeclarationKeyAvailability.Available(parsed.value)
                is Refinement.Rejected -> unavailable(DeclarationKeyAbsence.UNSUPPORTED_SIGNATURE)
            }

        private fun unavailable(reason: DeclarationKeyAbsence) = DeclarationKeyAvailability.Unavailable(reason)

        private fun create(kind: CompilerSymbolKind, name: String, overload: String): DeclarationKey {
            val fields = listOf(KEY_VERSION, kind.keySpelling(), name) + listOf(overload).filter(String::isNotEmpty)
            return DeclarationKey(fields.joinToString(KEY_SEPARATOR.toString()), kind, name)
        }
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
        CompilerSymbolKind.PROPERTY ->
            signature == null || signature.isNotEmpty() && DeclarationOverloadSyntax(signature).isProperty()
        CompilerSymbolKind.CONSTRUCTOR,
        CompilerSymbolKind.FUNCTION -> signature != null && DeclarationOverloadSyntax(signature).isFunction()
    }
