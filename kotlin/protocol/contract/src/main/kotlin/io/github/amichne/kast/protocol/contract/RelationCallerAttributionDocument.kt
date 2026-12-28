package io.github.amichne.kast.protocol.contract

/** Why the source of one call fact is a caller of its target. Every fact that is not a callback edge is [Lexical]. */
sealed interface RelationCallerAttributionDocument {
    /** The source lexically contains the occurrence, and the occurrence runs in its own body. */
    data object Lexical : RelationCallerAttributionDocument

    /** The set rule [rule] names the source as the member that later runs the stored callback. */
    data class CallbackInvoker(val rule: QueryCallbackEffectRuleReferenceDocument) : RelationCallerAttributionDocument

    /**
     * The source lexically contains a callback that [proof] shows runs before its callee returns. [evidence] is the
     * weakest class in the evidence of the callback and of each lambda that encloses it.
     */
    data class CallbackInPlace(val proof: CallbackInPlaceProofDocument, val evidence: CallbackEvidenceClassDocument) :
        RelationCallerAttributionDocument {
        init {
            require(proof.admits(evidence)) { "A callback row is no stronger than its own proof" }
        }
    }

    /** The source is the property whose `lazy` delegate runs the callback on first read. */
    data class CallbackDeferred(val evidence: CallbackEvidenceClassDocument) : RelationCallerAttributionDocument
}

/** Who proves that a callback runs before its callee returns. Each proof names its one [InPlaceProofKind]. */
sealed interface CallbackInPlaceProofDocument {
    val kind: InPlaceProofKind

    /** An exhaustive compiler scan of the callee body found every invocation of the parameter. */
    data object CompilerScan : CallbackInPlaceProofDocument {
        override val kind: InPlaceProofKind
            get() = InPlaceProofKind.COMPILER_SCAN
    }

    /**
     * The dependency binary declares the parameter in place: a `callsInPlace` contract, a reviewed model, or an inline
     * parameter. The binding's provenance names which one.
     */
    data object BinaryContract : CallbackInPlaceProofDocument {
        override val kind: InPlaceProofKind
            get() = InPlaceProofKind.BINARY_CONTRACT
    }

    /** The set rule [rule] declares that the callee runs the parameter in place. */
    data class DeclaredEffect(val rule: QueryCallbackEffectRuleReferenceDocument) : CallbackInPlaceProofDocument {
        override val kind: InPlaceProofKind
            get() = InPlaceProofKind.DECLARED_EFFECT
    }
}

/** A row is no stronger than its own proof. An enclosing lambda can make it weaker. */
fun CallbackInPlaceProofDocument.admits(evidence: CallbackEvidenceClassDocument): Boolean =
    evidence >= strongestEvidence

private val CallbackInPlaceProofDocument.strongestEvidence: CallbackEvidenceClassDocument
    get() =
        when (this) {
            CallbackInPlaceProofDocument.CompilerScan -> CallbackEvidenceClassDocument.SCANNED_BODY
            CallbackInPlaceProofDocument.BinaryContract -> CallbackEvidenceClassDocument.INLINE_PARAMETER
            is CallbackInPlaceProofDocument.DeclaredEffect -> CallbackEvidenceClassDocument.DECLARED_RULE
        }
