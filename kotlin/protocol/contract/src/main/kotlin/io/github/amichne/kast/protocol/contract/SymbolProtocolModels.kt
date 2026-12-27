package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CanonicalCompilerReceiver
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerSymbolIdentity
import io.github.amichne.kast.symbol.contract.LocalPropertyMutability
import io.github.amichne.kast.symbol.contract.fromCanonicalSignature
import kotlinx.serialization.Serializable

enum class ProtocolOffsetFailure {
    NEGATIVE
}

/** One non-negative source offset admitted at the public transport boundary. */
@JvmInline
@Serializable(with = ProtocolOffsetSerializer::class)
value class ProtocolOffset private constructor(val value: Int) {
    companion object {
        /**
         * Proof transition: `Int -> Refinement<ProtocolOffset, ProtocolOffsetFailure>`.
         *
         * Establishes a non-negative source offset. [ProtocolOffsetFailure] is the closed expected failure. Raw
         * extraction is permitted only at the compiler or text-search adapter.
         */
        fun parse(raw: Int): Refinement<ProtocolOffset, ProtocolOffsetFailure> =
            if (raw < 0) {
                Refinement.Rejected(ProtocolOffsetFailure.NEGATIVE)
            } else {
                Refinement.Refined(ProtocolOffset(raw))
            }
    }
}

internal object ProtocolOffsetSerializer :
    RefiningIntSerializer<ProtocolOffset>(
        serialName = "io.github.amichne.kast.protocol.contract.ProtocolOffset",
        minimum = 0,
    ) {
    override fun raw(value: ProtocolOffset): Int = value.value

    override fun refine(raw: Int): Refinement<ProtocolOffset, *> = ProtocolOffset.parse(raw)
}

enum class SourceRangeDocumentFailure {
    EMPTY_OR_REVERSED
}

/** One non-empty, half-open source range. */
@ConsistentCopyVisibility
data class SourceRangeDocument
private constructor(
    val startInclusive: ProtocolOffset,
    val endExclusive: ProtocolOffset,
) {
    companion object {
        /**
         * Proof transition: `(ProtocolOffset, ProtocolOffset) -> Refinement<SourceRangeDocument,
         * SourceRangeDocumentFailure>`.
         *
         * Establishes a non-empty half-open source range. The closed expected failure is [SourceRangeDocumentFailure].
         * Raw offsets may be extracted only at a compiler, search, or presentation boundary.
         */
        fun create(
            startInclusive: ProtocolOffset,
            endExclusive: ProtocolOffset,
        ): Refinement<SourceRangeDocument, SourceRangeDocumentFailure> =
            if (endExclusive.value <= startInclusive.value) {
                Refinement.Rejected(SourceRangeDocumentFailure.EMPTY_OR_REVERSED)
            } else {
                Refinement.Refined(SourceRangeDocument(startInclusive, endExclusive))
            }
    }
}

enum class SymbolKindDocument {
    CLASSLIKE,
    CONSTRUCTOR,
    ENUM_ENTRY,
    FUNCTION,
    PROPERTY,
    TYPE_ALIAS,
}

sealed interface SymbolQualifiedIdentityDocument {
    data class Available(val value: ProtocolText) : SymbolQualifiedIdentityDocument

    data object Unavailable : SymbolQualifiedIdentityDocument
}

enum class CompilerTypeParameterCountDocumentFailure {
    NEGATIVE
}

/** Exact non-negative type-parameter count retained from a compiler function signature. */
@JvmInline
value class CompilerTypeParameterCountDocument private constructor(val value: Int) {
    companion object {
        fun parse(raw: Int): Refinement<CompilerTypeParameterCountDocument, CompilerTypeParameterCountDocumentFailure> =
            if (raw < 0) {
                Refinement.Rejected(CompilerTypeParameterCountDocumentFailure.NEGATIVE)
            } else {
                Refinement.Refined(CompilerTypeParameterCountDocument(raw))
            }
    }
}

/** Closed receiver state retained from compiler-grounded symbol evidence. */
sealed interface CompilerReceiverDocument {
    data object Absent : CompilerReceiverDocument

    data class Present(val compilerType: ProtocolText) : CompilerReceiverDocument
}

/** Callable facts shared by qualified and local functions. */
sealed interface CompilerCallableSignatureDocument : CompilerSignatureDocument {
    val receiver: CompilerReceiverDocument
    val contextReceivers: BoundedProtocolList<ProtocolText>
    val valueParameters: BoundedProtocolList<ProtocolText>
    val typeParameterCount: CompilerTypeParameterCountDocument
}

/** Facts shared by the classes in a function, which have an address in place of a qualified name. */
sealed interface CompilerLocalClassSignatureDocument : CompilerSignatureDocument {
    val address: LocalDeclarationAddressDocument
    val supertypes: BoundedProtocolList<ProtocolText>
}

/** Structured canonical compiler signature; no signature fact is collapsed into display text. */
sealed interface CompilerSignatureDocument {
    data class Function(
        val qualifiedIdentity: ProtocolText,
        override val receiver: CompilerReceiverDocument,
        override val contextReceivers: BoundedProtocolList<ProtocolText>,
        override val valueParameters: BoundedProtocolList<ProtocolText>,
        override val typeParameterCount: CompilerTypeParameterCountDocument,
    ) : CompilerCallableSignatureDocument

    data class Property(
        val qualifiedIdentity: ProtocolText,
        val receiver: CompilerReceiverDocument,
        val contextReceivers: BoundedProtocolList<ProtocolText>,
        val returnType: ProtocolText,
    ) : CompilerSignatureDocument

    data class LocalFunction(
        val address: LocalDeclarationAddressDocument,
        override val receiver: CompilerReceiverDocument,
        override val contextReceivers: BoundedProtocolList<ProtocolText>,
        override val valueParameters: BoundedProtocolList<ProtocolText>,
        override val typeParameterCount: CompilerTypeParameterCountDocument,
        val returnType: ProtocolText,
    ) : CompilerCallableSignatureDocument

    data class LocalProperty(
        val address: LocalDeclarationAddressDocument,
        val returnType: ProtocolText,
        val mutability: LocalPropertyMutabilityDocument,
    ) : CompilerSignatureDocument

    data class AnonymousObject(
        override val address: LocalDeclarationAddressDocument,
        override val supertypes: BoundedProtocolList<ProtocolText>,
    ) : CompilerLocalClassSignatureDocument

    data class LocalClass(
        override val address: LocalDeclarationAddressDocument,
        override val supertypes: BoundedProtocolList<ProtocolText>,
    ) : CompilerLocalClassSignatureDocument

    data class TypeAlias(val qualifiedIdentity: ProtocolText) : CompilerSignatureDocument

    data class ClassLike(val qualifiedIdentity: ProtocolText) : CompilerSignatureDocument

    data class EnumEntry(val qualifiedIdentity: ProtocolText) : CompilerSignatureDocument
}

enum class CompilerSymbolEvidenceDocumentFailure {
    INVALID_SIGNATURE,
    IDENTITY_MISMATCH,
}

/** Canonical signature plus the stable identity derived from its exact encoding. */
@ConsistentCopyVisibility
data class CompilerSymbolEvidenceDocument
private constructor(
    val identity: ProtocolText,
    val signature: CompilerSignatureDocument,
) {
    companion object {
        /** Derives the public identity only from one canonical structured signature. */
        fun fromSignature(
            signature: CompilerSignatureDocument
        ): Refinement<CompilerSymbolEvidenceDocument, CompilerSymbolEvidenceDocumentFailure> {
            val canonical =
                signature.canonicalSignature()
                    ?: return Refinement.Rejected(CompilerSymbolEvidenceDocumentFailure.INVALID_SIGNATURE)
            val identity =
                when (val parsed = ProtocolText.parse(CompilerSymbolIdentity.fromCanonicalSignature(canonical).value)) {
                    is Refinement.Refined -> parsed.value
                    is Refinement.Rejected ->
                        return Refinement.Rejected(CompilerSymbolEvidenceDocumentFailure.INVALID_SIGNATURE)
                }
            return Refinement.Refined(CompilerSymbolEvidenceDocument(identity, signature))
        }

        /** Restores public proof only when its claimed identity is signature-derived. */
        fun restore(
            identity: ProtocolText,
            signature: CompilerSignatureDocument,
        ): Refinement<CompilerSymbolEvidenceDocument, CompilerSymbolEvidenceDocumentFailure> =
            when (val evidence = fromSignature(signature)) {
                is Refinement.Rejected -> evidence
                is Refinement.Refined ->
                    if (evidence.value.identity == identity) {
                        evidence
                    } else {
                        Refinement.Rejected(CompilerSymbolEvidenceDocumentFailure.IDENTITY_MISMATCH)
                    }
            }
    }
}

enum class SymbolDocumentFailure {
    LOCAL_ADDRESS_MISMATCH,
    SIGNATURE_KIND_MISMATCH,
    QUALIFIED_IDENTITY_MISMATCH,
}

/** One exact, generation-bound symbol projected as structured public evidence. */
@ConsistentCopyVisibility
data class SymbolDocument
private constructor(
    val selector: ProtocolText,
    val kind: SymbolKindDocument,
    val name: ProtocolText,
    val qualifiedIdentity: SymbolQualifiedIdentityDocument,
    val file: ProtocolText,
    val range: SourceRangeDocument,
    val compilerEvidence: CompilerSymbolEvidenceDocument,
) {
    companion object {
        fun create(
            selector: ProtocolText,
            kind: SymbolKindDocument,
            name: ProtocolText,
            qualifiedIdentity: SymbolQualifiedIdentityDocument,
            file: ProtocolText,
            range: SourceRangeDocument,
            compilerEvidence: CompilerSymbolEvidenceDocument,
        ): Refinement<SymbolDocument, SymbolDocumentFailure> {
            if (!compilerEvidence.signature.supports(kind)) {
                return Refinement.Rejected(SymbolDocumentFailure.SIGNATURE_KIND_MISMATCH)
            }
            if (qualifiedIdentity != compilerEvidence.signature.qualifiedIdentity()) {
                return Refinement.Rejected(SymbolDocumentFailure.QUALIFIED_IDENTITY_MISMATCH)
            }
            if (!compilerEvidence.signature.matchesLocation(file, range)) {
                return Refinement.Rejected(SymbolDocumentFailure.LOCAL_ADDRESS_MISMATCH)
            }
            return Refinement.Refined(
                SymbolDocument(
                    selector,
                    kind,
                    name,
                    qualifiedIdentity,
                    file,
                    range,
                    compilerEvidence,
                )
            )
        }
    }
}

private fun CompilerSignatureDocument.canonicalSignature(): CanonicalCompilerSignature? {
    val canonical =
        when (this) {
            is CompilerSignatureDocument.Function ->
                CanonicalCompilerSignature.function(
                        rawQualifiedIdentity = qualifiedIdentity.value,
                        rawReceiverType =
                            when (val value = receiver) {
                                CompilerReceiverDocument.Absent -> null
                                is CompilerReceiverDocument.Present -> value.compilerType.value
                            },
                        rawContextReceiverTypes = contextReceivers.values.map(ProtocolText::value),
                        rawValueParameterTypes = valueParameters.values.map(ProtocolText::value),
                        rawTypeParameterCount = typeParameterCount.value,
                    )
                    .valueOrNull() ?: return null
            is CompilerSignatureDocument.Property ->
                CanonicalCompilerSignature.property(
                        rawQualifiedIdentity = qualifiedIdentity.value,
                        rawReceiverType =
                            when (val value = receiver) {
                                CompilerReceiverDocument.Absent -> null
                                is CompilerReceiverDocument.Present -> value.compilerType.value
                            },
                        rawContextReceiverTypes = contextReceivers.values.map(ProtocolText::value),
                        rawReturnType = returnType.value,
                    )
                    .valueOrNull() ?: return null
            is CompilerSignatureDocument.LocalFunction -> canonicalLocalFunction() ?: return null
            is CompilerSignatureDocument.LocalProperty ->
                CanonicalCompilerSignature.localProperty(
                        address.canonicalAddress(),
                        returnType.value,
                        when (mutability) {
                            LocalPropertyMutabilityDocument.VAL -> LocalPropertyMutability.VAL
                            LocalPropertyMutabilityDocument.VAR -> LocalPropertyMutability.VAR
                        },
                    )
                    .valueOrNull() ?: return null
            is CompilerLocalClassSignatureDocument -> canonicalLocalClass() ?: return null
            is CompilerSignatureDocument.TypeAlias,
            is CompilerSignatureDocument.ClassLike,
            is CompilerSignatureDocument.EnumEntry -> canonicalQualifiedDeclaration() ?: return null
        }
    return canonical.takeIf { matchesCanonical(it) }
}

/** Signatures whose whole identity is their qualified name. */
private fun CompilerSignatureDocument.canonicalQualifiedDeclaration(): CanonicalCompilerSignature? =
    when (this) {
        is CompilerSignatureDocument.TypeAlias -> CanonicalCompilerSignature.typeAlias(qualifiedIdentity.value)
        is CompilerSignatureDocument.ClassLike -> CanonicalCompilerSignature.classLike(qualifiedIdentity.value)
        is CompilerSignatureDocument.EnumEntry -> CanonicalCompilerSignature.enumEntry(qualifiedIdentity.value)
        is CompilerSignatureDocument.Function,
        is CompilerSignatureDocument.Property,
        is CompilerSignatureDocument.LocalFunction,
        is CompilerSignatureDocument.LocalProperty,
        is CompilerSignatureDocument.LocalClass,
        is CompilerSignatureDocument.AnonymousObject -> null
    }?.valueOrNull()

private fun CompilerSignatureDocument.LocalFunction.canonicalLocalFunction(): CanonicalCompilerSignature? =
    CanonicalCompilerSignature.localFunction(
            address.canonicalAddress(),
            receiver.rawType(),
            contextReceivers.values.map(ProtocolText::value),
            valueParameters.values.map(ProtocolText::value),
            typeParameterCount.value,
            returnType.value,
        )
        .valueOrNull()

private fun CompilerSignatureDocument.matchesCanonical(canonical: CanonicalCompilerSignature): Boolean =
    when {
        this is CompilerSignatureDocument.Function && canonical is CanonicalCompilerSignature.Function ->
            qualifiedIdentity.value == canonical.qualifiedIdentity.value &&
                receiver.matchesCanonical(canonical.receiver) &&
                contextReceivers.values.map(ProtocolText::value) == canonical.contextReceivers.map { it.value } &&
                valueParameters.values.map(ProtocolText::value) == canonical.valueParameters.map { it.value } &&
                typeParameterCount.value == canonical.typeParameterCount.value
        this is CompilerSignatureDocument.Property && canonical is CanonicalCompilerSignature.Property ->
            qualifiedIdentity.value == canonical.qualifiedIdentity.value &&
                receiver.matchesCanonical(canonical.receiver) &&
                contextReceivers.values.map(ProtocolText::value) == canonical.contextReceivers.map { it.value } &&
                returnType.value == canonical.returnType.value
        this is CompilerSignatureDocument.LocalFunction && canonical is CanonicalCompilerSignature.LocalFunction ->
            address.canonicalAddress() == canonical.address &&
                receiver.matchesCanonical(canonical.receiver) &&
                contextReceivers.values.map(ProtocolText::value) == canonical.contextReceivers.map { it.value } &&
                valueParameters.values.map(ProtocolText::value) == canonical.valueParameters.map { it.value } &&
                typeParameterCount.value == canonical.typeParameterCount.value &&
                returnType.value == canonical.returnType.value
        this is CompilerSignatureDocument.LocalProperty && canonical is CanonicalCompilerSignature.LocalProperty ->
            address.canonicalAddress() == canonical.address &&
                returnType.value == canonical.returnType.value &&
                mutability.name == canonical.mutability.name
        this is CompilerSignatureDocument.AnonymousObject && canonical is CanonicalCompilerSignature.AnonymousObject ->
            matchesAnonymousObject(canonical)
        this is CompilerSignatureDocument.LocalClass && canonical is CanonicalCompilerSignature.LocalClass ->
            matchesLocalClass(canonical)
        else -> matchesQualifiedDeclaration(canonical)
    }

private fun CompilerSignatureDocument.matchesQualifiedDeclaration(canonical: CanonicalCompilerSignature): Boolean =
    when {
        this is CompilerSignatureDocument.TypeAlias && canonical is CanonicalCompilerSignature.TypeAlias ->
            qualifiedIdentity.value == canonical.qualifiedIdentity.value
        this is CompilerSignatureDocument.ClassLike && canonical is CanonicalCompilerSignature.ClassLike ->
            qualifiedIdentity.value == canonical.qualifiedIdentity.value
        this is CompilerSignatureDocument.EnumEntry && canonical is CanonicalCompilerSignature.EnumEntry ->
            qualifiedIdentity.value == canonical.qualifiedIdentity.value
        else -> false
    }

private fun CompilerReceiverDocument.matchesCanonical(canonical: CanonicalCompilerReceiver): Boolean =
    when {
        this is CompilerReceiverDocument.Absent && canonical is CanonicalCompilerReceiver.Absent -> true
        this is CompilerReceiverDocument.Present && canonical is CanonicalCompilerReceiver.Present ->
            compilerType.value == canonical.type.value
        else -> false
    }

internal fun CompilerSignatureDocument.supports(kind: SymbolKindDocument): Boolean =
    when (this) {
        is CompilerSignatureDocument.Function ->
            kind == SymbolKindDocument.FUNCTION || kind == SymbolKindDocument.CONSTRUCTOR
        is CompilerSignatureDocument.LocalFunction -> kind == address.kind.symbolKind()
        is CompilerSignatureDocument.Property,
        is CompilerSignatureDocument.LocalProperty -> kind == SymbolKindDocument.PROPERTY
        is CompilerSignatureDocument.TypeAlias -> kind == SymbolKindDocument.TYPE_ALIAS
        is CompilerSignatureDocument.ClassLike,
        is CompilerSignatureDocument.LocalClass,
        is CompilerSignatureDocument.AnonymousObject -> kind == SymbolKindDocument.CLASSLIKE
        is CompilerSignatureDocument.EnumEntry -> kind == SymbolKindDocument.ENUM_ENTRY
    }

private fun LocalDeclarationKindDocument.symbolKind(): SymbolKindDocument =
    when (this) {
        LocalDeclarationKindDocument.FUNCTION -> SymbolKindDocument.FUNCTION
        LocalDeclarationKindDocument.PROPERTY -> SymbolKindDocument.PROPERTY
        LocalDeclarationKindDocument.ANONYMOUS_OBJECT,
        LocalDeclarationKindDocument.CLASS -> SymbolKindDocument.CLASSLIKE
        LocalDeclarationKindDocument.CONSTRUCTOR -> SymbolKindDocument.CONSTRUCTOR
    }

internal fun CompilerSignatureDocument.qualifiedIdentity(): SymbolQualifiedIdentityDocument =
    when (this) {
        is CompilerSignatureDocument.Function -> SymbolQualifiedIdentityDocument.Available(qualifiedIdentity)
        is CompilerSignatureDocument.Property -> SymbolQualifiedIdentityDocument.Available(qualifiedIdentity)
        is CompilerSignatureDocument.TypeAlias -> SymbolQualifiedIdentityDocument.Available(qualifiedIdentity)
        is CompilerSignatureDocument.ClassLike -> SymbolQualifiedIdentityDocument.Available(qualifiedIdentity)
        is CompilerSignatureDocument.EnumEntry -> SymbolQualifiedIdentityDocument.Available(qualifiedIdentity)
        is CompilerSignatureDocument.LocalFunction,
        is CompilerSignatureDocument.LocalProperty,
        is CompilerSignatureDocument.LocalClass,
        is CompilerSignatureDocument.AnonymousObject -> SymbolQualifiedIdentityDocument.Unavailable
    }

internal fun CompilerSignatureDocument.matchesLocation(file: ProtocolText, range: SourceRangeDocument): Boolean =
    when (this) {
        is CompilerSignatureDocument.LocalFunction -> address.file.value == file && address.range == range
        is CompilerSignatureDocument.LocalProperty -> address.file.value == file && address.range == range
        is CompilerSignatureDocument.AnonymousObject -> address.file.value == file && address.range == range
        is CompilerSignatureDocument.LocalClass -> address.file.value == file && address.range == range
        is CompilerSignatureDocument.Function,
        is CompilerSignatureDocument.Property,
        is CompilerSignatureDocument.TypeAlias,
        is CompilerSignatureDocument.ClassLike,
        is CompilerSignatureDocument.EnumEntry -> true
    }

private fun CompilerReceiverDocument.rawType(): String? =
    when (this) {
        CompilerReceiverDocument.Absent -> null
        is CompilerReceiverDocument.Present -> compilerType.value
    }

private fun <Value, Failure> Refinement<Value, Failure>.valueOrNull(): Value? =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> null
    }

private fun CompilerLocalClassSignatureDocument.canonicalLocalClass(): CanonicalCompilerSignature? {
    val types = supertypes.values.map(ProtocolText::value)
    return when (this) {
        is CompilerSignatureDocument.AnonymousObject ->
            CanonicalCompilerSignature.anonymousObject(address.canonicalAddress(), types)
        is CompilerSignatureDocument.LocalClass ->
            CanonicalCompilerSignature.localClass(address.canonicalAddress(), types)
    }.valueOrNull()
}

private fun CompilerSignatureDocument.AnonymousObject.matchesAnonymousObject(
    canonical: CanonicalCompilerSignature.AnonymousObject
): Boolean =
    address.canonicalAddress() == canonical.address &&
        supertypes.values.map(ProtocolText::value) == canonical.supertypes.map { it.value }

private fun CompilerSignatureDocument.LocalClass.matchesLocalClass(
    canonical: CanonicalCompilerSignature.LocalClass
): Boolean =
    address.canonicalAddress() == canonical.address &&
        supertypes.values.map(ProtocolText::value) == canonical.supertypes.map { it.value }
