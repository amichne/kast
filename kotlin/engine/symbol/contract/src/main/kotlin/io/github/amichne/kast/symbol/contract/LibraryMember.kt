package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement

/** How a library declares a function, and so how a key writes its parameters. */
enum class LibraryMemberKind {
    /** A method of a compiled Java class. */
    JAVA_METHOD,
    /** A Kotlin function, in a class or at the top level. */
    FUNCTION,
}

data object LibraryMemberWithoutOwner

/**
 * The name of a function of a library. Its overloads share the name, and so does each copy of the library that the
 * build uses, such as the JDK of two toolchains.
 */
@ConsistentCopyVisibility
data class LibraryMember
private constructor(
    val kind: LibraryMemberKind,
    /** The class or the package that declares the function. */
    val owner: String,
    val simpleName: String,
    /** A name does not state where its package ends, so only the first part is a package in each case. */
    val packages: SymbolDiscoveryPackageConstraint,
) {
    val qualifiedName: String
        get() = "$owner.$simpleName"

    companion object {
        fun parse(kind: LibraryMemberKind, name: String): Refinement<LibraryMember, LibraryMemberWithoutOwner> {
            val owner = name.substringBeforeLast('.', missingDelimiterValue = "")
            return when (val outermost = SymbolDiscoveryPackage.parse(owner.substringBefore('.'))) {
                is Refinement.Refined ->
                    Refinement.Refined(
                        LibraryMember(
                            kind = kind,
                            owner = owner,
                            simpleName = name.substringAfterLast('.'),
                            packages =
                                SymbolDiscoveryPackageConstraint(
                                    outermost.value,
                                    SymbolDiscoveryContainment.DESCENDANTS,
                                ),
                        )
                    )
                is Refinement.Rejected -> Refinement.Rejected(LibraryMemberWithoutOwner)
            }
        }
    }
}
