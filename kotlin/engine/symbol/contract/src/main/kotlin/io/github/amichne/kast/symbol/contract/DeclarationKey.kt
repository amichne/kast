package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance

private const val KEY_VERSION = "v1"
private const val KEY_SEPARATOR = ':'
private const val KEY_FIELDS = 4
private const val CONSTRUCTOR_SUFFIX = ".<init>"

/** In place of the kind of a source declaration. The kind of the library member and its name follow. */
private const val LIBRARY = "library"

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
    /** The declaration comes from a library, and no kind of key names it. Only a function has one. */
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
    data class ConstructorOf(val owner: DeclarationKey.Source) : DeclarationKeySearch
}

/**
 * The identity of a declaration without a location, a snapshot or a workspace.
 *
 * The key is an equality token. [parse] admits its shape, and does not claim that a declaration has it.
 */
sealed interface DeclarationKey {
    val value: String
    val qualifiedName: String

    /**
     * One declaration of the source.
     *
     * The text is `v1:<kind>:<qualified name>`, and a callable adds `:<overload>` in the grammar of
     * [DeclarationOverloadSyntax]. A property has an overload only when it has a receiver, a context or a hidden twin.
     */
    @ConsistentCopyVisibility
    data class Source
    internal constructor(
        override val value: String,
        val kind: CompilerSymbolKind,
        override val qualifiedName: String,
    ) : DeclarationKey {
        val search: DeclarationKeySearch
            get() =
                when (kind) {
                    CompilerSymbolKind.CONSTRUCTOR ->
                        DeclarationKeySearch.ConstructorOf(source(CompilerSymbolKind.CLASSLIKE, qualifiedName, ""))
                    CompilerSymbolKind.CLASSLIKE,
                    CompilerSymbolKind.ENUM_ENTRY,
                    CompilerSymbolKind.FUNCTION,
                    CompilerSymbolKind.PROPERTY,
                    CompilerSymbolKind.TYPE_ALIAS ->
                        DeclarationKeySearch.Named(qualifiedName.substringAfterLast('.'), kind)
                }

        override fun toString(): String = value
    }

    /**
     * A function of the JDK or of another library, in whichever version and copies the build uses.
     *
     * The text is `v1:library:java_method:<qualified name>:<parameters>` in the grammar of [JavaParameterSyntax], or
     * `v1:library:function:<qualified name>:<overload>` in the grammar of [DeclarationOverloadSyntax]. A key that names
     * one library or a JVM descriptor would be another kind, and no key of these two kinds would change.
     */
    @ConsistentCopyVisibility
    data class Library
    internal constructor(
        override val value: String,
        val member: LibraryMember,
        /** What tells the function from its overloads, in the grammar of the kind of [member]. */
        val signature: String,
    ) : DeclarationKey {
        override val qualifiedName: String
            get() = member.qualifiedName

        override fun toString(): String = value
    }

    companion object {
        /**
         * Projects the key from the compiler facts that the selector already proved. [root] is the provenance of the
         * source root that holds the declaration.
         */
        fun of(selector: SymbolSelector, root: WorkspaceSourceRootProvenance): DeclarationKeyAvailability =
            when (selector.file) {
                is SymbolDiscoveryFileIdentity.External -> selector.keyOf(::ofLibrary)
                is SymbolDiscoveryFileIdentity.Workspace ->
                    when (root) {
                        WorkspaceSourceRootProvenance.AUTHORED -> selector.keyOf(::ofSource)
                        WorkspaceSourceRootProvenance.GENERATED,
                        WorkspaceSourceRootProvenance.UNKNOWN -> unavailable(DeclarationKeyAbsence.NOT_AUTHORED_SOURCE)
                    }
            }

        fun parse(raw: String): Refinement<DeclarationKey, DeclarationKeyFailure> {
            val fields = raw.split(KEY_SEPARATOR, limit = KEY_FIELDS)
            return when {
                fields.size < KEY_FIELDS - 1 || raw.any(Char::isISOControl) ->
                    Refinement.Rejected(DeclarationKeyFailure.MALFORMED)
                fields[0] != KEY_VERSION -> Refinement.Rejected(DeclarationKeyFailure.UNSUPPORTED_VERSION)
                fields[1] == LIBRARY -> parseLibrary(raw, raw.split(KEY_SEPARATOR, limit = KEY_FIELDS + 1).drop(2))
                else -> parseSource(raw, fields.drop(1))
            }
        }
    }
}

private fun SymbolSelector.keyOf(
    key: (CompilerSymbolKind, String, DeclarationOverload) -> DeclarationKeyAvailability
): DeclarationKeyAvailability =
    when (val address = signature.declarationAddress) {
        is CompilerDeclarationAddress.Local -> unavailable(DeclarationKeyAbsence.LOCAL_DECLARATION)
        is CompilerDeclarationAddress.Qualified -> key(kind, address.identity.value, overload)
    }

private fun ofSource(
    kind: CompilerSymbolKind,
    identity: String,
    overload: DeclarationOverload,
): DeclarationKeyAvailability =
    when (kind) {
        CompilerSymbolKind.CLASSLIKE,
        CompilerSymbolKind.ENUM_ENTRY,
        CompilerSymbolKind.TYPE_ALIAS -> source(kind, identity, "").available()
        CompilerSymbolKind.CONSTRUCTOR,
        CompilerSymbolKind.FUNCTION,
        CompilerSymbolKind.PROPERTY ->
            when (overload) {
                is DeclarationOverload.Stated ->
                    source(kind, identity.removeSuffix(CONSTRUCTOR_SUFFIX), overload.text).available()
                is DeclarationOverload.JavaErased,
                DeclarationOverload.Unstated -> unavailable(DeclarationKeyAbsence.UNSUPPORTED_SIGNATURE)
            }
    }

private fun ofLibrary(
    kind: CompilerSymbolKind,
    identity: String,
    overload: DeclarationOverload,
): DeclarationKeyAvailability =
    when (kind) {
        CompilerSymbolKind.FUNCTION ->
            when (overload) {
                is DeclarationOverload.JavaErased -> library(LibraryMemberKind.JAVA_METHOD, identity, overload.text)
                is DeclarationOverload.Stated -> library(LibraryMemberKind.FUNCTION, identity, overload.text)
                DeclarationOverload.Unstated -> unavailable(DeclarationKeyAbsence.UNSUPPORTED_SIGNATURE)
            }
        CompilerSymbolKind.CLASSLIKE,
        CompilerSymbolKind.CONSTRUCTOR,
        CompilerSymbolKind.ENUM_ENTRY,
        CompilerSymbolKind.PROPERTY,
        CompilerSymbolKind.TYPE_ALIAS -> unavailable(DeclarationKeyAbsence.LIBRARY_DECLARATION)
    }

private fun library(kind: LibraryMemberKind, name: String, signature: String): DeclarationKeyAvailability =
    available(listOf(KEY_VERSION, LIBRARY, kind.keySpelling(), name, signature).joinToString("$KEY_SEPARATOR"))

private fun DeclarationKey.available(): DeclarationKeyAvailability = available(value)

/** A key that leaves Kast always parses, so its text answers through [DeclarationKey.parse]. */
private fun available(value: String): DeclarationKeyAvailability =
    when (val parsed = DeclarationKey.parse(value)) {
        is Refinement.Refined -> DeclarationKeyAvailability.Available(parsed.value)
        is Refinement.Rejected -> unavailable(DeclarationKeyAbsence.UNSUPPORTED_SIGNATURE)
    }

private fun unavailable(reason: DeclarationKeyAbsence) = DeclarationKeyAvailability.Unavailable(reason)

private fun source(kind: CompilerSymbolKind, name: String, overload: String): DeclarationKey.Source {
    val fields = listOf(KEY_VERSION, kind.keySpelling(), name) + listOf(overload).filter(String::isNotEmpty)
    return DeclarationKey.Source(fields.joinToString("$KEY_SEPARATOR"), kind, name)
}

/** [fields] are the kind, the name and, for a callable, its overload. */
private fun parseSource(raw: String, fields: List<String>): Refinement<DeclarationKey, DeclarationKeyFailure> {
    val kind = CompilerSymbolKind.entries.singleOrNull { it.keySpelling() == fields[0] }
    val name = fields[1]
    return when {
        kind == null -> Refinement.Rejected(DeclarationKeyFailure.UNKNOWN_KIND)
        !isQualifiedName(name) -> Refinement.Rejected(DeclarationKeyFailure.INVALID_QUALIFIED_NAME)
        !kind.admitsSignature(fields.getOrNull(2)) -> Refinement.Rejected(DeclarationKeyFailure.INVALID_SIGNATURE)
        else -> Refinement.Refined(DeclarationKey.Source(raw, kind, name))
    }
}

/** [fields] are the kind of the library member, its name and its signature. */
private fun parseLibrary(raw: String, fields: List<String>): Refinement<DeclarationKey, DeclarationKeyFailure> {
    val kind =
        LibraryMemberKind.entries.singleOrNull { it.keySpelling() == fields[0] }
            ?: return Refinement.Rejected(DeclarationKeyFailure.UNKNOWN_KIND)
    val name = fields.getOrElse(1) { "" }
    if (!isQualifiedName(name)) return Refinement.Rejected(DeclarationKeyFailure.INVALID_QUALIFIED_NAME)
    return when (val member = LibraryMember.parse(kind, name)) {
        is Refinement.Rejected -> Refinement.Rejected(DeclarationKeyFailure.INVALID_QUALIFIED_NAME)
        is Refinement.Refined -> {
            val signature = fields.getOrElse(2) { "" }
            if (kind.admitsSignature(signature))
                Refinement.Refined(DeclarationKey.Library(raw, member.value, signature))
            else Refinement.Rejected(DeclarationKeyFailure.INVALID_SIGNATURE)
        }
    }
}

private fun isQualifiedName(name: String): Boolean = name.split('.').all(::isDeclarationName)

private fun CompilerSymbolKind.keySpelling(): String =
    when (this) {
        CompilerSymbolKind.CLASSLIKE -> "class"
        CompilerSymbolKind.CONSTRUCTOR -> "constructor"
        CompilerSymbolKind.ENUM_ENTRY -> "enum_entry"
        CompilerSymbolKind.FUNCTION -> "function"
        CompilerSymbolKind.PROPERTY -> "property"
        CompilerSymbolKind.TYPE_ALIAS -> "type_alias"
    }

private fun LibraryMemberKind.keySpelling(): String =
    when (this) {
        LibraryMemberKind.JAVA_METHOD -> "java_method"
        LibraryMemberKind.FUNCTION -> "function"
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

private fun LibraryMemberKind.admitsSignature(signature: String): Boolean =
    when (this) {
        LibraryMemberKind.JAVA_METHOD -> JavaParameterSyntax.admits(signature)
        LibraryMemberKind.FUNCTION -> DeclarationOverloadSyntax(signature).isFunction()
    }
