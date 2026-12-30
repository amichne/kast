package io.github.amichne.kast.symbol.contract

/** Why a search for references can miss a direct call of a declaration, so that it never proves an absence. */
enum class DirectCallGap {
    /** Source does not call a class, a property or a type alias. It calls a constructor or a function. */
    NOT_A_FUNCTION,

    /** Kotlin and Java call the function under two names, and one declaration has one of them. */
    MAPPED_TYPE,

    /** An enum constant without arguments calls the constructor, but the search does not find it. */
    CONSTRUCTOR,

    /** A string template and `+` call `toString()`, but the search does not find them. */
    STRING_CONVERSION,

    /** A data class calls `equals` and `hashCode` of each property, but no source contains these calls. */
    EQUALITY,
}

/** Whether a complete search for the references of a declaration finds each of its direct calls. */
sealed interface DirectCallSearch {
    data object FindsEachCall : DirectCallSearch

    data class CanMissCalls(val gap: DirectCallGap) : DirectCallSearch

    companion object {
        private val noParameters = Regex("""\(\)""")

        /**
         * A Java override has the parameter type `kotlin.Any!`, or `kotlin.Any` with a nullability annotation. A
         * compiled Java method has the Java type.
         */
        private val anyParameter = Regex("""\((kotlin\.Any[?!]?|java\.lang\.Object)\)""")

        fun of(key: DeclarationKey): DirectCallSearch =
            when (key) {
                is DeclarationKey.Source ->
                    decide(kind = key.kind, name = key.qualifiedName.substringAfterLast('.'), mapped = false) {
                        key.value.endsWithParameters(it)
                    }
                is DeclarationKey.Library ->
                    decide(
                        kind = CompilerSymbolKind.FUNCTION,
                        name = key.member.simpleName,
                        mapped = key.member.owner in KotlinMappedType,
                    ) {
                        key.signature.endsWithParameters(it)
                    }
            }

        fun of(selector: SymbolSelector): DirectCallSearch =
            decide(
                kind = selector.kind,
                name = selector.name.value,
                mapped = selector.belongsToMappedType(),
                parameters = selector.overload::canHave,
            )

        /** [parameters] tells whether the whole parameter list can be the one that a pattern describes. */
        private fun decide(
            kind: CompilerSymbolKind,
            name: String,
            mapped: Boolean,
            parameters: (Regex) -> Boolean,
        ): DirectCallSearch =
            when (kind) {
                CompilerSymbolKind.FUNCTION ->
                    when {
                        mapped -> CanMissCalls(DirectCallGap.MAPPED_TYPE)
                        name == "toString" && parameters(noParameters) -> CanMissCalls(DirectCallGap.STRING_CONVERSION)
                        name == "hashCode" && parameters(noParameters) -> CanMissCalls(DirectCallGap.EQUALITY)
                        name == "equals" && parameters(anyParameter) -> CanMissCalls(DirectCallGap.EQUALITY)
                        else -> FindsEachCall
                    }
                CompilerSymbolKind.CONSTRUCTOR -> CanMissCalls(DirectCallGap.CONSTRUCTOR)
                CompilerSymbolKind.CLASSLIKE,
                CompilerSymbolKind.ENUM_ENTRY,
                CompilerSymbolKind.PROPERTY,
                CompilerSymbolKind.TYPE_ALIAS -> CanMissCalls(DirectCallGap.NOT_A_FUNCTION)
            }
    }
}

/** The signature of a function starts at its last separator. A receiver before the list makes it another function. */
private fun String.endsWithParameters(list: Regex): Boolean = list.matches(substringAfterLast(':'))

/** A signature that the compiler does not resolve can have each list. */
private fun DeclarationOverload.canHave(list: Regex): Boolean =
    when (this) {
        is DeclarationOverload.Stated -> list.matches(text)
        is DeclarationOverload.JavaErased -> list.matches(text)
        DeclarationOverload.Unstated -> true
    }

private fun SymbolSelector.belongsToMappedType(): Boolean =
    when (file) {
        is SymbolDiscoveryFileIdentity.Workspace -> false
        is SymbolDiscoveryFileIdentity.External ->
            when (val address = signature.declarationAddress) {
                is CompilerDeclarationAddress.Local -> false
                is CompilerDeclarationAddress.Qualified ->
                    address.identity.value.substringBeforeLast('.') in KotlinMappedType
            }
    }
